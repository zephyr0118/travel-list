"""Small, offline incremental-build and administrative-boundary fixtures."""
from __future__ import annotations

from contextlib import closing, redirect_stdout
import gzip
import io
import json
from pathlib import Path
import sqlite3
import tempfile
import unittest

from atlas import Atlas
from atlas.build import _SCHEMA
from atlas.common import SOURCE_COMMIT, OSM_DATE, VERSION, digest
from atlas.extend import extend
from atlas.eu_access import classify
from atlas.europe import CATALUNYA, LANGUEDOC, municipality, sign
from atlas.international import area_label, city_alias
from atlas.regional import _layer, category, names
from atlas.regions import JAPANESE, REGIONS, SOUTH_KOREA, SINGAPORE, pack_hint, timezone_hint


class Extensions(unittest.TestCase):
    def test_european_municipal_codes_and_station_signs(self):
        region = {"admin_level": "8", "boundary": "administrative"}
        city = dict(region, name="Barcelona", **{"ine:municipio": "08019", "ref:ine": "08019300000"})
        self.assertEqual(municipality(city, CATALUNYA), ("巴塞罗那", "city"))
        for code in ("", "08020", "28079"):
            bad = {**city, "ine:municipio": code}
            self.assertEqual(municipality(bad, CATALUNYA), ("", ""))
        city = dict(region, name="Perpignan", **{"ref:INSEE": "66136"})
        self.assertEqual(municipality(city, LANGUEDOC), ("佩皮尼昂", "city"))
        self.assertEqual(municipality(dict(city, admin_level="7"), LANGUEDOC), ("", ""))
        self.assertEqual(municipality(city, CATALUNYA), ("", ""))
        self.assertEqual(names({"name":"Sant Pau | Dos de Maig"}, "metro", CATALUNYA),
                         ("Sant Pau - Dos de Maig", ""))
        self.assertEqual(sign("Foo | Bar | Baz"), "Foo | Bar | Baz")
        self.assertIn("Sants Estacio", names({"name":"Sants Estació"}, "metro", CATALUNYA)[1].split("|"))
        self.assertIn("Gare de Perpignan", names({"name":"Perpignan"}, "station", LANGUEDOC)[1].split("|"))
        self.assertEqual(timezone_hint((41.379, 2.14)), "Europe/Madrid")
        self.assertEqual(timezone_hint((42.696, 2.88)), "Europe/Paris")

    def test_only_public_ground_level_doors(self):
        lift = {"highway":"elevator", "wheelchair":"yes", "level":"0;-1"}
        self.assertEqual(classify(lift, True), "lift")
        for invalid in ({"level":"-1;-2"}, {"access":"private"}, {"wheelchair":"limited"},
                        {"foot:conditional":"no @ night"}, {"door:conditional":"no @ weekends"},
                        {"foot":"no"}, {"indoor":"yes"}, {"name":"Private"}, {"highway":"steps"}):
            self.assertEqual(classify({**lift, **invalid}, True), "", invalid)
        self.assertEqual(classify({"railway":"subway_entrance"}, False), "")
        self.assertEqual(classify({"railway":"subway_entrance"}, True), "portal")
        self.assertEqual(classify({"entrance":"main", "access":"no"}, False), "")
        self.assertEqual(classify({"entrance":"yes"}, False), "")
        self.assertEqual(classify({"entrance":"main", "level":"0"}, False), "gate")

    def test_all_administrative_layers(self):
        for region in JAPANESE:
            self.assertEqual(_layer({"admin_level":"7","name":"福岡市"}, region), "city")
            self.assertEqual(_layer({"admin_level":"8","name":"博多区"}, region), "district")
            self.assertFalse(_layer({"admin_level":"4","name":"福岡県"}, region))
            self.assertEqual(_layer({"admin_level":"7","name":"田尻町"}, region), "city")
            self.assertEqual(_layer({"admin_level":"7","name":"十津川村"}, region), "city")
            self.assertFalse(_layer({"admin_level":"10","name":"田尻町"}, region))
        self.assertEqual(_layer({"admin_level":"4","name":"臺北市"}, "taiwan"), "city")
        self.assertEqual(_layer({"admin_level":"6","name":"大安區"}, "taiwan"), "district")

    def test_japanese_walks_and_operator_identity(self):
        region = "kansai"
        self.assertEqual(category({"highway":"steps"},region),"walkway")
        self.assertFalse(category({"highway":"steps","foot":"no"},region))
        self.assertFalse(category({"highway":"steps","indoor":"yes"},region))
        self.assertFalse(category({"highway":"service"},region))
        self.assertEqual(category({"landuse":"recreation_ground","name":"登大路園地"},region),"park")
        label, alt = names({"name":"京都","operator":"近畿日本鉄道"}, "station", region)
        self.assertEqual(label,"京都駅")
        self.assertIn("近鉄京都駅",alt.split("|"))
        self.assertNotIn("JR京都駅",alt.split("|"))

    def test_public_regions_and_zones(self):
        for lat, lon, region, zone in (
                (33.59,130.41,"kyushu","Asia/Tokyo"), (33.51,130.52,"kyushu","Asia/Tokyo"),
                (34.39,132.45,"chugoku","Asia/Tokyo"), (43.06,141.35,"hokkaido","Asia/Tokyo"),
                (42.77,141.69,"hokkaido","Asia/Tokyo"), (43.19,140.99,"hokkaido","Asia/Tokyo"),
                (34.69,135.50,"kansai","Asia/Tokyo"), (35.68,139.77,"kanto","Asia/Tokyo"),
                (25.16,121.44,"taiwan","Asia/Taipei"), (37.55,126.97,SOUTH_KOREA,"Asia/Seoul"),
                (35.11,129.04,SOUTH_KOREA,"Asia/Seoul"), (33.49,126.49,SOUTH_KOREA,"Asia/Seoul"),
                (1.34,103.99,SINGAPORE,"Asia/Singapore"), (22.3,114.17,"china",None)):
            self.assertEqual(pack_hint((lat,lon)),region)
            self.assertEqual(timezone_hint((lat,lon)),zone)

    def test_municipalities(self):
        self.assertEqual(area_label({"admin_level":"4","name":"서울특별시"}, SOUTH_KOREA), ("首尔","city"))
        self.assertEqual(area_label({"admin_level":"6","name":"종로구"}, SOUTH_KOREA), ("종로구","district"))
        self.assertEqual(area_label({"admin_level":"6","name":"가평군"}, SOUTH_KOREA), ("加平郡","city"))
        self.assertEqual(area_label({"admin_level":"6","name":"기장군"}, SOUTH_KOREA), ("기장군","district"))
        self.assertFalse(area_label({"admin_level":"4","name":"개성시"},SOUTH_KOREA)[1])
        self.assertFalse(area_label({"admin_level":"6","name":"옹진군","wikidata":"Q483530"},SOUTH_KOREA)[1])
        self.assertNotEqual(city_alias("광주시"),city_alias("광주"))
        self.assertNotEqual(city_alias("广州"),city_alias("광주시"))
        self.assertNotEqual(city_alias("丽水"),city_alias("여수시"))
        self.assertEqual(area_label({"admin_level":"2","ISO3166-1":"SG"}, SINGAPORE), ("新加坡","city"))
        self.assertEqual(area_label({"admin_level":"6","name":"Daerah Johor Bahru"}, SINGAPORE), ("",""))
        self.assertEqual(city_alias("福冈"), "福岡")
        self.assertEqual(city_alias("busan"), "釜山")
        tags = {"railway":"station","name":"서울","name:zh":"首尔","name:en":"Seoul"}
        label, aliases = names(tags, category(tags), SOUTH_KOREA)
        self.assertEqual(label, "서울역")
        self.assertIn("首尔站", aliases.split("|"))
        self.assertEqual(category(dict(tags,access="private")), "")

    def test_extend_immutable_catalogue_and_reject_second_write(self):
        with tempfile.TemporaryDirectory() as temp:
            stage = Path(temp).resolve()
            root, work, out = stage/"original", stage/"stage", stage/"new"
            (root/"walk").mkdir(parents=True)
            work.mkdir()
            dbfile = root/"catalogue.sqlite"
            with closing(sqlite3.connect(dbfile)) as db, db:
                db.executescript(_SCHEMA)
                db.execute("pragma user_version="+str(VERSION))
                db.execute("create index poi_id on poi(id)")
                db.execute("create index term_name on term(name,row_num,score)")
            for fname in ("photo61.tsv","poi61-source.txt","sources61.txt","island-walk.json",
                          "walk/streets.bin","walk/streetkeys.bin"):
                (root/fname).write_bytes(b"test")
            meta = dict(points=0,labels=0,omitted=0,tiles=0,photos=0,sourceCommit=SOURCE_COMMIT,
                        version=VERSION, osmAt=OSM_DATE,files={f.relative_to(root).as_posix():digest(f)
                             for f in root.rglob("*") if f.is_file()})
            (root/"manifest.json").write_text(json.dumps(meta),encoding="utf8")
            row = ["台北市", "士林區", "样本車站", 25.2, 121.5, "n19", "station", "", "", "样本车站", "", "", ""]
            data = work/"places.jsonl.gz"
            with gzip.open(data,"wt",encoding="utf8") as stream:
                for _ in range(2):
                    stream.write(json.dumps(row)+"\n")
            spec = dict(region="taiwan",source=REGIONS["taiwan"][0],sourceSha256=REGIONS["taiwan"][1],
                        sha256=digest(data),snapshotAt=OSM_DATE,points=2)
            (work/"places.json").write_text(json.dumps(spec),encoding="utf8")
            with redirect_stdout(io.StringIO()):
                report = extend(root, out, [work])
            self.assertEqual(report["points"], 1)
            self.assertEqual(Atlas(out).place("样本车站","台北")["point"]["id"], "n19")
            self.assertEqual(digest(dbfile), meta["files"]["catalogue.sqlite"])
            self.assertEqual(Atlas(root).health()["points"],0)
            self.assertFalse((out/"catalogue.sqlite").samefile(dbfile))
            with self.assertRaises(ValueError):
                extend(root,out,[work])
            with self.assertRaises(ValueError):
                extend(out,stage/"second",[work])
            before = digest(out/"catalogue.sqlite")
            row[9] = "样本车站|样本新别名站"
            additional = list(row)
            additional[5], additional[2], additional[9] = "n20", "新增公园", ""
            additional[6] = "park"
            with gzip.open(data,"wt",encoding="utf8") as stream:
                for revised in (row, row, additional):
                    stream.write(json.dumps(revised)+"\n")
            spec.update(compiler=2,points=3,sha256=digest(data))
            (work/"places.json").write_text(json.dumps(spec),encoding="utf8")
            with redirect_stdout(io.StringIO()):
                result = extend(out,stage/"augmented",[work],augment=True)
            self.assertEqual(digest(out/"catalogue.sqlite"),before)
            self.assertEqual(result["points"],2)
            self.assertEqual(result["labels"],report["labels"]+2)
            self.assertEqual(Atlas(stage/"augmented").place("新增公园","台北")["point"]["id"],"n20")
            data.write_bytes(b"changed")
            with self.assertRaises(ValueError):
                extend(root,stage/"broken",[work])

