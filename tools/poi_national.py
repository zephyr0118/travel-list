"""Stream Geofabrik's China PBF into independent compressed public POI blocks.

The sparse location file must come from this exact extract. It consists of sorted
little-endian (signed int64 id, int32 lonE7, int32 latE7) records. A read-only
memory map serves way coordinates. All large joins are on a scratch SQLite file.
No private address tags, contact details, account names or user IDs are retained.
"""
import argparse
import gzip
import hashlib
import json
from pathlib import Path
import re
import sqlite3
from time import monotonic
import zlib

import numpy as np
import osmium as osm
import shapely as geo
from poi_index import ASSETS, NAME, classification, label, make_row, safe
from city_privacy import restricted, PRIVATE_KINDS
from map_labels import public_map_label

RECORD = np.dtype([("id","<i8"),("lon","<i4"),("lat","<i4")])
ADMIN = {"4", "5", "6"}
OPEN_LINES = {"street", "bridge", "pier", "citywalls"}
GATE_LABEL = re.compile(r"(?:[东南西北正侧前后主一二三四五六七八九十0-9ABCD]{0,4}号?(?:门|入口|出口|大门|检票口|售票处|游客中心|检票处))$")
NORMAL_NAME = re.compile("[一-龥a-zA-Z]")
LANDMARK = {"park","gallery","museum","attraction","castle","theme_park","aquarium","zoo",
            "arts_centre","garden","heritage","place_of_worship","temple","archaeological_site",
            "university","national_park","nature_reserve","protected_area","water_park","library"}
MAX_WAY_NODES = 175_000


def usable(name):
    return bool(safe(name) and NORMAL_NAME.search(name) and not re.search(r"[0-9]{7,}|https?://|www\.",name,re.I))


def gate_type(tags):
    if tags.get("access") in {"private","no","military","customers"} or tags.get("military"):
        return ""
    if tags.get("entrance") in {"main","yes","entrance","exit"}:
        return "exit" if tags.get("entrance")=="exit" else "entrance"
    if tags.get("shop")=="ticket" or tags.get("tourism")=="information" and tags.get("information")=="ticket_office":
        return "ticket"
    if tags.get("information")=="visitor_centre":
        return "visitor"
    return ""


def transport_kind(tags):
    if tags.get("access") not in {None,"yes","public","permissive","designated"} or tags.get("military"):
        return None
    if tags.get("amenity") in {"parking","taxi","bus_station"}:
        return tags.get("amenity")
    if tags.get("highway")=="bus_stop" or tags.get("public_transport")=="platform" and tags.get("bus")=="yes":
        return "bus_stop"
    if tags.get("historic")=="city_gate":
        return "city_gate"
    if tags.get("barrier")=="gate" and not tags.get("entrance"):
        return "gate"
    if tags.get("tourism")=="information" and tags.get("information") in {"visitor_centre","office"}:
        return "visitor"
    return None


def feature_kind(tags,name):
    transport=transport_kind(tags)
    if transport=="gate":
        return classification(tags,name) or transport
    return transport or classification(tags,name)


def area_tag(tags):
    return {k:v for k,v in dict(tags).items() if NAME.fullmatch(k) or
            k in {"wikidata","wikipedia","wikimedia_commons","name:zh","name"}}


def geometry(coords):
    if len(coords)<4 or not np.array_equal(coords[0],coords[-1]):
        return None
    poly=geo.Polygon(coords)
    if not poly.is_valid:
        poly=geo.make_valid(poly)
    return poly if not poly.is_empty and poly.area>0 else None


class Build:
    from poi_services import public_rail_services, public_locality_claims
    from poi_access import public_gate_nodes, public_gate_relations, public_gate_outlines, public_gate_paths, public_gate_bindings

    def __init__(self,pbf,nodes,db,deny):
        self.deny=deny
        self.pbf=pbf
        self.start=monotonic()
        self.db=db
        self.points=np.memmap(nodes,mode="r",dtype=RECORD)
        # libosmium can reserve a page at the end. Only accept a zero-filled tail.
        count=len(self.points)
        while count and self.points["id"][count-1]==0:
            count-=1
        self.points=self.points[:count]
        assert count and self.points[0]["id"]>0 and self.points[-1]["id"]>self.points[0]["id"]
        db.executescript("""
            PRAGMA cache_size=-32768;
            PRAGMA temp_store=FILE;
            PRAGMA journal_mode=WAL;
            PRAGMA synchronous=NORMAL;
            CREATE TABLE IF NOT EXISTS complete(stage TEXT PRIMARY KEY);
            CREATE TABLE IF NOT EXISTS rel(
                id INTEGER PRIMARY KEY,name TEXT,level INTEGER,code TEXT,kind TEXT,tags TEXT);
            CREATE TABLE IF NOT EXISTS edges(
                rel INTEGER,way INTEGER,inner INTEGER, PRIMARY KEY(rel,way)) WITHOUT ROWID;
            CREATE TABLE IF NOT EXISTS boundary(id INTEGER PRIMARY KEY,coords BLOB);
            CREATE TABLE IF NOT EXISTS parent(child INTEGER PRIMARY KEY,ref INTEGER);
            CREATE TABLE IF NOT EXISTS anchor(rel INTEGER PRIMARY KEY,node INTEGER);
            CREATE TABLE IF NOT EXISTS admin(
                rel INTEGER PRIMARY KEY,x REAL,y REAL,x0 REAL,y0 REAL,x1 REAL,y1 REAL,reference TEXT);
            CREATE TABLE IF NOT EXISTS sites(
                id INTEGER PRIMARY KEY, ref TEXT UNIQUE, x REAL, y REAL, data TEXT,
                district INTEGER, city INTEGER, municipality INTEGER);
            CREATE TABLE IF NOT EXISTS gates(
                id INTEGER PRIMARY KEY, x REAL, y REAL, kind TEXT, name TEXT);
            CREATE TABLE IF NOT EXISTS attached(
                id INTEGER, target INTEGER, name TEXT, PRIMARY KEY(id,target)) WITHOUT ROWID;
        """)

    def report(self,*parts):
        print(f"{monotonic()-self.start:.1f}s",*parts,flush=True)

    def run(self,name):
        if self.db.execute("SELECT 1 FROM complete WHERE stage=?",(name,)).fetchone():
            self.report("cached",name)
            return
        self.report("begin",name)
        getattr(self,name)()
        self.db.execute("INSERT INTO complete VALUES(?)",(name,))
        self.db.commit()
        self.db.execute("PRAGMA wal_checkpoint(TRUNCATE)")
        self.report("done",name)

    def rows(self,kind,*keys):
        scan=osm.FileProcessor(str(self.pbf),kind)
        if keys:
            scan=scan.with_filter(osm.filter.KeyFilter(*keys))
        return scan

    def relations(self):
        count=0
        for r in self.rows(osm.osm.RELATION,"name","name:zh"):
            t=r.tags
            title=label(t)
            if not usable(title):
                continue
            admin=t.get("boundary")=="administrative" and t.get("admin_level") in ADMIN
            if admin:
                preferred=t.get("name:zh-Hans") or t.get("name:zh")
                if usable(preferred):
                    title=preferred
            kind="admin" if admin else feature_kind(t,title)
            if not kind or not admin and t.get("type") not in {"site","multipolygon","boundary"}:
                continue
            code=t.get("division_code","")
            level=int(t.get("admin_level")) if admin else 0
            tags="{}" if admin else json.dumps(area_tag(t),ensure_ascii=False)
            self.db.execute("INSERT OR REPLACE INTO rel VALUES(?,?,?,?,?,?)",
                            (r.id,title,level,code,kind,tags))
            edges=[]
            for m in r.members:
                if admin and m.type=="n" and m.role in {"admin_centre","label"}:
                    command="REPLACE" if m.role=="admin_centre" else "IGNORE"
                    self.db.execute("INSERT OR "+command+" INTO anchor VALUES (?,?)",(r.id,m.ref))
                elif admin and m.type=="r" and m.role=="subarea":
                    self.db.execute("INSERT OR IGNORE INTO parent VALUES (?,?)",(m.ref,r.id))
                elif m.type=="w" and m.role in {"","outer","inner","perimeter"}:
                    edges.append((r.id,m.ref,int(m.role=="inner")))
            self.db.executemany("INSERT OR IGNORE INTO edges VALUES(?,?,?)",edges)
            count+=1
        self.report("relations",count)

    def way_coords(self,batch):
        refs=np.fromiter((n for _,ids,_ in batch for n in ids),dtype=np.int64)
        if not len(refs):
            return
        ix=np.searchsorted(self.points["id"],refs)
        ix.clip(max=len(self.points)-1,out=ix)
        points=self.points[ix]
        correct=points["id"]==refs
        coords=np.column_stack((points["lon"],points["lat"]))
        pos=0
        for ref,ids,info in batch:
            end=pos+len(ids)
            if correct[pos:end].all():
                yield ref,ids,info,coords[pos:end]
            pos=end

    def batches(self,rows):
        batch=[]
        total=0
        for ref,ids,info in rows:
            if len(ids)<2:
                continue
            batch.append((ref,ids,info))
            total+=len(ids)
            if total>=MAX_WAY_NODES:
                yield from self.way_coords(batch)
                batch=[]
                total=0
        if batch:
            yield from self.way_coords(batch)

    def boundaries(self):
        wanted=[a[0] for a in self.db.execute("SELECT DISTINCT way FROM edges")]
        scan=self.rows(osm.osm.WAY).with_filter(osm.filter.IdFilter(wanted))
        def stream():
            for w in scan:
                yield w.id,[n.ref for n in w.nodes],None
        total=0
        for ref,_,_,coords in self.batches(stream()):
            self.db.execute("INSERT OR REPLACE INTO boundary VALUES(?,?)",(ref,zlib.compress(coords.tobytes(),1)))
            total+=1
            if total%30000==0:
                self.db.commit()
                self.report("boundary ways",total)
        self.report("complete geometries",total,"of",len(wanted))

    def relation_geometry(self,ref):
        lines=[[],[]]
        sql="""SELECT e.inner,b.coords FROM edges e JOIN boundary b ON e.way=b.id WHERE e.rel=? ORDER BY e.way"""
        for inner,blob in self.db.execute(sql,(ref,)):
            xy=np.frombuffer(zlib.decompress(blob),dtype="<i4").reshape(-1,2)/1e7
            lines[inner].append(geo.LineString(xy))
        def rings(parts):
            if not parts:
                return []
            return [p for p in geo.get_parts(geo.polygonize(parts)) if not p.is_empty and p.is_valid and p.area>0]
        outer=rings(lines[0])
        if not outer:
            return []
        holes=rings(lines[1])
        if holes:
            remove=geo.union_all(holes)
            outer=[p.difference(remove) for p in outer]
        return sorted((p for p in outer if not p.is_empty),key=lambda p:-p.area)

    def add(self,ref,tags,point,kind):
        if point.is_empty or not (15<=point.y<=56 and 72<=point.x<=137):
            return
        row=make_row(tags,ref,point,kind)
        self.db.execute("INSERT OR IGNORE INTO sites(ref,x,y,data) VALUES(?,?,?,?)",
                        (ref,point.x,point.y,row))

    def named_relations(self):
        for ref,kind,rawtags in self.db.execute("SELECT id,kind,tags FROM rel WHERE level=0"):
            try:
                shapes=self.relation_geometry(ref)
                if not shapes or len(shapes)>1 and shapes[0].area<3*shapes[1].area:
                    continue
                self.add("r"+str(ref),json.loads(rawtags),shapes[0].representative_point(),kind)
            except (ValueError,geo.errors.GEOSException):
                continue

    def named_nodes(self):
        done=gates=0
        for n in self.rows(osm.osm.NODE,"name","name:zh","entrance","shop","information"):
            t=n.tags
            name=label(t)
            gate=gate_type(t)
            if gate:
                self.db.execute("INSERT OR REPLACE INTO gates VALUES(?,?,?,?,?)",
                                (n.id,n.location.lon,n.location.lat,gate,name if usable(name) else "主入口" if t.get("entrance")=="main" else ""))
                gates+=1
            if not usable(name):
                continue
            kind=feature_kind(t,name)
            if not kind:
                continue
            point=geo.Point(n.location.lon,n.location.lat)
            self.add("n"+str(n.id),area_tag(t),point,kind)
            done+=1
            if done%40000==0:
                self.db.commit()
                self.report("named nodes",done)
        self.report("nodes",done,"access nodes",gates)

    def named_ways(self):
        gate_ids={r[0] for r in self.db.execute("SELECT id FROM gates")}
        def stream():
            for w in self.rows(osm.osm.WAY,"name","name:zh"):
                t=w.tags
                name=label(t)
                if not usable(name):
                    continue
                kind=feature_kind(t,name)
                if not kind or not w.is_closed() and kind not in OPEN_LINES:
                    continue
                yield w.id,[n.ref for n in w.nodes],(area_tag(t),kind)
        count=0
        for ref,ids,(tags,kind),values in self.batches(stream()):
            coords=values/1e7
            try:
                if ids[0]==ids[-1]:
                    poly=geometry(coords)
                    if poly is None:
                        continue
                    point=poly.representative_point()
                    if kind in LANDMARK:
                        self.db.executemany("INSERT OR IGNORE INTO attached VALUES(?,?,?)",
                            ((node,ref,label(tags)) for node in gate_ids.intersection(ids)))
                else:
                    point=geo.LineString(coords).interpolate(0.5,normalized=True)
                self.add("w"+str(ref),tags,point,kind)
            except (ValueError,geo.errors.GEOSException):
                continue
            count+=1
            if count%40000==0:
                self.db.commit()
                self.report("named ways",count)
        self.report("ways",count)

    def entrances(self):
        # Require topological membership of a single named outline. Do not
        # attach the closest point or infer an entrance from a service road.
        sql="""SELECT g.id,g.x,g.y,g.kind,g.name,min(a.name),min(a.target)
            FROM attached a JOIN gates g ON a.id=g.id GROUP BY g.id HAVING count(DISTINCT a.name)=1"""
        count=0
        roles={"ticket":"售票处","visitor":"游客中心","exit":"出口","entrance":"入口"}
        for ref,x,y,kind,caption,parent,subject in self.db.execute(sql):
            if not usable(parent):
                continue
            if caption and parent in caption:
                continue
            if caption and not GATE_LABEL.fullmatch(caption):
                continue
            shown=caption or roles[kind]
            if shown==parent:
                continue
            data="\t".join((shown,f"{y:.6f}",f"{x:.6f}","n"+str(ref),kind,"","","","",parent,"w"+str(subject)))
            self.db.execute("INSERT OR REPLACE INTO sites(ref,x,y,data) VALUES(?,?,?,?)",
                            ("n"+str(ref),x,y,data))
            count+=1
        self.report("topologically linked gates",count)

    def save_admin(self,ref,shapes):
        if not shapes:
            return
        bounds=np.asarray([s.bounds for s in shapes if s.area>0])
        if not len(bounds):
            return
        left,bottom=np.min(bounds[:,:2],axis=0)
        right,top=np.max(bounds[:,2:],axis=0)
        point=shapes[0].representative_point()
        source="r"+str(ref)
        anchor=self.db.execute("SELECT node FROM anchor WHERE rel=?",(ref,)).fetchone()
        if anchor:
            i=int(np.searchsorted(self.points["id"],anchor[0]))
            if i<len(self.points) and self.points[i]["id"]==anchor[0]:
                row=self.points[i]
                x,y=row["lon"]/1e7,row["lat"]/1e7
                if any(geo.contains_xy(shape,x,y) for shape in shapes):
                    point=geo.Point(x,y)
                    source="n"+str(anchor[0])
        self.db.execute("INSERT OR REPLACE INTO admin VALUES(?,?,?,?,?,?,?,?)",
                        (ref,point.x,point.y,left,bottom,right,top,source))

    def hierarchy(self):
        # Some polygons end at the PBF clip. Never close the missing contour
        # ourselves. An explicit centre can still locate the map viewport.
        self.db.execute("CREATE TABLE IF NOT EXISTS iso(id INTEGER PRIMARY KEY, code TEXT)")
        for relation in self.rows(osm.osm.RELATION,"admin_level"):
            tags=relation.tags
            iso=tags.get("ISO3166-2","")
            if not iso.startswith("CN-") or tags.get("boundary")!="administrative":
                continue
            level=tags.get("admin_level")
            if level not in {"3","4"}:
                continue
            self.db.execute("INSERT OR REPLACE INTO iso VALUES(?,?)",(relation.id,iso))
            if level!="3":
                continue
            name=tags.get("name:zh-Hans") or tags.get("name:zh") or label(tags)
            if not usable(name):
                continue
            self.db.execute("INSERT OR REPLACE INTO rel VALUES(?,?,?,?,?,?)",
                            (relation.id,name,4,"","admin","{}"))
            for m in relation.members:
                if m.type=="r" and m.role=="subarea":
                    self.db.execute("INSERT OR IGNORE INTO parent VALUES (?,?)",(m.ref,relation.id))
                elif m.type=="n" and m.role in {"admin_centre","label"}:
                    command="REPLACE" if m.role=="admin_centre" else "IGNORE"
                    self.db.execute("INSERT OR "+command+" INTO anchor VALUES (?,?)",(relation.id,m.ref))
        # For a division with missing subarea links, a city may be inferred
        # only if the district's labelled features agree within its outline.
        self.db.execute("""INSERT OR IGNORE INTO parent SELECT district,min(city) FROM sites
                     WHERE district IS NOT NULL AND city IS NOT NULL GROUP BY district
                     HAVING count(*)>=3 AND count(DISTINCT city)=1""")
        self.db.execute("""UPDATE sites SET city=(SELECT p.ref FROM parent p JOIN rel r ON p.ref=r.id
                          WHERE p.child=sites.district AND r.level=5) WHERE city IS NULL AND district IS NOT NULL""")
        # Work from the nested children outward so a clipped city may still
        # show its known districts, with an explicit anchor as the centre.
        for level in (6,5,4):
            rows=self.db.execute("""SELECT r.id,n.node FROM rel r JOIN anchor n ON n.rel=r.id
                LEFT JOIN admin a ON a.rel=r.id WHERE r.level=? AND a.rel IS NULL""",(level,))
            for ref,node in list(rows):
                i=int(np.searchsorted(self.points["id"],node))
                if i>=len(self.points) or self.points[i]["id"]!=node:
                    continue
                item=self.points[i]
                x,y=item["lon"]/1e7,item["lat"]/1e7
                bounds=self.db.execute("""SELECT min(a.x0),min(a.y0),max(a.x1),max(a.y1)
                    FROM admin a JOIN parent p ON a.rel=p.child WHERE p.ref=?""",(ref,)).fetchone()
                if bounds[0] is None:
                    bounds=(x,y,x,y)
                extent=(min(x,bounds[0]),min(y,bounds[1]),max(x,bounds[2]),max(y,bounds[3]))
                self.db.execute("INSERT OR REPLACE INTO admin VALUES(?,?,?,?,?,?,?,?)",
                                (ref,x,y,*extent,"n"+str(node)))
        self.report("identified ISO province relations",self.db.execute("SELECT count(*) FROM iso").fetchone()[0])

    def special_regions(self):
        # A special region can have a second, non-ISO relation with the same
        # name and a complete outline. Require a unique outline that contains
        # the ISO relation's own admin centre before using it for grouping.
        sql="""SELECT r.id,a.x,a.y,alt.id,b.x0,b.y0,b.x1,b.y1 FROM iso i
                  JOIN rel r ON i.id=r.id JOIN admin a ON a.rel=r.id
                  JOIN rel alt ON alt.name=r.name AND alt.level=4 AND alt.id<>r.id
                  JOIN admin b ON b.rel=alt.id WHERE NOT EXISTS (SELECT 1 FROM iso WHERE id=alt.id)"""
        matching={}
        for row in self.db.execute(sql):
            matching.setdefault(row[0],[]).append(row)
        for ref,rows in matching.items():
            if len(rows)!=1:
                continue
            _,x,y,alt,x0,y0,x1,y1=rows[0]
            shapes=self.relation_geometry(alt)
            if not any(geo.contains_xy(shape,x,y) for shape in shapes):
                continue
            self.db.execute("UPDATE admin SET x0=?,y0=?,x1=?,y1=? WHERE rel=?",(x0,y0,x1,y1,ref))
            self.db.execute("DELETE FROM admin WHERE rel=?",(alt,))
            for shape in shapes:
                geo.prepare(shape)
                for child,cx,cy in self.db.execute("""SELECT a.rel,a.x,a.y FROM admin a JOIN rel r ON a.rel=r.id
                        WHERE r.level>4 AND a.x BETWEEN ? AND ? AND a.y BETWEEN ? AND ?""",(x0,x1,y0,y1)):
                    if geo.contains_xy(shape,cx,cy):
                        self.db.execute("INSERT OR IGNORE INTO parent VALUES(?,?)",(child,ref))
        self.db.execute("""UPDATE sites SET municipality=(SELECT p.ref FROM parent p JOIN iso i ON i.id=p.ref
                         WHERE p.child=coalesce(sites.city,sites.district) AND i.code IN ('CN-HK','CN-MO'))
                         WHERE municipality IS NULL AND (district IN (SELECT child FROM parent JOIN iso ON iso.id=parent.ref
                         WHERE iso.code IN ('CN-HK','CN-MO')) OR city IN (SELECT child FROM parent JOIN iso ON iso.id=parent.ref
                         WHERE iso.code IN ('CN-HK','CN-MO')))""")

    def administrative_rows(self):
        # Parenting follows subarea relations first. An unambiguous official
        # division code is useful when a relation does not list its children.
        # Omit uncertain parents rather than selecting a nearby city centre.
        areas={r[0]:r[1:] for r in self.db.execute("SELECT id,name,level,code FROM rel WHERE level>0")}
        parents=dict(self.db.execute("SELECT child,ref FROM parent"))
        provincial={r[0] for r in self.db.execute("SELECT id FROM iso")}
        region_names={areas[p][0] for p in provincial}
        special={areas[r[0]][0] for r in self.db.execute("SELECT id FROM iso WHERE code IN ('CN-HK','CN-MO')")}
        bycode={}
        for ident,(name,level,code) in areas.items():
            if (level==4 or level==5 and code.endswith("00") and code[2:4]!="90") and re.fullmatch("[0-9]{6}",code):
                bycode.setdefault(code[:2 if level==4 else 4],set()).add(ident)
        def lookup(ident):
            name,level,code=areas[ident]
            tree={level:name}
            parent=parents.get(ident)
            seen=set()
            while parent in areas and parent not in seen:
                seen.add(parent)
                title,tier,_=areas[parent]
                if tier<level:
                    tree[tier]=title
                parent=parents.get(parent)
            if re.fullmatch("[0-9]{6}",code):
                for tier,key in ((4,code[:2]),(5,code[:4])):
                    options=bycode.get(key,set())
                    if tier<level and len(options)==1:
                        tree.setdefault(tier,areas[next(iter(options))][0])
            province=tree.get(4,"")
            municipality=province.endswith(("市","特别行政区","特別行政區")) or province in special
            city=province if municipality else tree.get(5,"")
            if not city and level==6 and province:
                city=name
            return name,str(level),city,province
        query="SELECT rel,x,y,x0,y0,x1,y1,reference FROM admin ORDER BY rel"
        rows=[]
        for ref,x,y,x0,y0,x1,y1,source in self.db.execute(query):
            name,level,city,province=lookup(ref)
            if not province or province not in region_names or level=="4" and ref not in provincial:
                continue
            row=("r"+str(ref),level,name,city,province,*(f"{v:.6f}" for v in (y,x,y0,x0,y1,x1)),source)
            rows.append("\t".join(row))
        return rows

    def write_admin(self,out):
        rows=self.administrative_rows()
        (out/"areas61.gz").write_bytes(gzip.compress(("\n".join(rows)+"\n").encode(),mtime=0))
        self.report("administrative centres",len(rows))

    def assign(self):
        self.db.executescript("""
            CREATE VIRTUAL TABLE IF NOT EXISTS coords USING rtree(id,x0,x1,y0,y1);
            INSERT OR REPLACE INTO coords SELECT id,x,x,y,y FROM sites;
        """)
        count=0
        for ref,title,level in self.db.execute("SELECT id,name,level FROM rel WHERE level>0 ORDER BY level,id"):
            field={4:"municipality",5:"city",6:"district"}[level]
            try:
                polygons=self.relation_geometry(ref)
            except (ValueError,geo.errors.GEOSException):
                continue
            self.save_admin(ref,polygons)
            if level==4 and not title.endswith(("市","特别行政区","特別行政區")):
                continue
            for shape in polygons:
                left,bottom,right,top=shape.bounds
                sql="""SELECT s.id,s.x,s.y FROM coords c JOIN sites s ON s.id=c.id
                      WHERE c.x1>=? AND c.x0<=? AND c.y1>=? AND c.y0<=?"""
                geo.prepare(shape)
                cursor=self.db.execute(sql,(left,right,bottom,top))
                while batch:=cursor.fetchmany(4096):
                    ids,x,y=zip(*batch)
                    inside=geo.contains_xy(shape,x,y)
                    self.db.executemany("UPDATE sites SET "+field+"=? WHERE id=?",
                                        ((ref,i) for i,ok in zip(ids,inside) if ok))
            count+=1
            if count%300==0:
                self.db.commit()
                self.report("administrative units",count)
        # A clipped outer ring may still have an explicit parent relation.
        self.db.execute("""UPDATE sites SET city=(SELECT p.ref FROM parent p JOIN rel r ON p.ref=r.id
                        WHERE p.child=sites.district AND r.level=5) WHERE city IS NULL AND district IS NOT NULL""")
        self.report("assigned",self.db.execute("SELECT count(*) FROM sites WHERE coalesce(district,city,municipality) IS NOT NULL").fetchone()[0])

    def clean(self,data):
        # Apply to cached rows as well as newly decoded PBF data. A hidden
        # character can separate two parts of a contact string, so sanitize
        # first and check again before writing any public labels.
        f=data.split("\t")
        if f[3] in self.deny or f[4] in PRIVATE_KINDS:
            return None
        # A former railway station may now be a museum or an attraction.
        # Preserve that new role without advertising it as passenger service.
        if f[3] in self.withheld and f[4] not in {"museum","attraction","ruins"}:
            return None
        f[0]=public_map_label(f[0])
        if not f[0]:
            return None
        if len(f)>9:
            if f[3] not in self.bound_access:
                return None
            f[9]=public_map_label(f[9])
            if not f[9] or f[10] in self.deny or f[10] in self.withheld:
                return None
        if f[6] and public_map_label(f[6])!=f[6]:
            f[6]=""
        if f[7]:
            labels={public_map_label(v) for v in f[7].split("|")}
            f[7]="|".join(sorted(v for v in labels if v and v!=f[0]))
        return "\t".join(f)

    def encode(self,out):
        indices=[]
        self.bound_access={row[0] for row in self.db.execute("SELECT ref FROM access_final")}
        # Legacy city packs contain former stations too. Publish only the
        # public OSM object IDs needed to withhold unavailable railway sites.
        withheld={row[0] for row in self.db.execute("SELECT ref FROM rail_restriction")} - self.deny
        self.withheld=withheld
        out.mkdir(parents=True,exist_ok=True)
        (out/"rail61.tsv").write_text("".join(v+"\n" for v in sorted(withheld)),encoding="utf8",newline="\n")
        query="""WITH selected AS (
            SELECT s.ref,s.x,s.y,s.data,coalesce(s.district,c.district) AS district,coalesce(s.city,c.city) AS city,
                   coalesce(s.municipality,c.municipality) AS municipality
            FROM sites s LEFT JOIN locality_claim c ON s.ref=c.ref WHERE s.ref NOT IN (SELECT ref FROM access_final)
            UNION ALL SELECT ref,x,y,data,district,city,municipality FROM access_final)
            SELECT coalesce(d.name,c.name,m.name) district,coalesce(m.name,c.name,d.name) city,s.data,s.x,s.y
                FROM selected s LEFT JOIN rel d ON s.district=d.id LEFT JOIN rel c ON s.city=c.id
                LEFT JOIN rel m ON s.municipality=m.id WHERE coalesce(s.district,s.city,s.municipality) IS NOT NULL
                ORDER BY coalesce(d.name,c.name,m.name),coalesce(m.name,c.name,d.name),s.data"""
        from itertools import groupby
        self.write_admin(out)
        with (out/"poi61.bin").open("wb") as binary, (out/"poi61.tsv").open("w",encoding="utf8",newline="\n") as table:
            for (name,parent),rows in groupby(self.db.execute(query),lambda r:r[:2]):
                records=[(r[0],r[1],clean,r[3],r[4]) for r in rows if (clean:=self.clean(r[2]))]
                if not records:
                    continue
                bounds=(min(v[4] for v in records),min(v[3] for v in records),
                        max(v[4] for v in records),max(v[3] for v in records))
                extent="\t".join(f"{v:.6f}" for v in bounds)
                values=[v[2] for v in records]
                chunk=gzip.compress(("\n".join(values)+"\n").encode(),mtime=0)
                table.write(f"{name}\t{parent}\t{binary.tell()}\t{len(chunk)}\t{len(values)}\t{extent}\n")
                binary.write(chunk)
                indices.append(len(values))
            self.report("blocks",len(indices),"rows",sum(indices),"bytes",binary.tell())
        from poi_ranges import write_ranges, write_county_ranges
        proofs, size = write_ranges(self.db, out)
        self.report("interior grids", proofs, "bytes", size)
        districts, size = write_county_ranges(self.db, out)
        self.report("district grids", districts, "bytes", size)


def main():
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument("pbf",type=Path)
    parser.add_argument("nodes",type=Path)
    parser.add_argument("--scratch",required=True,type=Path)
    parser.add_argument("--refs",required=True,type=Path,help="Exclusion list from city_privacy.py scan")
    parser.add_argument("--sha256",required=True)
    parser.add_argument("--out",type=Path,default=ASSETS)
    args=parser.parse_args()
    if not re.fullmatch("[a-fA-F0-9]{64}",args.sha256):
        raise ValueError("Expected a source SHA-256")
    with args.pbf.open("rb") as stream:
        if hashlib.file_digest(stream,"sha256").hexdigest()!=args.sha256.lower():
            raise ValueError("PBF source checksum mismatch")
    args.scratch.mkdir(parents=True,exist_ok=True)
    with sqlite3.connect(args.scratch/(args.sha256[:16]+".sqlite")) as conn:
        builder=Build(args.pbf,args.nodes,conn,restricted(args.refs,args.sha256))
        for stage in ("relations","boundaries","named_relations","named_nodes","named_ways","entrances","assign","hierarchy","special_regions",
                      "public_gate_nodes","public_gate_relations","public_gate_outlines","public_gate_paths","public_gate_bindings",
                      "public_rail_services","public_locality_claims"):
            builder.run(stage)
        builder.encode(args.out)


if __name__=="__main__":
    main()
