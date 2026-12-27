"""Compile public international records from the same OSM snapshot.

Requires pyosmium and shapely at build time only. Associate a point with a
municipality using the actual administrative polygons. Do not infer the city
from a search ranking or from proximity to a station or a named town.

    python3 -m atlas.regional kansai BUILD_DIRECTORY KANSAI_PBF
    python3 -m atlas.build DATA --root PUBLIC_TREE --regional BUILD_DIRECTORY
"""
from __future__ import annotations

import argparse
from collections import Counter, defaultdict
import gzip
import json
from pathlib import Path
import re
import time

from .build_roads import flags, node_index
from .common import CODE, OSM_DATE, digest, key, public_label
from .international import area_label
from . import europe
from .kansai import KNOWN_IDS
from .regions import JAPANESE, REGIONS, SINGAPORE, SOUTH_KOREA, timezone_hint
from .survey import verify

_SUPPLEMENTS = tuple(region for region in REGIONS if region != "china")
_NAME_TAGS = ("name", "name:ja", "name:zh", "name:zh-Hans", "name:zh-Hant", "name:en",
              "name:ja-Latn", "official_name", "short_name", "alt_name", "name:ko")
_CATEGORIES = {
    "amenity": {"place_of_worship", "theatre", "arts_centre", "ferry_terminal", "bus_station", "restaurant",
                "cafe", "fast_food", "ice_cream", "food_court", "marketplace", "library", "planetarium"},
    "tourism": {"museum", "attraction", "aquarium", "gallery", "hotel", "guest_house", "hostel", "resort",
                "chalet", "theme_park", "viewpoint", "zoo", "camp_site"},
    "aeroway": {"aerodrome", "terminal"},
    "railway": {"station", "halt"},
    "shop": {"department_store", "mall", "bakery", "pastry", "confectionery", "books", "deli"},
    "leisure": {"park", "garden", "nature_reserve", "stadium", "water_park"},
    "natural": {"peak", "beach", "bay", "cave_entrance", "cape", "spring"},
    "historic": {"castle", "monument", "memorial", "city_gate", "temple", "shrine", "ruins", "archaeological_site"},
    "water": {"lake", "pond"},
    "man_made": {"tower", "lighthouse", "pier"},
    "building": {"temple", "shrine", "pagoda", "cathedral", "church", "museum", "hotel"},
}
_CLOSED = re.compile(r"廃止|廃業|閉鎖|閉業|閉店|廃駅|工事中|停業|歇業|已關閉|永久停")
_JP_WALK = {"pedestrian", "steps", "footway"}
_JP_OPERATOR = {"近畿日本鉄道": "近鉄", "南海電気鉄道": "南海", "西日本旅客鉄道": "JR",
                "東日本旅客鉄道": "JR", "北海道旅客鉄道": "JR", "九州旅客鉄道": "JR",
                "京阪電気鉄道": "京阪", "阪急電鉄": "阪急", "阪神電気鉄道": "阪神",
                "西日本鉄道": "西鉄", "小田急電鉄": "小田急", "東武鉄道": "東武"}
_TAIWAN = {"台北市", "新北市", "桃园市", "台中市", "台南市", "高雄市", "基隆市", "新竹市", "嘉义市",
           "宜兰县", "新竹县", "苗栗县", "彰化县", "南投县", "云林县", "嘉义县", "屏东县", "台东县", "花莲县"}


def category(tags, region=""):
    if (tags.get("access") in {"no", "private", "military", "permit", "residents", "employees"} or
            tags.get("building") in {"house", "apartments", "residential", "detached", "garage"} or
            any(tags.get(k) for k in ("construction", "demolished", "disused", "abandoned", "military"))):
        return ""
    if region in europe.EUROPE:
        if tags.get("tourism") == "information" and tags.get("information") == "office":
            return "tourist_office"
        if tags.get("amenity") == "cinema":
            return "cinema"
        if tags.get("place") == "square":
            return "square"
        if tags.get("railway") == "tram_stop":
            return "tram_stop"
    if region in JAPANESE:
        if tags.get("highway") in _JP_WALK:
            if not tags.get("indoor") and flags(tags) & 3 == 3 and not tags.get("tunnel"):
                return "walkway"
            return ""
        if tags.get("landuse") == "recreation_ground" and tags.get("name", "").endswith(("園地","公園")):
            return "park"
        if tags.get("tourism") == "information" and tags.get("information") == "office":
            return "tourist_office"
        if tags.get("shop") in ("gift", "souvenir") and not tags.get("amenity"):
            return "gift"
    for field, choices in _CATEGORIES.items():
        kind = tags.get(field)
        if kind not in choices:
            continue
        if field == "railway" and tags.get("station") == "subway":
            return "metro"
        if kind == "place_of_worship":
            return {"buddhist": "temple", "shinto": "shrine"}.get(tags.get("religion"), kind)
        if field == "shop" and kind in {"deli", "confectionery"}:
            return "pastry"
        if kind == "fast_food":
            return "restaurant"
        if kind == "tower" and tags.get("tower:type") in {"communication", "lighting", "power"}:
            continue
        if field == "building" and kind == "hotel" and tags.get("tourism") != "hotel":
            # Former accommodation buildings are not proof of a current business.
            continue
        return kind
    return ""


def names(tags, kind, region):
    choices = []
    fields = _NAME_TAGS
    if region == SOUTH_KOREA:
        fields = ("name:ko", *_NAME_TAGS, "name:ko-Latn", "name:ko_hanja")
    if region in europe.EUROPE:
        fields = (*_NAME_TAGS, *europe.FIELDS)
    for field in fields:
        for part in tags.get(field, "").split(";")[:3]:
            title = " ".join(part.split())
            if region in europe.EUROPE and kind in {"station", "metro", "halt", "tram_stop"}:
                title = europe.sign(title)
            if region == SOUTH_KOREA and re.search(r"폐역|폐업|폐쇄|공사중", title):
                continue
            if (not public_label(title) or _CLOSED.search(title) or len(title) > 96 or
                    len(key(title)) < 2 or title in choices):
                continue
            choices.append(title)
    if not choices:
        return "", ""
    name = choices[0]
    if region in europe.EUROPE:
        europe.alternatives(choices, kind, region)
    if kind in {"station", "halt", "metro"}:
        suffix = "駅" if region in JAPANESE else "站"
        if region == SOUTH_KOREA:
            if re.fullmatch(r"[가-힣0-9 ]+", name) and not name.endswith("역"):
                name += "역"
            for part in tuple(choices):
                if re.fullmatch(r"[가-힣0-9 ]+", part) and not part.endswith("역"):
                    choices.append(part+"역")
        if not name.endswith(("站", "駅")) and re.search(r"[\u3040-\u30ff\u3400-\u9fff]", name):
            name += suffix
        for part in tuple(choices):
            if re.search(r"[\u3040-\u30ff\u3400-\u9fff]", part) and not part.endswith(("站", "駅")):
                choices.append(part+suffix)
        if region in JAPANESE:
            operator = _JP_OPERATOR.get(tags.get("operator"))
            if operator and name.endswith("駅") and not name.startswith(operator):
                choices.append(operator + name)
    if region in JAPANESE:
        for part in tuple(choices):
            translated = part.translate(str.maketrans("岡歳産総黒", "冈岁产总黑"))
            if translated != part:
                choices.append(translated)
        # A Latin transcription sometimes shares the local-language field.
        # Keep all branch text preceding the transliteration.
        local = re.fullmatch(r"([\u3040-\u30ff\u3400-\u9fff]{5,}) [A-Za-zĒēŌōūĀā][A-Za-zĒēŌōūĀā' -]{3,}", name)
        if local:
            choices.append(local[1])
    return name, "|".join(dict.fromkeys(title for title in choices if title != name))[:1600]


def _layer(tags, region):
    name = tags.get("name", "")
    if not public_label(name):
        return ""
    if region == "taiwan":
        if key(name) in _TAIWAN:
            return "city"
        if name.endswith(("區", "鎮", "鄉", "市")) and tags.get("admin_level") in {"6", "7", "8"}:
            return "district"
    if region in JAPANESE:
        if (name.endswith(("町", "村")) and tags.get("admin_level") == "7" and
                tags.get("place") not in {"neighbourhood", "suburb", "quarter", "city_block"}):
            # Japan's municipalities include towns and villages. The same
            # suffix at levels 9 or 10 frequently denotes a neighbourhood.
            return "city"
        if name.endswith("市") and tags.get("admin_level") in {"6", "7", "8"}:
            return "city"
        if name.endswith("区") and tags.get("admin_level") in {"7", "8", "9"}:
            return "district"
    return ""


def polygons(source, region, resolver):
    import osmium as osm
    from shapely import LineString, STRtree, union_all
    from shapely.ops import polygonize

    relations = []
    districts = defaultdict(set)
    tokyo = set()
    special_wards = set()
    ids, edges = set(), {}
    rows = osm.FileProcessor(str(source), osm.osm.RELATION).with_filter(
        osm.filter.TagFilter(("boundary", "administrative")))
    for relation in rows:
        tags = dict(relation.tags)
        if (region == "kanto" and relation.id == 1543125 and tags.get("ISO3166-2") == "JP-13"
                and tags.get("name") == "東京都"):
            # The metropolitan prefecture includes other cities as well as
            # Tokyo's special wards. Never use its entire extent as "Tokyo".
            tokyo.update(m.ref for m in relation.members if m.type == "r" and m.role == "subarea")
            continue
        if region in europe.EUROPE:
            label, layer = europe.municipality(tags, region)
        elif region in (SOUTH_KOREA, SINGAPORE):
            label, layer = area_label(tags, region)
            if not public_label(label):
                continue
        else:
            label, layer = tags.get("name", ""), _layer(tags, region)
        if not layer:
            continue
        if region == "kanto" and layer == "district" and tags.get("admin_level") == "7":
            special_wards.add(relation.id)
        parts = defaultdict(list)
        for member in relation.members:
            if layer == "city" and member.type == "r" and member.role == "subarea":
                districts[member.ref].add(label)
            if member.type == "w" and member.role in {"", "outer", "inner"}:
                parts[member.role or "outer"].append(member.ref)
                ids.add(member.ref)
        if parts["outer"]:
            relations.append((relation.id, layer, label, parts))

    if not relations:
        raise ValueError("No city boundaries found")
    if region == "kanto":
        if len(special_wards & tokyo) != 23:
            raise ValueError("Unexpected metropolitan boundaries")
        for ward in special_wards & tokyo:
            districts[ward].add("東京")
    ways = osm.FileProcessor(str(source), osm.osm.WAY)
    for way in ways.with_filter(osm.filter.IdFilter(sorted(ids))).with_filter(resolver):
        line = [(n.lon, n.lat) for n in way.nodes if n.location.valid()]
        if len(line) == len(way.nodes) and len(line) > 1:
            edges[way.id] = LineString(line)

    shapes, labels = [], []
    for relation_id, layer, name, parts in relations:
        if any(n not in edges for group in parts.values() for n in group):
            continue
        outer = union_all(list(polygonize([edges[k] for k in parts["outer"]])))
        if parts["inner"]:
            inner = union_all(list(polygonize([edges[k] for k in parts["inner"]])))
            outer = outer.difference(inner)
        if not outer.is_empty and outer.is_valid:
            shapes.append(outer)
            labels.append((layer, name))
            # A coastal city can have remote islands outside the extract.
            # Only a complete administrative district explicitly listed in
            # the city's relation may independently supply its parent name.
            if layer == "district" and len(districts[relation_id]) == 1:
                shapes.append(outer)
                labels.append(("city", next(iter(districts[relation_id]))))
    if not shapes:
        raise ValueError("No valid municipal polygons found")
    print("boundaries", dict(Counter(layer for layer, _ in labels)), flush=True)
    return STRtree(shapes), labels


def _multi_records(source, region, resolver, tree, labels):
    """Support complete public multipolygons only for the optional EU packs."""
    import osmium as osm
    from shapely import LineString, union_all
    from shapely.ops import polygonize_full

    records, wanted, edges = [], set(), {}
    objects = osm.FileProcessor(str(source), osm.osm.RELATION).with_filter(
        osm.filter.TagFilter(("type", "multipolygon"))).with_filter(osm.filter.KeyFilter(*_NAME_TAGS))
    for obj in objects:
        tags = dict(obj.tags)
        kind = category(tags, region)
        if not kind or len(obj.members) > 350 or tags.get("boundary"):
            continue
        name, aliases = names(tags, kind, region)
        if not name:
            continue
        rings = defaultdict(list)
        for member in obj.members:
            if member.type != "w" or member.role not in ("outer", "inner"):
                break
            rings[member.role].append(member.ref)
        else:
            if rings["outer"]:
                q = tags.get("wikidata", "")
                q = q if re.fullmatch(r"Q[1-9]\d{1,11}", q) else ""
                records.append(("r"+str(obj.id), name, aliases, kind, q, rings))
                wanted.update(rings["outer"] + rings["inner"])
    if not wanted:
        return
    ways = osm.FileProcessor(str(source), osm.osm.WAY).with_filter(osm.filter.IdFilter(sorted(wanted)))
    for way in ways.with_filter(resolver):
        if not 2 <= len(way.nodes) <= 10_000:
            continue
        line = [(n.lon, n.lat) for n in way.nodes if n.location.valid()]
        if len(line) == len(way.nodes):
            edges[way.id] = LineString(line)

    def shape(parts):
        polys, cuts, dangles, invalid = polygonize_full([edges[i] for i in parts])
        if polys.is_empty or any(not geom.is_empty for geom in (cuts, dangles, invalid)):
            return None
        return union_all(polys.geoms)

    for ident, name, aliases, kind, q, rings in records:
        if any(w not in edges for w in rings["outer"] + rings["inner"]):
            continue
        area = shape(rings["outer"])
        if area is None or not area.is_valid:
            continue
        if rings["inner"]:
            excluded = shape(rings["inner"])
            if excluded is None or not excluded.is_valid or not area.contains(excluded):
                continue
            area = area.difference(excluded)
        if area.is_empty or not area.is_valid:
            continue
        cities = {labels[i][1] for i in tree.query(area, predicate="covered_by") if labels[i][0] == "city"}
        if len(cities) == 1:
            p = area.representative_point()
            yield (cities.pop(), "", name, round(p.y, 6), round(p.x, 6), ident, kind, q, "", aliases, "", "", "")


def extract(source, region, work, *, reuse_index=None):
    import osmium as osm
    from shapely import LineString, Point, Polygon

    verify(source, region)
    started = time.monotonic()
    work.mkdir(exist_ok=True, parents=True)
    output = work / "places.jsonl.gz"
    if output.exists():
        raise ValueError("Use a fresh output file")
    if reuse_index is not None:
        if not all((reuse_index/(region+suffix)).is_file() for suffix in (".nodes", ".nodes.json")):
            raise ValueError("The original verified location index is missing")
    path = node_index(source, reuse_index or work, region)
    storage = osm.index.create_map("sparse_file_array," + path.as_posix())
    resolver = osm.NodeLocationsForWays(storage)
    resolver.ignore_errors()
    tree, labels = polygons(source, region, resolver)
    covered, missing = Counter(), 0
    tz = {SOUTH_KOREA: "Asia/Seoul", SINGAPORE: "Asia/Singapore", "taiwan": "Asia/Taipei"}.get(region, "Asia/Tokyo")
    with gzip.open(output, "xt", encoding="utf8", compresslevel=5) as out:
        for entity in (osm.osm.NODE, osm.osm.WAY):
            rows = osm.FileProcessor(str(source), entity)
            keys = set(_CATEGORIES)
            if region in europe.EUROPE:
                keys.add("place")
            if region in JAPANESE and entity == osm.osm.WAY:
                keys |= {"highway", "landuse"}
            rows = rows.with_filter(osm.filter.KeyFilter(*_NAME_TAGS)).with_filter(
                osm.filter.KeyFilter(*sorted(keys)))
            if entity == osm.osm.WAY:
                rows = rows.with_filter(resolver)
            for obj in rows:
                tags = dict(obj.tags)
                kind = category(tags, region)
                if not kind:
                    continue
                name, aliases = names(tags, kind, region)
                if not name:
                    continue
                if obj.is_node():
                    if not obj.location.valid():
                        continue
                    p = Point(obj.location.lon, obj.location.lat)
                elif kind == "walkway":
                    if not 2 <= len(obj.nodes) <= 1000 or obj.is_closed():
                        continue
                    coords = [(n.lon, n.lat) for n in obj.nodes if n.location.valid()]
                    if len(coords) != len(obj.nodes):
                        continue
                    shape = LineString(coords)
                    if not shape.is_valid or shape.is_empty or shape.length > .025:
                        continue
                    p = shape.interpolate(.5, normalized=True)
                else:
                    if len(obj.nodes) < 4 or len(obj.nodes) > 10_000 or not obj.is_closed():
                        continue
                    coords = [(n.lon, n.lat) for n in obj.nodes if n.location.valid()]
                    if len(coords) != len(obj.nodes):
                        continue
                    shape = Polygon(coords)
                    if not shape.is_valid or shape.is_empty:
                        continue
                    p = shape.representative_point()
                y, x = round(p.y, 6), round(p.x, 6)
                if region not in europe.EUROPE and timezone_hint((y,x)) != tz:
                    continue
                zones = defaultdict(set)
                for i in tree.query(p, predicate="within"):
                    layer, label = labels[i]
                    zones[layer].add(label)
                if len(zones["city"]) != 1 or len(zones["district"]) > 1:
                    missing += 1
                    continue
                city = zones["city"].pop()
                district = zones["district"].pop() if zones["district"] else ""
                identifier = obj.type_str() + str(obj.id)
                q = tags.get("wikidata", "")
                q = q if re.fullmatch(r"Q[1-9]\d{1,11}", q) else ""
                row = (city, district, name, y, x, identifier, kind, q, "", aliases, "", "", "")
                out.write(json.dumps(row, ensure_ascii=False, separators=(",", ":"))+"\n")
                covered[city] += 1
            print(str(entity), sum(covered.values()), round(time.monotonic()-started, 1), flush=True)
        if region in europe.EUROPE:
            for row in _multi_records(source, region, resolver, tree, labels):
                out.write(json.dumps(row, ensure_ascii=False, separators=(",", ":"))+"\n")
                covered[row[0]] += 1
            print("relations included", sum(covered.values()), round(time.monotonic()-started, 1), flush=True)
    if not covered:
        raise ValueError("No public regional points extracted")
    result = {"region": region, "compiler": 2, "snapshotAt": OSM_DATE, "source": REGIONS[region][0],
              "sourceSha256": REGIONS[region][1], "sha256": digest(output), "points": sum(covered.values()),
              "municipalities": dict(covered), "uncertainRegion": missing}
    (work / "places.json").write_text(json.dumps(result, ensure_ascii=False), encoding="utf8")
    print("covered", covered.most_common(8), "excluded", missing, flush=True)


def metadata(work):
    meta = json.loads((work / "places.json").read_text(encoding="utf8"))
    region = meta.get("region")
    if (region not in _SUPPLEMENTS or meta.get("snapshotAt") != OSM_DATE or
            (meta["source"], meta["sourceSha256"]) != REGIONS[region] or not REGIONS[region][1] or
            meta.get("sha256") != digest(work / "places.jsonl.gz")):
        raise ValueError("Unexpected geographic supplement")
    return meta


def records(work, meta):
    count = 0
    with gzip.open(work / "places.jsonl.gz", "rt", encoding="utf8") as src:
        for line in src:
            row = json.loads(line)
            if (not isinstance(row, list) or len(row) != 13 or not CODE.fullmatch(row[5])
                    or not public_label(row[0]) or not public_label(row[2])):
                raise ValueError("Invalid public regional record")
            count += 1
            if row[5] not in KNOWN_IDS:
                yield row
    if count != meta["points"]:
        raise ValueError("Incomplete geographic supplement")


if __name__ == "__main__":
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("region", choices=_SUPPLEMENTS)
    p.add_argument("work", type=Path)
    p.add_argument("source", type=Path)
    p.add_argument("--reuse-index", type=Path, help="Directory containing a matching verified .nodes and .nodes.json")
    args = p.parse_args()
    extract(args.source, args.region, args.work, reuse_index=args.reuse_index)

