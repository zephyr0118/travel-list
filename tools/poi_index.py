"""Build supplemental travel labels and public entity links from the existing ODbL inputs.

Run from the project root with Python 3.11+, osmium 4.4 and shapely 2.1:
    python tools/poi_index.py <province.pbf> ...
For the nationwide release use poi_national.py and the privacy pass in POI_DATA.md.
This older provincial tool is for source comparison and shared helpers. Its output
stores one copy of each row, with county blocks also searchable by parent city.
Names and geometry are from © OpenStreetMap contributors, ODbL 1.0. No contacts,
addresses, descriptions or operator/user IDs are retained. See OFFLINE.md.
"""
import argparse
import gzip
import hashlib
import json
import re
from collections import defaultdict
from pathlib import Path

import osmium as osm
import shapely as geo

ASSETS = Path("app/src/main/assets/cities")
FACTORY = osm.geom.WKBFactory()
NAME = re.compile(r"^(?:old_name|short_name|alt_name|loc_name|official_name|name)(?::name)?(?::(?:zh(?:-Hans|-Hant)?|en))?$")
TRAVEL_KIND = {
    "tourism": {"attraction", "museum", "gallery", "viewpoint", "theme_park", "zoo", "aquarium",
                "artwork", "hotel", "hostel", "guest_house", "camp_site", "resort"},
    "historic": {"ruins", "archaeological_site", "monument", "memorial", "castle", "city_gate", "fort", "citywalls", "bridge"},
    "railway": {"station", "halt", "subway_entrance"},
    "aeroway": {"aerodrome", "terminal"},
    "amenity": {"library", "university", "theatre", "place_of_worship", "marketplace", "ferry_terminal",
                "restaurant", "food_court", "cafe", "ice_cream", "arts_centre", "clock", "planetarium"},
    "shop": {"mall", "department_store", "bakery", "books", "pastry"},
    "leisure": {"park", "garden", "nature_reserve", "beach_resort", "water_park", "marina"},
    "natural": {"peak", "beach", "cave_entrance", "bay", "cape", "volcano"},
    "man_made": {"pier", "lighthouse", "tower", "bridge", "observatory"},
    "building": {"train_station", "museum", "hotel", "temple", "mosque", "cathedral"},
    "boundary": {"national_park", "protected_area"},
    "place": {"island", "islet", "neighbourhood", "quarter", "suburb"},
}
ROLE_NAME = re.compile("(博物馆|会址|古城|纪念馆|钟楼|剧场|美术馆|景区|文化街区|码头|艺术区|广场|书院|寺|塔|桥|庙|遗址|古街|景点|天文台|艺术中心|公园)$|文创街区|艺术西区")
ACCESS = re.compile("(入口|出口|[东南西北正侧]门|售票处|游客中心|游客服务中心|检票口|登山口|集散中心|索道站|缆车站)$")


def safe(v, limit=70):
    return v and 1 < len(v) <= limit and not re.search(r"[\t\r\n|;\x00-\x1f]", v)


def label(t):
    return (t.get("name") or t.get("name:zh") or "").strip()


def classification(t, name):
    if t.get("access") in {"private", "no", "military"} or t.get("military"):
        return None
    if t.get("public_transport") in {"platform", "stop_position", "stop_area"} or t.get("highway") == "bus_stop":
        return None
    if t.get("boundary") == "administrative" or t.get("amenity") == "bus_station":
        return None
    if t.get("entrance") in {"yes", "main", "exit", "entrance"} or (
        ACCESS.search(name) and (t.get("barrier") in {"gate", "entrance"} or t.get("tourism") == "information" or t.get("shop") == "ticket")
    ):
        return "exit" if t.get("entrance") == "exit" or name.endswith("出口") else (
            "visitor" if t.get("information") == "visitor_centre" or "游客" in name else
            "ticket" if t.get("shop") == "ticket" or "售票" in name else "entrance")
    for key, choices in TRAVEL_KIND.items():
        value = t.get(key)
        if value in choices:
            if value == "station" and t.get("station") == "subway":
                return "metro"
            return value
    if t.get("place") in {"village", "hamlet", "town"}:
        # Districts already includes most villages. Include omitted aliases and linked subjects.
        if t.get("wikidata") or t.get("alt_name") or t.get("wikipedia") or t.get("tourism"):
            return t.get("place")
        return None
    if t.get("highway") in {"pedestrian", "footway", "living_street", "residential", "unclassified", "primary", "secondary", "tertiary"}:
        if name.endswith(("街", "巷", "古道", "栈道")):
            return "street"
        if name.endswith("桥") and t.get("bridge") == "yes":
            return "bridge"
        return None
    if ROLE_NAME.search(name) or t.get("heritage"):
        if t.get("building") not in {"residential", "apartments", "house"} and not t.get("office"):
            return "heritage" if t.get("heritage") else "site"
    return None


def make_row(t, ref, point, kind):
    name = label(t)
    aliases = sorted({v.strip() for k, raw in t.items() if NAME.match(k)
                      for v in raw.split(";") if safe(v.strip()) and v.strip() != name})
    wiki = t.get("wikipedia", "")
    if wiki.startswith(("zh:", "en:")) and safe(wiki[3:]) and wiki[3:] != name and wiki[3:] not in aliases:
        aliases.append(wiki[3:])
    entity = t.get("wikidata", "")
    commons = t.get("wikimedia_commons", "")
    if not re.fullmatch("Q[1-9][0-9]*", entity):
        entity = ""
    if not safe(commons, 140) or not commons.startswith(("Category:", "File:")):
        commons = ""
    return "\t".join((name, f"{point.y:.6f}", f"{point.x:.6f}", ref, kind, entity, commons, "|".join(aliases)))


def extract(path, groups):
    meta = json.loads((ASSETS / (path.stem + ".json")).read_text("utf8"))
    with path.open("rb") as stream:
        if hashlib.file_digest(stream, "sha256").hexdigest() != meta["sha256"]:
            raise ValueError("Mismatched source " + path.name)
    # Site relations often have no polygon of their own. Find their substantial member
    # instead of accidentally matching a nearby station with the same label.
    relations = []
    pieces = {}
    admin_ways = {}
    admins = {}
    by_child = defaultdict(set)
    ids_by_name = defaultdict(set)
    for relation in osm.FileProcessor(str(path), osm.osm.RELATION):
        if relation.tags.get("boundary") == "administrative" and relation.tags.get("admin_level") in {"5", "6"}:
            t = relation.tags
            code = t.get("division_code", "")
            if t.get("name") and code and t.get("admin_level") == "5":
                admins[code] = t.get("name")
            if safe(t.get("name")):
                if t.get("admin_level") == "5":
                    for m in relation.members:
                        if m.type == "r" and m.role == "subarea":
                            by_child[m.ref].add(t.get("name"))
                else:
                    ids_by_name[t.get("name")].add(relation.id)
                admin_ways[(t.get("name"), t.get("admin_level"), code)] = {
                    m.ref for m in relation.members if m.type == "w" and m.role in {"", "outer"}}
            continue
        if relation.tags.get("type") != "site":
            continue
        tags = dict(relation.tags)
        name = label(tags)
        kind = classification(tags, name)
        if not safe(name) or not kind:
            continue
        members = [(m.type, m.ref) for m in relation.members
                   if m.type == "w" and m.role not in {"entrance", "parking", "label", "stop"}]
        if members:
            relations.append((tags, "r" + str(relation.id), members, kind))
            pieces.update(dict.fromkeys(members))
    # A clipped provincial file can be missing one offshore island, making
    # Osmium skip an entire relation. Only use fully closed rings that really
    # exist in this extract. Never draw straight lines across gaps.
    ids = {ref for ways in admin_ways.values() for ref in ways} | {ref for _, ref in pieces}
    lines = {}
    for way in osm.FileProcessor(str(path)).with_locations().with_filter(osm.filter.IdFilter(list(ids))):
        if way.is_way():
            coords = [(n.lon, n.lat) for n in way.nodes if n.location.valid()]
            if len(coords) == len(way.nodes) and len(coords) >= 2:
                lines[way.id] = geo.LineString(coords)
    def polygons(refs):
        parts = [lines[ref] for ref in sorted(refs) if ref in lines]
        if not parts:
            return []
        return [p for p in geo.get_parts(geo.polygonize(parts)) if p.is_valid and not p.is_empty]
    districts = []
    sites = []
    node_codes = defaultdict(set)
    proc = osm.FileProcessor(str(path)).with_areas()
    for obj in proc.with_filter(osm.filter.KeyFilter("name", "name:zh", "historic", "tourism", "barrier", "heritage")):
        tags = obj.tags
        name = label(tags)
        try:
            if not safe(name) or not re.search("[一-龥a-zA-Z]", name):
                continue
            if obj.is_area() and tags.get("boundary") == "administrative" and tags.get("admin_level") in {"4", "5", "6"}:
                area = geo.from_wkb(FACTORY.create_multipolygon(obj))
                if not area.is_valid:
                    area = geo.make_valid(area)
                if not area.is_empty:
                    districts.append((name, tags.get("admin_level"), tags.get("division_code", ""), area))
                continue
            if obj.is_node() and tags.get("division_code") and tags.get("place") in {"city", "county", "town"}:
                node_codes[name].add(tags.get("division_code"))
                if tags.get("place") == "city":
                    admins.setdefault(tags.get("division_code"), name)
            kind = classification(tags, name)
            if not kind:
                continue
            if obj.is_node():
                point = geo.Point(obj.location.lon, obj.location.lat)
                ref = "n" + str(obj.id)
            elif obj.is_area():
                point = geo.from_wkb(FACTORY.create_multipolygon(obj)).representative_point()
                ref = ("w" if obj.from_way() else "r") + str(obj.orig_id())
            elif obj.is_way() and not obj.is_closed() and kind in {"street", "bridge", "pier", "citywalls"}:
                coords = [(n.lon, n.lat) for n in obj.nodes if n.location.valid()]
                if len(coords) < 2:
                    continue
                point = geo.LineString(coords).interpolate(.5, normalized=True)
                ref = "w" + str(obj.id)
            else:
                continue
            if not point.is_empty:
                sites.append((point, make_row(dict(tags), ref, point, kind)))
        except (RuntimeError, ValueError, geo.errors.GEOSException):
            continue
    for tags, ref, members, kind in relations:
        shapes = sorted(polygons(m[1] for m in members), key=lambda p: -p.area)
        if not shapes or (len(shapes) > 1 and shapes[0].area < 3 * shapes[1].area):
            continue
        point = shapes[0].representative_point()
        sites.append((point, make_row(tags, ref, point, kind)))
    built = {d[:3] for d in districts}
    for key, refs in admin_ways.items():
        if key not in built:
            districts.extend((*key, poly) for poly in polygons(refs))
    index = geo.STRtree([d[-1] for d in districts])
    covered = 0
    for point, row in sites:
        containing = sorted((districts[i] for i in index.query(point, predicate="within")), key=lambda d: (-int(d[1]), d[-1].area))
        if not containing:
            continue
        name, level, code, _ = containing[0]
        parent = next((n for n, lev, _, _ in containing if lev == "5"), None)
        if level == "6" and not parent and len(ids_by_name[name]) == 1:
            related = by_child[next(iter(ids_by_name[name]))]
            if len(related) == 1:
                parent = next(iter(related))
        if not code and len(node_codes[name]) == 1:
            code = next(iter(node_codes[name]))
        if level == "6" and not parent and code:
            parent = admins.get(code[:4] + "00")
        if not parent:
            parent = next((n for n, lev, _, _ in containing if lev == "4" and n.endswith("市")), None)
        if level == "4" and not parent:
            continue
        groups[(name, parent or name)].add(row)
        covered += 1
    print(path.stem, len(districts), len(sites), covered, flush=True)


def build(paths, out):
    groups = defaultdict(set)
    for path in sorted(paths):
        extract(path, groups)
    out.mkdir(parents=True, exist_ok=True)
    with (out / "poi61.bin").open("wb") as data, (out / "poi61.tsv").open("w", encoding="utf8", newline="\n") as index:
        for (name, parent), rows in sorted(groups.items()):
            chunk = gzip.compress(("\n".join(sorted(rows)) + "\n").encode(), mtime=0)
            index.write(f"{name}\t{parent}\t{data.tell()}\t{len(chunk)}\t{len(rows)}\n")
            data.write(chunk)
        print(len(groups), "chunks", data.tell(), "bytes")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--out", type=Path, default=ASSETS)
    parser.add_argument("pbfs", nargs="+", type=Path)
    args = parser.parse_args()
    build(args.pbfs, args.out)
