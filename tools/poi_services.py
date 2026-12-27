"""Keep closed, proposed and freight-only rail objects out of passenger searches.

A truncated OSM boundary is never repaired by drawing an artificial line.
An otherwise unassigned public feature may use its own explicit addr:city
tag and a unique, corroborating administrative relation. We retain no
street address, postcode, contact or other address fields.
"""
from collections import defaultdict
from math import cos, hypot, radians
import re

import osmium as osm

from poi_index import label

LIFECYCLE = ("abandoned", "disused", "demolished", "razed", "proposed", "construction")
STATION_TAGS = (("railway","station"), ("railway","halt"), ("building","train_station"))
PENDING = re.compile(r"(?:[（(](?:在建|预留站?|筹建|規劃中|規劃|建設中|规划中|规划|建设中|暂停运营|停用|废弃)[）)])|"
                     r"(?:货运站|貨運站)$|\b(?:freight only|under construction|disused station|planned station)\b",re.I)


def rail_exclusion(tags):
    """A station tag by itself does not establish public passenger service."""
    if tags.get("status") in {"closed","inactive","unavailable",*LIFECYCLE}:
        return "unavailable"
    for stage in LIFECYCLE:
        if tags.get(stage)=="yes" or any(tags.get(stage+":"+key) in {value,"yes"} for key,value in STATION_TAGS):
            return stage
    if tags.get("railway") in {"construction","proposed","abandoned","disused"}:
        return tags.get("railway")
    if (tags.get("construction") not in (None,"no") or "construction" in {
            tags.get("station"),tags.get("building"),tags.get("public_transport")} or
            PENDING.search(label(tags))):
        return "unavailable"
    if tags.get("access") in {"employees","permit","no","private","military"} or tags.get("military"):
        return "restricted"
    if tags.get("building")=="ruins" or tags.get("operational")=="no":
        return "disused"
    if (tags.get("public_transport")=="no" or tags.get("passenger")=="no" or
            tags.get("railway:traffic_mode")=="freight" or tags.get("train")=="no" and
            tags.get("station") not in {"subway","light_rail","monorail"} and
            not any(tags.get(mode)=="yes" for mode in ("subway","light_rail","tram","monorail"))):
        return "nonpassenger"
    return ""


def public_rail_services(builder):
    db=builder.db
    db.execute("CREATE TABLE IF NOT EXISTS rail_restriction(ref TEXT PRIMARY KEY,reason TEXT) WITHOUT ROWID")
    query=STATION_TAGS+tuple((state+":"+key,value) for state in LIFECYCLE for key,value in STATION_TAGS)
    entities=osm.osm.NODE|osm.osm.WAY|osm.osm.RELATION
    for obj in osm.FileProcessor(str(builder.pbf),entities).with_filter(osm.filter.TagFilter(*query)):
        reason=rail_exclusion(obj.tags)
        if reason:
            ref=("n" if obj.is_node() else "w" if obj.is_way() else "r")+str(obj.id)
            db.execute("INSERT OR REPLACE INTO rail_restriction VALUES(?,?)",(ref,reason))
    builder.report("unavailable rail IDs",list(db.execute("SELECT reason,count(*) FROM rail_restriction GROUP BY reason")))


def short(name):
    if len(name)>2 and name.endswith(("市","省","区","县")):
        return name[:-1]
    return name


class AdministrativeClaims:
    """Match only city names and administrative parents, never the nearest municipality."""
    def __init__(self,rows):
        self.by_name=defaultdict(set)
        self.places={}
        for line in rows:
            key,level,name,city,province,lat,lon,*_=line.split("\t")
            if not city or not province:
                continue
            ref=int(key[1:])
            self.places[ref]=(int(level),name,city,province,float(lat),float(lon))
            for value in (name,short(name),province+name,short(province)+name):
                if len(value)>1:
                    self.by_name[value].add(ref)

    def match(self,tags,lon,lat):
        if tags.get("addr:country") not in {None,"CN","China","中国","中國"}:
            return None
        city=tags.get("addr:city","").strip()
        province=tags.get("addr:province","").strip()
        if len(city)<2:
            return None
        def in_province(key):
            region=self.places[key][3]
            return not province or province in (region,short(region))
        def near(key,limit):
            y,x=self.places[key][-2:]
            return hypot((x-lon)*cos(radians(y)),y-lat)*111.2<=limit
        # The city field must identify a unique parent. A county requires
        # both its full name and a unique certified link to its own parent.
        matches=[i for i in self.by_name.get(city,()) if in_province(i)]
        parents=[i for i in matches if self.places[i][0] in (4,5)]
        if len(parents)==1:
            parent=parents[0]
            level,name,_,region,_,_=self.places[parent]
            if not near(parent,120):
                return None
            county=None
            for k in ("addr:district","addr:county","addr:city_district"):
                value=tags.get(k,"").strip()
                if not value:
                    continue
                valid=[i for i in self.by_name.get(value,()) if self.places[i][0]==6 and
                       self.places[i][2:4]==(name,region) and self.places[i][1]==value]
                if len(valid)!=1 or county is not None and county!=valid[0] or not near(valid[0],60):
                    return None
                county=valid[0]
            return (county,parent,None) if level==5 else (county,None,parent)
        if parents or len(matches)!=1:
            return None
        county=matches[0]
        level,name,parent,region,_,_=self.places[county]
        if level!=6 or city!=name or not near(county,60):
            return None
        parents=[i for i in self.by_name.get(parent,()) if self.places[i][0] in (4,5) and
                 self.places[i][1]==parent and self.places[i][3]==region]
        if len(parents)!=1 or not near(parents[0],120):
            return None
        ref=parents[0]
        return (county,ref,None) if self.places[ref][0]==5 else (county,None,ref)


def public_locality_claims(builder):
    db=builder.db
    db.execute("""CREATE TABLE IF NOT EXISTS locality_claim(
        ref TEXT PRIMARY KEY,district INTEGER,city INTEGER,municipality INTEGER) WITHOUT ROWID""")
    areas=AdministrativeClaims(builder.administrative_rows())
    wanted={}
    # Keep streets and access points bound to complete geometry only.
    excluded={"street","pedestrian","primary","secondary","tertiary","living_street",
              "entrance","exit","visitor","subway_entrance","ticket","gate"}
    for ref,x,y,data in db.execute("SELECT ref,x,y,data FROM sites WHERE coalesce(district,city,municipality) IS NULL"):
        if ref not in builder.deny and data.split("\t",5)[4] not in excluded:
            wanted[ref]=(x,y)
    if not wanted:
        return
    ids={int(ref[1:]) for ref in wanted}
    entities=osm.osm.NODE|osm.osm.WAY|osm.osm.RELATION
    for obj in osm.FileProcessor(str(builder.pbf),entities).with_filter(osm.filter.IdFilter(ids)):
        ref=("n" if obj.is_node() else "w" if obj.is_way() else "r")+str(obj.id)
        if ref not in wanted:
            continue
        placed=areas.match(obj.tags,*wanted[ref])
        if placed is not None:
            db.execute("INSERT OR REPLACE INTO locality_claim VALUES(?,?,?,?)",(ref,*placed))
    builder.report("explicit city labels",db.execute("SELECT count(*) FROM locality_claim").fetchone()[0])
