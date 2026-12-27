"""Build evidence for public access points from the same nationwide PBF.

Only an actual entrance tag, a public gate on a pedestrian path, or a
station's explicit entrance in its stop_area qualifies. Mere proximity and
the presence of a road never establish that a gate belongs to a venue.
"""
import re
from collections import defaultdict

import osmium as osm

from city_privacy import excluded
from map_labels import public_map_label
from poi_index import label

ALLOWED = {None, "yes", "public", "designated", "permissive", "official"}
WALK = {"footway", "path", "pedestrian", "steps", "living_street"}
STATIONS = {"station", "metro", "train_station", "halt", "terminal", "ferry_terminal"}
EXCLUDE_CAPTION = re.compile(
    r"应急|消防|专用|私人|员工|内部|后勤|办公|住宅|子弟|宿舍|公寓|小区|教职工|工作通道|机动车|车库|停车|"
    r"禁止|关闭|封闭|检修|施工|紧急|维修|停车场|货运|卸货|服务通道|"
    r"\b(staff|emergency|employee|private|resident|service|parking|goods|military|closed)\b",re.I)
IDENT = re.compile(r"[A-Za-z0-9]{1,5}(?:[.-][A-Za-z0-9]{1,3})?")
GATE = re.compile(
    r"^(?:(?:地铁站|车站|站)?(?:[东南西北东北正侧前后主一二三四五六七八九十左右上下第小大0-9ABCD]{0,6})号?"
    r"(?:大门|门|入口|出口|出入口|进站口|出站口|口|检票口|售票处|游客中心|检票处|游客服务中心|售票站)|"
    r"(?:north|south|east|west|main|side|front|back|upper|lower)?\s*(?:gate|entrance|exit) ?[0-9a-z]{0,4})$",re.I)


def public_access(tags):
    return (tags.get("foot") in ALLOWED and tags.get("access") in ALLOWED and
            tags.get("locked") in {None, "no"} and not excluded(tags) and
            tags.get("disused")!="yes" and tags.get("construction") is None and
            tags.get("emergency") not in {"yes", "exit", "designated"} and
            tags.get("access:conditional") is None and tags.get("foot:conditional") is None)


def access_role(tags):
    if not public_access(tags):
        return ""
    gate=tags.get("entrance")
    if gate not in {None, "yes", "main", "entrance", "exit", "secondary"}:
        return ""
    if tags.get("railway") in {"subway_entrance","train_station_entrance"}:
        return "subway_exit" if gate=="exit" else "subway_entrance"
    if tags.get("shop")=="ticket" or tags.get("information")=="ticket_office":
        return "ticket"
    if tags.get("information") in {"visitor_centre","visitor_center"}:
        return "visitor"
    if gate=="exit":
        return "exit"
    if gate=="main":
        return "main"
    if gate in {"yes","entrance"}:
        return "entrance"
    if tags.get("barrier") in {"gate","entrance","wicket_gate","swing_gate","turnstile","kissing_gate"}:
        return "barrier"
    return ""


def public_gate_nodes(builder):
    db=builder.db
    db.execute("""CREATE TABLE IF NOT EXISTS access_point(
        id INTEGER PRIMARY KEY, x REAL, y REAL, role TEXT, name TEXT, code TEXT, foot INTEGER)""")
    count=0
    for node in builder.rows(osm.osm.NODE,"barrier","entrance","railway","shop","information"):
        tags=node.tags
        role=access_role(tags)
        if not role or "n"+str(node.id) in builder.deny:
            continue
        name=label(tags)
        if name:
            name=public_map_label(name)
            if not name or EXCLUDE_CAPTION.search(name) or len(name)>70 or "\t" in name or "|" in name:
                continue
        ref=tags.get("ref","").strip()
        code=ref.upper() if IDENT.fullmatch(ref) else ""
        db.execute("INSERT OR REPLACE INTO access_point VALUES(?,?,?,?,?,?,?)",
            (node.id,node.location.lon,node.location.lat,role,name,code,int(tags.get("foot") is not None)))
        count+=1
    builder.report("access candidates",count)



def public_gate_relations(builder):
    """Attach only outer rings and actual station identity, never a platform."""
    db=builder.db
    db.execute("""CREATE TABLE IF NOT EXISTS access_link(
        gate INTEGER, parent TEXT, basis TEXT, PRIMARY KEY(gate,parent,basis)) WITHOUT ROWID""")
    db.execute("""CREATE TABLE IF NOT EXISTS access_ring(
        way INTEGER, parent TEXT, PRIMARY KEY(way,parent)) WITHOUT ROWID""")
    db.execute("""CREATE TABLE IF NOT EXISTS access_subject(
        ref TEXT PRIMARY KEY, kind TEXT, name TEXT) WITHOUT ROWID""")
    from poi_national import LANDMARK
    permitted=LANDMARK|STATIONS|{"cathedral","mosque","theatre","fort","beach_resort"}
    stations={}
    outlines=set()
    sql="SELECT ref,data FROM sites WHERE coalesce(district,city,municipality) IS NOT NULL"
    for ref,data in db.execute(sql):
        if ref in builder.deny:
            continue
        cols=data.split("\t")
        if cols[4] not in permitted:
            continue
        name=public_map_label(cols[0])
        if not name or EXCLUDE_CAPTION.search(name):
            continue
        db.execute("INSERT OR REPLACE INTO access_subject VALUES(?,?,?)",(ref,cols[4],name))
        if cols[4] in STATIONS:
            stations[ref]=(cols[4],name)
        if ref.startswith("r"):
            outlines.add(int(ref[1:]))
    gates=dict(db.execute("SELECT id,role FROM access_point"))
    total=0
    for rel in builder.rows(osm.osm.RELATION,"type","public_transport"):
        if rel.id in outlines and rel.tags.get("type") in {"multipolygon","boundary"} and public_access(rel.tags):
            db.executemany("INSERT OR IGNORE INTO access_ring VALUES(?,?)",
                ((part.ref,"r"+str(rel.id)) for part in rel.members if part.type=="w" and part.role in {"outer","perimeter"}))
        if rel.tags.get("public_transport")!="stop_area" or not public_access(rel.tags):
            continue
        members={(m.type+str(m.ref),m.role) for m in rel.members}
        subjects={ref for ref,role in members if ref in stations and role not in {"platform","stop","entrance","exit"}}
        if len(subjects)!=1:
            continue
        parent=subjects.pop()
        for ref,member_role in members:
            if not ref.startswith("n") or member_role in {"platform","stop","station","label"}:
                continue
            gate=int(ref[1:])
            kind=gates.get(gate,"")
            if kind.startswith("subway_") and stations[parent][0]!="metro":
                continue
            if not kind.startswith("subway_") and not (
                    kind in {"main","entrance","exit"} and member_role in {"entrance","exit","entry_only","exit_only"}):
                continue
            db.execute("INSERT OR IGNORE INTO access_link VALUES(?,?,?)",(gate,parent,"stop_area"))
            total+=1
    builder.report("access stop_area",total,"public transit subjects",len(stations),"multipolygons",len(outlines))


def public_gate_outlines(builder):
    """Use OSM member IDs, not point-in-buffer approximations."""
    db=builder.db
    db.execute("""CREATE TABLE IF NOT EXISTS access_polygon(
        parent TEXT PRIMARY KEY, nodes BLOB) WITHOUT ROWID""")
    gates=dict(db.execute("SELECT id,role FROM access_point"))
    ways={int(ref[1:]) for (ref,) in db.execute("SELECT ref FROM access_subject WHERE ref LIKE 'w%'")}
    outers=defaultdict(set)
    for way,parent in db.execute("SELECT way,parent FROM access_ring"):
        outers[way].add(parent)
    import numpy as np
    import zlib
    total=0
    for way in builder.rows(osm.osm.WAY).with_filter(osm.filter.IdFilter(ways|outers.keys())):
        if not public_access(way.tags):
            continue
        parents=set(outers.get(way.id,()))
        own="w"+str(way.id)
        if way.id in ways and way.is_closed():
            parents.add(own)
        if not parents:
            continue
        ids=[node.ref for node in way.nodes]
        eligible=gates.keys() & ids
        if not eligible:
            continue
        if own in parents and any(gates[n]=="barrier" for n in eligible):
            data=zlib.compress(np.asarray(ids,dtype="<i8").tobytes(),1)
            db.execute("INSERT OR REPLACE INTO access_polygon VALUES(?,?)",(own,data))
        for gate in eligible:
            for ref in parents:
                db.execute("INSERT OR IGNORE INTO access_link VALUES(?,?,?)",(gate,ref,"outer"))
                total+=1
    builder.report("nodes on outer rings",total)


def public_gate_paths(builder):
    """For a barrier without an entrance tag require a pedestrian way that
    actually crosses the named boundary via the same node. A path alongside a
    fence, a service road or a barrier at the end of a road does not qualify."""
    db=builder.db
    db.execute("""CREATE TABLE IF NOT EXISTS access_crossing(
        gate INTEGER, parent TEXT, PRIMARY KEY(gate,parent)) WITHOUT ROWID""")
    parents=defaultdict(set)
    barriers=defaultdict(set)
    for gate,ref in db.execute("""SELECT l.gate,l.parent FROM access_link l JOIN access_point p ON p.id=l.gate
            WHERE l.basis='outer' AND p.role='barrier'"""):
        parents[gate].add(ref)
        barriers[ref].add(gate)
    touches=defaultdict(set)
    walk=osm.filter.TagFilter(*( ("highway",value) for value in sorted(WALK) ))
    for way in builder.rows(osm.osm.WAY).with_filter(walk):
        if way.is_closed() or not public_access(way.tags) or way.tags.get("area")=="yes":
            continue
        nodes=[n.ref for n in way.nodes]
        for i,n in enumerate(nodes):
            if n in parents:
                if i>0:
                    touches[n].add(nodes[i-1])
                if i+1<len(nodes):
                    touches[n].add(nodes[i+1])
    builder.report("barriers on walkable paths",len(touches))
    import shapely as geo
    import numpy as np
    import zlib

    def stream():
        for ref,points in barriers.items():
            linked=[(gate,sorted(touches[gate])) for gate in points if len(touches[gate])>=2]
            if not linked:
                continue
            ids=[]
            if ref.startswith("w"):
                row=db.execute("SELECT nodes FROM access_polygon WHERE parent=?",(ref,)).fetchone()
                if not row:
                    continue
                ids=np.frombuffer(zlib.decompress(row[0]),dtype="<i8").tolist()
            yield ref,ids+[n for _,nodes in linked for n in nodes],(len(ids),linked)

    accepted=0
    for ref,_,(offset,linked),coords in builder.batches(stream()):
        try:
            xy=coords/1e7
            if offset>0:
                boundary=geo.Polygon(xy[:offset])
            else:
                parts=builder.relation_geometry(int(ref[1:]))
                if not parts:
                    continue
                boundary=geo.union_all(parts)
            if boundary.is_empty or not boundary.is_valid:
                continue
            geo.prepare(boundary)
            for gate,near in linked:
                points=geo.points(xy[offset:offset+len(near)])
                offset+=len(near)
                if geo.contains(boundary,points).any() and geo.disjoint(boundary,points).any():
                    db.execute("INSERT OR IGNORE INTO access_crossing VALUES(?,?)",(gate,ref))
                    accepted+=1
        except (ValueError,geo.errors.GEOSException):
            continue
    builder.report("verified foot crossings",accepted)



def gate_caption(role,name,code,parent,station):
    """Retain a published name or reference only when it denotes this gate."""
    if name and (EXCLUDE_CAPTION.search(name) or re.search("团队|团体|特权|贵宾|专属|禁止|出口专用|无效|仅供|非开放|VIP",name,re.I)):
        return None
    short=name.removeprefix(parent).strip(" ·-－()（）")
    if station and short.startswith("站"):
        short=short[1:]
    if short in {"检票口","验票口","售票处"} or re.search("检票口|售票|验票",short):
        role="ticket"
    elif short.endswith(("出站口","出口")) and not short.endswith("出入口"):
        role="exit"
    if short and not GATE.fullmatch(short):
        if IDENT.fullmatch(short) and station:
            code=short.upper()
            short=""
        elif re.fullmatch(r"散客入口|普通入口|[一-龥]{1,4}(?:大门|正门|入口|出口)",short) and not station:
            pass
        elif not (station and code and any(tt in name for tt in (parent,code))):
            return None
        else:
            short=""
    if role=="subway_exit":
        role="exit"
    labels={"entrance":"入口","main":"主入口","exit":"出口","barrier":"步行门点",
            "subway_entrance":"出入口","ticket":"售票或检票处","visitor":"游客中心"}
    caption=short or ((code+" · ") if code else "")+labels[role]
    if role in {"barrier","main"}:
        role="entrance"
    return caption,role


def public_gate_bindings(builder):
    """Drop conflicting memberships. Use the exact parent's administrative block
    so that a point on a boundary is reachable by the same city key."""
    from itertools import groupby
    db=builder.db
    db.execute("""CREATE TABLE IF NOT EXISTS access_final(
        ref TEXT PRIMARY KEY, x REAL, y REAL, data TEXT, district INTEGER, city INTEGER, municipality INTEGER,
        basis TEXT) WITHOUT ROWID""")
    sql="""SELECT l.gate,l.parent,l.basis,p.x,p.y,p.name,p.code,p.role,
        a.kind,a.name,s.district,s.city,s.municipality,c.gate,old.data
        FROM access_link l JOIN access_subject a ON a.ref=l.parent
        JOIN access_point p ON p.id=l.gate JOIN sites s ON s.ref=l.parent
        LEFT JOIN access_crossing c ON c.gate=l.gate AND c.parent=l.parent
        LEFT JOIN sites old ON old.ref=('n'||l.gate) ORDER BY l.gate,l.parent,l.basis"""
    for ident,records in groupby(db.execute(sql),lambda row:row[0]):
        choices={}
        for row in records:
            _,parent,basis,x,y,name,code,role,kind,title,district,city,municipality,crossed,old=row
            if role=="barrier" and crossed is None:
                continue
            if role.startswith("subway_") and kind!="metro":
                continue
            if old and old.split("\t")[4] not in {"gate","entrance","exit","ticket","visitor","subway_entrance","site"}:
                continue
            if not gate_caption(role,name,code,title,kind in STATIONS):
                continue
            choices[parent]=row
        if len(choices)>1:
            stop=[row for row in choices.values() if row[2]=="stop_area"]
            ways=[row for row in choices.values() if row[1].startswith("w")]
            # A named place and its enclosing scenic-area relation may share
            # the very same gate node. Keep only an unambiguous physical way.
            if len(stop)==1:
                choices={stop[0][1]:stop[0]}
            elif len(ways)==1 and all(row[9].removesuffix("景区")==ways[0][9].removesuffix("景区")
                                      for row in choices.values()):
                choices={ways[0][1]:ways[0]}
        if len(choices)!=1:
            continue
        _,parent,basis,x,y,name,code,role,kind,title,district,city,municipality,crossed,_=next(iter(choices.values()))
        text,shown=gate_caption(role,name,code,title,kind in STATIONS)
        ref="n"+str(ident)
        data="\t".join((text,f"{y:.6f}",f"{x:.6f}",ref,shown,"","","","",title,parent))
        db.execute("INSERT OR REPLACE INTO access_final VALUES(?,?,?,?,?,?,?,?)",
                   (ref,x,y,data,district,city,municipality,"foot_crossing" if crossed else basis))
    builder.report("bound public gates",list(db.execute("SELECT basis,count(*) FROM access_final GROUP BY basis")))
