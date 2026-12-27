"""Build *separate* CC0 (Wikidata) and CC BY (GeoNames) offline lookup layers.

Python 3.11+, standard library. No user data or free-form descriptions.
  python tools/poi_extra.py <cache-dir> --fetch
  python tools/poi_extra.py <cache-dir>
cache/geonames/cities15000.zip may be pre-populated with the town_index.py source.
--fetch only obtains missing snapshots and stops on any HTTP error; respect
Retry-After before trying again. Never run this as part of the Android build.
"""
import argparse
from collections import defaultdict
import gzip
import hashlib
import json
from pathlib import Path
import re
import shutil
import time
import urllib.parse
import urllib.request
from zipfile import ZipFile
from map_labels import label_issue
from poi_public_names import QUERIES, enrich

ASSETS = Path("app/src/main/assets/cities")
AGENT = "AlongAndroid/6.1 (https://github.com/zephyr0118/travel-list; public POI gazetteer)"
WIKI = "https://query.wikidata.org/sparql"
GEO = "https://download.geonames.org/export/dump/"
INPUT = ("cities15000", "CN", "HK", "MO", "TW")
WIKIKIND = {"Q33506": "museum", "Q17431399": "museum", "Q570116": "attraction",
            "Q22698": "park", "Q9259": "heritage", "Q5393308": "temple"}
GEOKIND = {"TMPL": "temple", "MSTY": "monastery", "SHRN": "shrine", "MUS": "museum",
           "CSTL": "castle", "MNMT": "monument", "HSTS": "historic", "RUIN": "ruins",
           "PRK": "park", "RESN": "nature_reserve", "ZOO": "zoo", "AQCM": "aquarium",
           "LTHSE": "lighthouse", "MT": "peak", "CAVE": "cave", "LK": "lake",
           "FLLS": "waterfall", "ISL": "island", "BCH": "beach", "BAY": "bay",
           "BDG": "bridge", "AIRP": "aerodrome", "RSTN": "station", "THEA": "theatre"}

def query(dataset):
    if dataset == "monuments":
        selector = "?site wdt:P1435 wd:Q1188574 ."
    else:
        selector = ("VALUES ?kind { " + " ".join("wd:" + k for k in WIKIKIND) +
                    " } ?site wdt:P31 ?kind ; wdt:P17 wd:Q148 .")
    return """SELECT ?site ?siteLabel ?point ?districtLabel ?parentLabel ?provinceLabel ?kind ?category ?english ?image
WHERE {
 """ + selector + """
 ?site wdt:P625 ?point ; wdt:P131 ?district .
 OPTIONAL { ?district wdt:P131 ?parent . OPTIONAL { ?parent wdt:P131 ?province . } }
 OPTIONAL { ?site wdt:P373 ?category }
 OPTIONAL { ?site wdt:P18 ?image }
 OPTIONAL { ?site rdfs:label ?english FILTER (lang(?english)="en") }
 SERVICE wikibase:label { bd:serviceParam wikibase:language "zh,zh-hans,zh-hant,en". }
}"""

def source(cache):
    for code in INPUT:
        yield cache/"geonames"/(code+".zip"), GEO+code+".zip"
    for kind in ("monuments", "culture"):
        yield cache/(kind+".json"), WIKI+"?"+urllib.parse.urlencode({"format": "json", "query": query(kind)})

    for filename, statement in QUERIES.items():
        yield cache/filename, WIKI+"?"+urllib.parse.urlencode({"format": "json", "query": statement})

def fetch(cache):
    next_wiki = 0.0
    for dest, url in source(cache):
        if dest.is_file():
            continue
        dest.parent.mkdir(parents=True, exist_ok=True)
        headers = {"User-Agent": AGENT}
        if url.startswith(WIKI):
            # Avoid overlapping expensive queries or consuming a second
            # 60-second query budget within one WDQS service window.
            if (wait := next_wiki-time.monotonic()) > 0:
                time.sleep(wait)
            next_wiki = time.monotonic()+61
            headers["Accept"] = "application/sparql-results+json"
        req = urllib.request.Request(url, headers=headers)
        try:
            with urllib.request.urlopen(req, timeout=70) as stream, dest.with_suffix(".part").open("wb") as output:
                shutil.copyfileobj(stream, output)
        except urllib.error.HTTPError as exc:
            print("Stopped on HTTP", exc.code, "Retry-After", exc.headers.get("Retry-After"))
            raise
        dest.with_suffix(".part").replace(dest)
        time.sleep(5)

def valid(name, size=95):
    return bool(name and 1 < len(name) <= size and "|" not in name and not label_issue(name))

def chinese(value):
    return bool(re.fullmatch(r"[一-龥·]{2,45}", value))

def geo(cache, code):
    with ZipFile(cache/"geonames"/(code+".zip")) as archive:
        with archive.open(code+".txt") as stream:
            for line in stream:
                yield line.decode("utf8").rstrip("\r\n").split("\t")

def world(cache, out):
    # Names are for municipality recognition and viewport selection only.
    # Do not treat a viewport centre as a point for any attraction.
    towns = defaultdict(dict)
    short_names = defaultdict(dict)
    for f in geo(cache, "cities15000"):
        if f[7] in {"PPLX", "PPLH", "PPLQ", "PPLW"}:
            continue
        primary = f[7] in {"PPLC", "PPLA", "PPLA2"}
        population = int(f[14] or "0")
        if not primary and population < 80_000:
            continue
        names = {f[1], f[2]}
        for name in f[3].split(","):
            # A shorter city label must appear in the same record. Never
            # invent a short name from the public feature's suffix alone.
            if (valid(name,54) and (name+" City" in names or "City of "+name in names)
                    and re.fullmatch("[A-Za-z]+(?: [A-Za-z]+)+", name)):
                short_names[name.lower()][f[0]] = (population, primary, f[4], f[5], f[17], f[0])
            if re.fullmatch(r"[\uac00-\ud7a3\u3040-\u30ff\u0e00-\u0e7f]{2,28}", name):
                names.add(name)
        for name in names:
            if not valid(name, 54) or chinese(name) or not name[0].isalpha():
                continue
            towns[name.lower()][f[0]] = (population, primary, f[4], f[5], f[17], f[0])
    for name, candidates in short_names.items():
        if len(candidates)==1 and name not in towns:
            towns[name]=candidates
    rows = []
    for name, candidates in sorted(towns.items()):
        best = sorted(candidates.values(), reverse=True)
        population, primary, y, x, zone, ref = best[0]
        if len(best)>1 and (not primary or population < 5*best[1][0]):
            continue
        rows.append("\t".join((name, y, x, zone, ref)))
    data = gzip.compress(("\n".join(rows)+"\n").encode(), mtime=0)
    (out/"world61.gz").write_bytes(data)
    print("city aliases", len(rows), len(data))

def get_places(cache):
    groups = defaultdict(set)
    for code in INPUT[1:]:
        towns = {}
        candidates = []
        for f in geo(cache, code):
            kind = f[7]
            if kind not in GEOKIND and kind not in {"ADM2", "ADM1"}:
                continue
            names = sorted({n for n in f[3].split(",") if chinese(n) and valid(n)}, key=lambda n:(len(n), n))
            if not names:
                continue
            if kind in {"ADM1", "ADM2"}:
                # Prefer a formal administrative label. Avoid historic aliases.
                official = [n for n in names if n.endswith(("市","县","区","盟","州","縣","區"))]
                if official:
                    towns[(f[10],f[11])] = official[0]
                continue
            candidates.append((f[0],f[1],names,f[4],f[5],kind,f[10],f[11]))
        for ref, english, labels, y, x, kind, first, second in candidates:
            town = towns.get((first,second))
            if code in {"HK","MO"}:
                town = "香港" if code=="HK" else "澳门"
            elif not town:
                town = (towns.get((first,"")) or "")
                if not town.endswith("市"):
                    continue
            labels = [n for n in labels if n != town and n != town.rstrip("市")]
            if not labels:
                continue
            alias = sorted(set(labels[1:]+([english] if valid(english) else [])))
            groups[(town,town)].add("\t".join((labels[0], y, x, "g"+ref, GEOKIND[kind], "", "", "|".join(alias))))
    return groups

def wiki_places(cache):
    # Reject coordinate and jurisdiction conflicts instead of picking a random
    # claim, an old place of administration or one part of a distributed site.
    profiles = defaultdict(lambda: defaultdict(set))
    for source in ("culture", "monuments"):
        raw = json.loads((cache/(source+".json")).read_text("utf8"))["results"]["bindings"]
        for row in raw:
            def text(k):
                return row.get(k,{}).get("value","")
            ref = text("site").split("/")[-1]
            kind = WIKIKIND.get(text("kind").split("/")[-1]) if source=="culture" else "heritage"
            name = text("siteLabel")
            point = re.fullmatch(r"Point\(([-.0-9]+) ([-.0-9]+)\)", text("point"))
            if kind is None or not valid(name) or name==ref or not point:
                continue
            x,y = map(float,point.groups())
            if not (16<y<55 and 73<x<136):
                continue
            district = text("districtLabel")
            levels = (district,text("parentLabel"),text("provinceLabel"))
            if not valid(district) or not chinese(district) or district.endswith(("省","国")):
                continue
            cities = [n for n in levels if chinese(n) and n.endswith(("市","自治州","地区","地區","盟"))]
            city = cities[-1] if cities else district
            entry = profiles[ref]
            entry["key"].add((district,city))
            entry["kind"].add(kind)
            entry["point"].add((round(y,6),round(x,6)))
            entry["name"].add(name)
            en = text("english")
            if valid(en) and en!=name:
                entry["alias"].add(en)
            category = text("category")
            if valid(category,180):
                entry["category"].add("Category:"+category)
            image = urllib.parse.unquote(text("image").split("/")[-1])
            if valid(image,200) and "/" not in image:
                entry["image"].add(image)
    groups = defaultdict(set)
    for ref, entry in profiles.items():
        if len(entry["key"])!=1 or len(entry["point"])!=1 or len(entry["name"])!=1:
            continue
        y,x = next(iter(entry["point"]))
        name = next(iter(entry["name"]))
        kind = sorted(entry["kind"],key=lambda k:(k=="heritage", k))[0]
        category = sorted(entry["category"])[0] if len(entry["category"])==1 else ""
        values = (name,str(y),str(x),ref,kind,ref,category,"|".join(sorted(entry["alias"])),"|".join(sorted(entry["image"])))
        groups[next(iter(entry["key"]))].add("\t".join(values))
    return groups

def archive(out, name, groups):
    with (out/(name+".bin")).open("wb") as binary, (out/(name+".tsv")).open("w",encoding="utf8",newline="\n") as index:
        for (district,city), rows in sorted(groups.items()):
            data = gzip.compress(("\n".join(sorted(rows))+"\n").encode(),mtime=0)
            index.write(f"{district}\t{city}\t{binary.tell()}\t{len(data)}\t{len(rows)}\n")
            binary.write(data)
        print(name, len(groups), sum(map(len,groups.values())), binary.tell())

def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("cache", type=Path)
    parser.add_argument("--fetch",action="store_true")
    parser.add_argument("--out",type=Path,default=ASSETS)
    args = parser.parse_args()
    if args.fetch:
        fetch(args.cache)
    args.out.mkdir(parents=True,exist_ok=True)
    world(args.cache,args.out)
    archive(args.out,"geo61",get_places(args.cache))
    archive(args.out,"wiki61",enrich(wiki_places(args.cache),args.cache))
    with (args.out/"sources61.txt").open("w",encoding="utf8",newline="\n") as manifest:
        manifest.write("Converted by tools/poi_extra.py. Locality centres are not venue coordinates.\n")
        manifest.write("world61 and geo61: © GeoNames, CC BY 4.0, https://creativecommons.org/licenses/by/4.0/\n")
        manifest.write("wiki61: Wikidata structured statements, CC0 1.0, https://creativecommons.org/publicdomain/zero/1.0/\n")
        for path, url in source(args.cache):
            with path.open("rb") as f:
                digest = hashlib.file_digest(f,"sha256").hexdigest()
            manifest.write(f"{path.name}\t{digest}\t{url.split('?')[0]}\n")

if __name__=="__main__":
    main()
