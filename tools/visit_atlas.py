"""Offline, optional map detail for published visitor guides (not routing).

Data © OpenStreetMap contributors, ODbL 1.0.
https://www.openstreetmap.org/copyright
Use the matching Geofabrik PBF and sparse index made by national_atlas.py
or server/atlas/build_roads.py. No requests. The input index is read-only.

  python tools/visit_atlas.py china china.pbf china.nodes --work WORK
  python tools/visit_atlas.py pack --work WORK --out app/src/main/assets/visits

Only frames referenced by the editorial catalogue are shipped. The scratch
names list is for checking individual references. No raw labels, user data,
addresses, inferred connections or routing instructions go into the drawing.
"""
from __future__ import annotations

import argparse
from collections import defaultdict
import gzip
import hashlib
import io
import json
import os
from pathlib import Path
from struct import pack

os.environ.setdefault("OSMIUM_POOL_THREADS", "2")
os.environ.setdefault("OPENBLAS_NUM_THREADS", "1")
import numpy as np
import osmium as osm
import shapely as geo

from walk_atlas import blocked, direction

AREAS = json.loads(Path(__file__).with_name("visit_areas.json").read_text("utf8"))
CELL = 250_000  # 0.025 degrees in the sparse node index
MARGIN = 30_000
DTYPE = [("ref", "<i8"), ("lon", "<i4"), ("lat", "<i4")]


def grid(area, margin):
    south, west, north, east = (round(v*1e7) for v in area)
    for y in range((south-margin)//CELL, (north+margin)//CELL+1):
        for x in range((west-margin)//CELL, (east+margin)//CELL+1):
            yield y*16_000+x


def points(index, boxes):
    """Only materialize nodes in and immediately next to the reviewed frames."""
    pages = {key for area in boxes.values() for key in grid(area, MARGIN)}
    by_cell = defaultdict(list)
    for name, area in boxes.items():
        for key in grid(area, MARGIN):
            by_cell[key].append((name, tuple(round(v*1e7) for v in area)))
    data = np.memmap(index, mode="r", dtype=DTYPE)
    lookup = np.zeros(max(pages)+1, dtype=bool)
    lookup[list(pages)] = True
    found = {}
    for start in range(0, len(data), 1_000_000):
        part = data[start:start+1_000_000]
        cells = (part["lat"]//CELL)*16_000 + part["lon"]//CELL
        rows = part[lookup[cells.clip(0,len(lookup)-1)] & (cells < len(lookup))]
        for key, x, y in rows.tolist():
            hits = [name for name,(s,w,n,e) in by_cell[(y//CELL)*16_000+x//CELL]
                    if s-MARGIN <= y <= n+MARGIN and w-MARGIN <= x <= e+MARGIN]
            if hits:
                found[key] = (x/10, y/10, hits)
    return found


def shape_type(tags, closed):
    if tags.get("military") or tags.get("landuse") == "military" or tags.get("construction") or tags.get("indoor"):
        return None
    if closed:
        if tags.get("natural") == "water" or tags.get("waterway") == "riverbank":
            return 1
        if tags.get("leisure") in ("park","garden") or tags.get("landuse") in ("grass","forest","meadow") or \
                tags.get("natural") in ("wood","grassland","scrub"):
            return 0
        if tags.get("building") not in (None, "no", "construction", "ruins") and not blocked(tags):
            return 2
    if tags.get("waterway") in ("canal","stream","river"):
        return 3
    if direction(tags):
        if tags.get("highway") == "steps":
            return 6
        if tags.get("highway") in ("residential","tertiary","unclassified","living_street","service"):
            return 4
        return 5
    return None


def draw(frame, items, dest):
    south, west, north, east = (round(v*1e6) for v in frame)
    clip = geo.box(west,south,east,north)
    shapes = []
    for kind, ll in items:
        feature = geo.Polygon(ll) if kind < 3 else geo.LineString(ll)
        if not feature.is_valid or not feature.intersects(clip):
            continue
        for part in geo.get_parts(feature.intersection(clip)):
            if (kind < 3 and part.geom_type != "Polygon") or (kind >= 3 and part.geom_type != "LineString"):
                continue
            part = part.simplify(1.6, preserve_topology=True)
            if kind < 3:
                if part.area < 100 or part.interiors:
                    continue
                part = part.exterior
            if part.length < 3:
                continue
            coords = list(dict.fromkeys((round(y),round(x)) for x,y in part.coords)) if kind < 3 else [
                (round(y),round(x)) for x,y in part.coords]
            if (3 if kind < 3 else 2) <= len(coords) <= 4000:
                shapes.append((kind, coords))
    raw = io.BytesIO()
    raw.write(pack(">4siiiiI", b"VMP1", south, west, north, east, len(shapes)))
    for kind, coords in sorted(shapes, key=lambda v:v[0]):
        raw.write(pack(">BH", kind,len(coords)))
        for y,x in coords:
            raw.write(pack(">ii",y,x))
    dest.write_bytes(gzip.compress(raw.getvalue(),compresslevel=9,mtime=0))
    return len(shapes), len(raw.getvalue())


def collect(region, source, index, work):
    work.mkdir(exist_ok=True, parents=True)
    frames = AREAS[region]
    located = points(index, frames)
    print(region,len(located),"nearby nodes",flush=True)
    outlines = defaultdict(list)
    labels = defaultdict(list)

    def log(ident,tags,point):
        place = tags.get("name") or tags.get("name:zh")
        if not place or blocked(tags) or tags.get("military") or tags.get("shop") or tags.get("office"):
            return
        x,y,groups = point
        for name in groups:
            s,w,n,e = frames[name]
            if s <= y/1e6 <= n and w <= x/1e6 <= e:
                kind = next((tags.get(t) for t in ("historic","tourism","leisure","natural","amenity",
                             "building","bridge","highway","entrance") if tags.get(t)), "-")
                labels[name].append([ident,place,round(y),round(x),kind])

    keys = ("name","name:zh","highway","natural","building","waterway","leisure","landuse")
    for obj in osm.FileProcessor(str(source),osm.osm.WAY).with_filter(osm.filter.KeyFilter(*keys)):
        nodes = obj.nodes
        if len(nodes)<2 or nodes[0].ref not in located:
            continue
        pts = [located.get(node.ref) for node in nodes]
        if None in pts:
            continue
        ll = [(x,y) for x,y,_ in pts]
        closed = len(ll)>=4 and ll[0]==ll[-1]
        if obj.tags.get("name") or obj.tags.get("name:zh"):
            shape = geo.Polygon(ll) if closed else geo.LineString(ll)
            if shape.is_valid:
                anchor = shape.representative_point() if closed else shape.interpolate(.5, normalized=True)
                log("w"+str(obj.id),obj.tags,(anchor.x,anchor.y,pts[0][2]))
        kind = shape_type(obj.tags,closed)
        if kind is not None:
            for group in pts[0][2]:
                outlines[group].append((kind,ll))
    print(region,"ways finished",flush=True)
    nodes = osm.FileProcessor(str(source),osm.osm.NODE).with_filter(osm.filter.KeyFilter("name","name:zh"))
    for obj in nodes:
        point = located.get(obj.id)
        if point:
            log("n"+str(obj.id),obj.tags,point)
    meta = {}
    for name,frame in frames.items():
        target = work/(name+".vmp")
        size,raw = draw(frame,outlines[name],target)
        meta[name] = [size,raw,target.stat().st_size]
        (work/(name+".json")).write_text(json.dumps(labels[name],ensure_ascii=False),"utf8")
    with source.open("rb") as f:
        meta["sourceSHA256"] = hashlib.file_digest(f,"sha256").hexdigest()
    (work/(region+"-stats.json")).write_text(json.dumps(meta,indent=2),"utf8")
    print(region,meta,flush=True)


def publish(work, out):
    guides = json.loads((out/"catalogue.json").read_text("utf8"))
    regions = {name:r for r,boxes in AREAS.items() for name in boxes}
    # Match by immutable OSM reference, never by array position or fuzzy name.
    # A new upstream extract must be reviewed if an accepted marker has moved.
    outputs = []
    for key in sorted({g["map"] for g in guides if g.get("map")}):
        attrs = json.loads((work/(regions[key]+"-stats.json")).read_text("utf8"))[key]
        if not 0 < attrs[0] <= 9000 or attrs[1] > 1_600_000:
            raise ValueError((key,attrs))
        asset = key+".vmp"
        refs = {r[0]:(r[2],r[3]) for r in json.loads((work/(key+".json")).read_text("utf8"))}
        for guide in guides:
            if guide.get("map") != key:
                continue
            for stop in guide["steps"]:
                if not any(field in stop for field in ("ref","x","y")):
                    continue
                if refs.get(stop.get("ref")) != (stop.get("y"), stop.get("x")):
                    raise ValueError((key,stop["name"],"unresolved or changed location"))
        packed = (work/asset).read_bytes()
        if len(packed)!=attrs[2] or len(gzip.decompress(packed))!=attrs[1]:
            raise ValueError((key,"corrupt map"))
        outputs.append((asset,packed))
    for asset, packed in outputs:
        (out/asset).write_bytes(packed)


if __name__ == "__main__":
    ap = argparse.ArgumentParser()
    ap.add_argument("region",choices=[*AREAS,"pack"])
    ap.add_argument("source",type=Path,nargs="?")
    ap.add_argument("index",type=Path,nargs="?")
    ap.add_argument("--work",type=Path,required=True)
    ap.add_argument("--out",type=Path)
    args = ap.parse_args()
    if args.region == "pack":
        publish(args.work,args.out)
    else:
        collect(args.region,args.source,args.index,args.work)
