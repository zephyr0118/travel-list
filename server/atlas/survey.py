"""Optional open-data stage. No pyosmium dependency at service runtime.

Use a fresh staging directory. The operation table contains typed, public
fields only. No free-text description, phone, personal name, or URL is stored.
"""
from __future__ import annotations

import argparse
from datetime import date
import gc
import json
import os
from pathlib import Path
import re
import sqlite3
import time

from .common import OSM_DATE, digest, readonly
from .regions import REGIONS

os.environ.setdefault("OSMIUM_POOL_THREADS", "1")
SOURCE_URL = REGIONS["china"][0]
_DENY = {"no", "private", "customers", "delivery", "permit", "military", "official", "agricultural",
         "forestry", "destination", "use_sidepath", "emergency", "restricted", "residents", "discouraged"}
_NO_FOOT = {"wall", "fence", "hedge", "block", "jersey_barrier", "retaining_wall", "debris",
            "guard_rail", "city_wall", "ditch", "construction", "stile", "wire_fence", "chain"}
_NO_DRIVE = _NO_FOOT | {"bollard", "bus_trap", "cycle_barrier", "kissing_gate", "turnstile",
                         "lift_gate", "swing_gate", "gate", "height_restrictor", "sally_port", "log"}
_NO_BIKE = _NO_FOOT | {"cycle_barrier", "kissing_gate", "turnstile", "sally_port"}
_WEEK = r"(?:Mo|Tu|We|Th|Fr|Sa|Su)"
_DAYS = rf"(?:{_WEEK}(?:-{_WEEK})?(?:,{_WEEK}(?:-{_WEEK})?)*|PH|SH)"
_CLOCK = r"(?:(?:[01]\d|2[0-3]):[0-5]\d|24:00)"
_SPAN = rf"{_CLOCK}-{_CLOCK}"
_TIME_SPEC = re.compile(rf"(?:(?:{_DAYS}) )?(?:{_SPAN}(?:,{_SPAN})*|off|closed|24/7)")
_DAYTAG = re.compile(r"[12]\d\d\d-\d\d-\d\d")
_BARRIER_TAGS = {"access", "barrier", "foot", "bicycle", "vehicle", "motor_vehicle", "motorcar", "locked",
                 "construction", "disused", "seasonal", "impassable", "ford", "highway", "military",
                 "access:conditional", "foot:conditional", "vehicle:conditional", "motor_vehicle:conditional",
                 "motorcar:conditional", "bicycle:conditional", "opening_hours"}
_INFO_TAGS = {"fee", "reservation", "wheelchair", "opening_hours", "access:conditional", "opening_hours:covid19"}
_RELATIONS = {"restriction", "restriction:vehicle", "restriction:bicycle", "restriction:motorcar",
              "restriction:motor_vehicle", "restriction:conditional", "restriction:foot"}


def verify(source, region="china"):
    if region not in REGIONS or not REGIONS[region][1] or digest(source) != REGIONS[region][1]:
        raise ValueError("An exact public source snapshot is required, see SOURCES.md")
    import osmium as osm
    with osm.io.Reader(str(source), osm.osm.NOTHING) as reader:
        if reader.header().get("osmosis_replication_timestamp") != OSM_DATE:
            raise ValueError("Unexpected OSM snapshot date")


def allowed(tags):
    """Bitmasks use the same directions on ways and at barriers."""
    if (tags.get("access") in _DENY or tags.get("locked") == "yes" or
            tags.get("construction") or tags.get("disused") == "yes" or tags.get("impassable") == "yes" or
            tags.get("seasonal") == "yes" or tags.get("access:conditional") or tags.get("ford") or
            tags.get("opening_hours") in ("closed", "off") or tags.get("military")):
        return 0
    result, barrier = 255, tags.get("barrier")
    if barrier in _NO_FOOT or tags.get("foot") in _DENY or tags.get("foot:conditional"):
        result &= 240
    if tags.get("vehicle") in _DENY or tags.get("vehicle:conditional"):
        result &= 15
    if ((barrier in _NO_BIKE and tags.get("bicycle") not in ("yes", "designated")) or
            tags.get("bicycle") in _DENY | {"dismount"} or tags.get("bicycle:conditional")):
        result &= 207
    if ((barrier in _NO_DRIVE and tags.get("motorcar") not in ("yes", "designated")) or
            tags.get("motor_vehicle") in _DENY or tags.get("motorcar") in _DENY or
            tags.get("motor_vehicle:conditional") or tags.get("motorcar:conditional")):
        result &= 63
    return result


def schedule(raw):
    if not raw or len(raw) > 256:
        return ""
    clauses = [re.sub(r"\s*([,:-])\s*", r"\1", " ".join(s.split())) for s in raw.split(";")]
    if len(clauses) > 10 or not all(_TIME_SPEC.fullmatch(s) for s in clauses):
        return ""
    return "; ".join(clauses)


def services(tags):
    result = {}
    for field, values in (("fee", {"yes", "no", "donation"}), ("wheelchair", {"yes", "no", "limited"}),
                          ("reservation", {"yes", "no", "recommended", "required", "members_only", "only"})):
        if tags.get(field) in values:
            result[field] = tags[field]
    if value := schedule(tags.get("opening_hours")):
        result["openingHours"] = value
        verified = tags.get("check_date:opening_hours") or tags.get("opening_hours:check_date")
        if verified and _DAYTAG.fullmatch(verified) and verified <= OSM_DATE[:10]:
            try:
                result["surveyDate"] = date.fromisoformat(verified).isoformat()
            except ValueError:
                pass
    return result


def restrictions(relation, tags, nodes, ways):
    if not any(k in tags for k in _RELATIONS):
        return
    # Conservatively disconnect a restricted junction for the affected modes
    # instead of guessing which turn is allowed. This can cause a detour.
    bits = 0
    if any(k in tags for k in ("restriction", "restriction:conditional", "restriction:vehicle")):
        bits |= 240
    if "restriction:motor_vehicle" in tags or "restriction:motorcar" in tags:
        bits |= 192
    if "restriction:bicycle" in tags:
        bits |= 48
    if "restriction:foot" in tags:
        bits |= 15
    for member in relation.members:
        if member.role == "via":
            if member.type == "n":
                nodes.append((member.ref, 255-bits))
            elif member.type == "w":
                ways.append((member.ref, 255-bits))


def survey(root, work, source, region="china"):
    import osmium as osm
    verify(source, region)
    start = time.monotonic()
    work.mkdir(parents=True, exist_ok=True)
    dest = root if region == "china" else root / region
    dest.mkdir(exist_ok=True)
    target, barriers = dest / "services.sqlite", work / "barriers.sqlite"
    if target.exists() or barriers.exists():
        raise ValueError("Build in a fresh directory")
    staging, data = sqlite3.connect(barriers), sqlite3.connect(target)
    for db in (staging, data):
        db.executescript("pragma cache_size=-8000; pragma temp_store=file; pragma journal_mode=off; pragma synchronous=off")
    staging.executescript("""
        create table blocked(id integer primary key, flags integer);
        create table restricted(id integer primary key, flags integer);
    """)
    data.execute("create table service(id text primary key, fields text) without rowid")
    pending_nodes, pending_ways, info = [], [], []
    def flush():
        staging.executemany("insert into blocked values(?,?) on conflict(id) do update set flags=flags&excluded.flags",
                            pending_nodes)
        staging.executemany("insert into restricted values(?,?) on conflict(id) do update set flags=flags&excluded.flags",
                            pending_ways)
        data.executemany("insert into service values(?,?)", info)
        staging.commit()
        data.commit()
        pending_nodes.clear()
        pending_ways.clear()
        info.clear()

    with readonly(root / "catalogue.sqlite") as db:
        for entity, fields in ((osm.osm.NODE, _BARRIER_TAGS | _INFO_TAGS - {"highway"}),
                               (osm.osm.WAY, _INFO_TAGS), (osm.osm.RELATION, _INFO_TAGS | _RELATIONS)):
            fields = fields - {"highway"}
            objects = osm.FileProcessor(str(source), entity).with_filter(osm.filter.KeyFilter(*sorted(fields)))
            for obj in objects:
                tags = dict(obj.tags)
                if obj.is_node() and (mask := allowed(tags)) != 255:
                    pending_nodes.append((obj.id, mask))
                elif obj.is_relation():
                    restrictions(obj, tags, pending_nodes, pending_ways)
                if not _INFO_TAGS.isdisjoint(tags):
                    ident = obj.type_str() + str(obj.id)
                    if (db.execute("select 1 from poi where id=? limit 1", (ident,)).fetchone() and
                            (fields_out := services(tags))):
                        info.append((ident, json.dumps(fields_out, separators=(",", ":"))))
                if len(info) + len(pending_nodes) + len(pending_ways) >= 8192:
                    flush()
            flush()
            del objects
            gc.collect()
            print(entity, "elapsed", round(time.monotonic()-start, 1), "s", flush=True)
    result = {name: con.execute("select count(*) from "+name).fetchone()[0]
              for name, con in (("blocked", staging), ("restricted", staging), ("service", data))}
    staging.close()
    data.execute("pragma user_version=1")
    data.commit()
    data.close()
    result.update(snapshotAt=OSM_DATE, source=REGIONS[region][0], sha256=digest(target))
    (dest / "services.json").write_text(json.dumps(result, ensure_ascii=False, indent=2), encoding="utf8")
    (work / "barriers.json").write_text(json.dumps({"region": region, "sha256": digest(barriers)}), encoding="utf8")
    print(result, flush=True)


if __name__ == "__main__":
    p = argparse.ArgumentParser(description=__doc__)
    p.add_argument("data", type=Path)
    p.add_argument("work", type=Path)
    p.add_argument("pbf", type=Path)
    p.add_argument("--region", choices=tuple(REGIONS), default="china")
    options = p.parse_args()
    survey(options.data, options.work, options.pbf, options.region)

