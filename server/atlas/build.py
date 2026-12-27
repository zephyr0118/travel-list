"""Compile the independent server data directory from a public source checkout.

    cd server
    python -m atlas.build <fresh-directory> --root <travel-list-at-v6.1.0>

This command does not read mobile storage, user trips, credentials or networks.
The source database attribution and rebuild terms are in SOURCES.md.
"""
from __future__ import annotations

import argparse
import csv
import gzip
import json
from pathlib import Path
import re
import shutil
import sqlite3
from urllib.parse import unquote, urlsplit

from .common import CODE, OSM_DATE, PBF_SHA256, SOURCE_COMMIT, VERSION, digest, key, locality
from . import kansai, reviewed, supplements

_SCHEMA = """
pragma journal_mode=off;
pragma synchronous=off;
pragma cache_size=-45000;
pragma temp_store=file;
pragma page_size=4096;
create table poi(
   n integer primary key, id text not null, city text, district text, name text,
   y integer, x integer, kind text, q text, media text, files text,
   parent text, parent_id text
);
create table term(name text not null, row_num integer not null, score integer not null);
create table area(name text, parent_city text, province text, y real, x real);
create table town(name text, y real, x real, tz text, geoname integer);
create table photo(place_id text, q text, data text);
create table tile(y integer, x integer, region text, offset integer, size integer);
"""


def rows(directory, name):
    with (directory / (name + ".bin")).open("rb") as data, \
         (directory / (name + ".tsv")).open(encoding="utf8") as index:
        for line in index:
            district, city, start, size, count, *_ = line.rstrip("\n").split("\t")
            if int(start) != data.tell():
                raise ValueError("Invalid catalogue block")
            block = gzip.decompress(data.read(int(size))).decode("utf8").splitlines()
            if len(block) != int(count):
                raise ValueError("Catalogue length differs from manifest")
            for raw in block:
                fields = raw.split("\t")
                if not (8 <= len(fields) <= 11 and CODE.fullmatch(fields[3])):
                    raise ValueError("Invalid public record")
                yield city, district, *fields, *([""] * (11 - len(fields)))
        if data.read(1):
            raise ValueError("Unexpected catalogue data")


def landmarks(provider):
    raw = (provider / "Landmarks.kt").read_text(encoding="utf8")
    for city, name, ident, lat, lon in re.findall(
            r'Landmark\("([^"]+)","([^"]+)","(Q\d+)",GeoPoint\(([\d.]+),([\d.]+)\)\)', raw):
        kind = "station" if name.endswith("站") else "attraction"
        yield city, "", name, lat, lon, ident, kind, ident, "", "", "", "", ""
    raw = (provider / "IslandNames.kt").read_text(encoding="utf8")
    for city, ident, lat, lon, label, extra in re.findall(
            r'LegacyPlace\("([^"]+)","([Qnwr]\d+)",([\d.]+),([\d.]+),"([^"]+)"([^)]*)\)', raw):
        kind = ("station" if label.endswith("站") else
                "street" if label.endswith(("街", "巷口")) else "attraction")
        aliases = "|".join(re.findall(r'"([^"]+)"', extra))
        q = ident if ident.startswith("Q") else ""
        yield city, "", label, lat, lon, ident, kind, q, "", aliases, "", "", ""


def index_forms(name, kind, parent, aliases):
    """Store only public labels. Never strip a branch, gate or terminal qualifier."""
    forms = {}
    def add(text, score):
        term = key(text)
        if 2 <= len(term) <= 110 and any(x.isalpha() for x in term):
            forms[term] = max(forms.get(term, 0), score)

    add(name, 100)
    if kind in ("station", "train_station", "halt") and not name.endswith(("站", "駅")):
        add(name + "站", 97)
    if parent and not name.startswith(parent):
        add(parent + name, 100)
    for text in aliases.split("|"):
        if text:
            add(text, 96)
    if kind in {"museum", "library", "gallery"}:
        short = re.sub("市(?=博物馆|图书馆|美术馆|科技馆)", "", name)
        if short != name:
            add(short, 94)
    return forms


def compile_points(db, cities, provider, supplements_data=()):
    blocked = set((cities / "rail61.tsv").read_text(encoding="utf8").splitlines())
    statements = "insert into poi values(?,?,?,?,?,?,?,?,?,?,?,?,?)"
    count, omitted, terms = 0, 0, 0
    pois, aliases = [], []
    def flush():
        db.executemany(statements, pois)
        db.executemany("insert into term values(?,?,?)", aliases)
        pois.clear()
        aliases.clear()

    for group in [rows(cities, "poi61"), rows(cities, "wiki61"), rows(cities, "geo61"),
                  landmarks(provider), supplements.landmarks(), supplements.streets(cities, db), kansai.landmarks(),
                  reviewed.landmarks(), *supplements_data]:
        for city, district, label, lat, lon, ident, kind, q, media, alt, files, parent, pid in group:
            if ident in blocked or ident in reviewed.OMITTED or not label:
                omitted += 1
                continue
            if ident in reviewed.ACCESS:
                parent, pid, kind = reviewed.ACCESS[ident]
            if ident in reviewed.NAMES:
                label = reviewed.NAMES[ident]
            if ident in reviewed.SEPARATE_TAGS:
                kind, q = reviewed.SEPARATE_TAGS[ident]
            if ident in reviewed.ADMIN:
                city, district = reviewed.ADMIN[ident]
            if ident in reviewed.ALIASES:
                alt = alt + "|" + reviewed.ALIASES[ident]
            y, x = round(float(lat) * 1e6), round(float(lon) * 1e6)
            if abs(y) > 85_000_000 or abs(x) > 180_000_000:
                raise ValueError("Public coordinate outside supported bounds")
            count += 1
            pois.append((count, ident, city, district, label, y, x, kind, q, media, files, parent, pid))
            for form, quality in index_forms(label, kind, parent, alt).items():
                aliases.append((form, count, quality))
                terms += 1
            if len(pois) >= 8192:
                flush()
        flush()
        if not db.execute("select 1 from sqlite_master where name='poi_id'").fetchone():
            db.execute("create index poi_id on poi(id)")
    flush()
    db.executescript("""
        create index term_name on term(name,row_num,score);
        create index poi_parent on poi(parent_id) where parent_id!='';
        create index poi_q on poi(q) where q!='';
    """)
    print(f"{count} points, {terms} labels, {omitted} restricted/invalid records omitted", flush=True)
    return {"points": count, "labels": terms, "omitted": omitted}


def compile_regions(db, cities):
    with gzip.open(cities / "areas61.gz", "rt", encoding="utf8") as f:
        for row in f:
            _, _, name, city, province, lat, lon, *_ = row.split("\t")
            db.execute("insert into area values(?,?,?,?,?)",
                       (locality(name), locality(city), locality(province), float(lat), float(lon)))
    with gzip.open(cities / "world61.gz", "rt", encoding="utf8") as f:
        for row in f:
            name, lat, lon, zone, ident = row.strip().split("\t")
            db.execute("insert into town values(?,?,?,?,?)",
                       (key(name), float(lat), float(lon), zone, int(ident)))
    with (cities / "towns.tsv").open(encoding="utf8") as f:
        for row in f:
            name, ident, lat, lon, _, zone = row.strip().split("\t")
            db.execute("insert into town values(?,?,?,?,?)",
                       (key(name), float(lat), float(lon), zone, int(ident)))
    db.executescript("""
        create index area_names on area(name);
        create index town_names on town(name);
    """)


def compile_photos(db, assets, provider, out):
    from PIL import Image
    pictures = out / "pictures"
    pictures.mkdir()

    def store(item, relative):
        file = assets / relative
        if not item["sourceUrl"].startswith("https://commons.wikimedia.org/wiki/File:") or not item["author"]:
            raise ValueError("Invalid photo credits")
        if item["license"] != "Public domain":
            if not re.fullmatch(r"CC BY(?:-SA)? (?:2\.0|2\.5|3\.0|4\.0)", item["license"]):
                raise ValueError("Unrecognised photo license")
            by, version = item["license"].lower().split()[1:]
            if item["licenseUrl"].rstrip("/") != f"https://creativecommons.org/licenses/{by}/{version}":
                raise ValueError("License and link disagree")
        with Image.open(file) as im:
            im.load()
            if im.format != "JPEG" or min(im.size) < 160 or max(im.size) > 4096:
                raise ValueError(f"Invalid dimensions for {relative}")
            item["width"], item["height"] = im.size
        fingerprint = digest(file)
        if item.get("sha256", fingerprint) != fingerprint:
            raise ValueError("Bundled image differs from its credits")
        item.update(sha256=fingerprint, asset=relative, modifications="显示时按比例缩放或裁切", source="Wikimedia Commons")
        item.setdefault("remote", f"https://raw.githubusercontent.com/zephyr0118/travel-list/{SOURCE_COMMIT}/app/src/main/assets/{relative}")
        shutil.copyfile(file, pictures / (fingerprint + ".jpg"))
        db.execute("insert into photo values(?,?,?)",
                   (item.pop("place_id"), item.pop("q"), json.dumps(item, ensure_ascii=False)))

    with (assets / "covers61" / "CREDITS.tsv").open(encoding="utf8") as fh:
        for row in csv.DictReader(fh, delimiter="\t", quoting=csv.QUOTE_NONE):
            store(dict(place_id=row["place_id"], q=row["entity"], author=row["author"],
                       title=row["title"], license=row["license"], licenseUrl=row["license_url"],
                       sourceUrl=row["source"], sha256=row["thumbnail_sha256"], checkedAt=row["checked_utc"],
                       remote=row["source_thumbnail_url"], originalSha1=row["original_sha1_by_commons"],
                       sourceId=row["source_id"], year=int(row["year"]) if row["year"].isdigit() else None),
                  "covers61/" + row["entity"] + ".jpg")
    raw = (provider / "PhotoSources.kt").read_text(encoding="utf8")
    for ident, name, author, license_name, terms, url in re.findall(
            r'"(Q\d+)" to Credit\("([^"]+)","([^"]+)","([^"]+)","([^"]*)","([^"]+)"\)', raw):
        title = unquote(urlsplit(url).path).split("/wiki/File:")[-1].replace("_", " ")
        store(dict(place_id=ident, q=ident, author=author, title=title, subject=name,
                   license=license_name, licenseUrl=terms.replace("http://", "https://"), sourceUrl=url),
              "landmarks/" + ident + ".jpg")
    count = db.execute("select count(*) from photo").fetchone()[0]
    if count < 91:
        raise ValueError("Missing bundled photo credits")
    return count


def compile_walks(db, walks, out):
    compressed = out / "walk"
    compressed.mkdir()
    regions = set()
    with (walks / "index.tsv").open(encoding="utf8") as index:
        for row in index:
            y, x, province, offset, size = row.split()
            if not re.fullmatch(r"[a-z]{2,20}", province):
                raise ValueError("Unexpected region")
            db.execute("insert into tile values(?,?,?,?,?)", (int(y), int(x), province, int(offset), int(size)))
            regions.add(province)
    db.execute("create index walk_key on tile(y,x)")
    for region in sorted(regions | {"streets", "streetkeys"}):
        shutil.copyfile(walks / (region + ".bin"), compressed / (region + ".bin"))
    return db.execute("select count(*) from tile").fetchone()[0]


def build(root: Path, out: Path, regional=()) -> dict:
    main = root / "app/src/main"
    provider = main / "java/com/example/tripexecutor/provider"
    assets = main / "assets"
    cities = assets / "cities"
    walks = assets / "walk61"
    source = json.loads((walks / "mainland.json").read_text(encoding="utf8"))
    if source.get("sha256") != PBF_SHA256 or source.get("version") != OSM_DATE:
        raise ValueError("Reconfirm permissions and date before changing the source snapshot")
    optional, extra = {}, []
    if regional:
        from .regional import metadata, records
        for work in regional:
            spec = metadata(work)
            name = spec["region"]
            if name in optional:
                raise ValueError("Duplicate regional catalogue")
            optional[name] = {k: spec[k] for k in ("snapshotAt", "source", "sourceSha256", "points")}
            extra.append(records(work, spec))
    out.mkdir(parents=True, exist_ok=False)
    database = out / "catalogue.sqlite"
    con = sqlite3.connect(database)
    try:
        con.executescript(_SCHEMA)
        meta = compile_points(con, cities, provider, extra)
        if optional:
            meta["regions"] = optional
        compile_regions(con, cities)
        meta["photos"] = compile_photos(con, assets, provider, out)
        meta["tiles"] = compile_walks(con, walks, out)
        con.execute("pragma user_version=" + str(VERSION))
        con.commit()
        if con.execute("pragma quick_check").fetchone()[0] != "ok":
            raise ValueError("Broken SQLite package")
    finally:
        con.close()
    for name in ("photo61.tsv", "poi61-source.txt", "sources61.txt", "island-walk.json"):
        shutil.copyfile(cities / name, out / name)
    meta.update(version=VERSION, osmAt=OSM_DATE, sourceCommit=SOURCE_COMMIT,
                files={f.relative_to(out).as_posix(): digest(f) for f in sorted(out.rglob("*")) if f.is_file()})
    (out / "manifest.json").write_text(json.dumps(meta, ensure_ascii=False, indent=2), encoding="utf8")
    return meta


if __name__ == "__main__":
    command = argparse.ArgumentParser(description=__doc__)
    command.add_argument("output", type=Path)
    command.add_argument("--root", type=Path, default=Path(__file__).resolve().parents[2])
    command.add_argument("--regional", type=Path, action="append")
    args = command.parse_args()
    result = build(args.root, args.output, args.regional or [])
    print({k: v for k, v in result.items() if k != "files"})

