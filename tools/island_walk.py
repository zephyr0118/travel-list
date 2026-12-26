"""Extract directed pedestrian paths from Geofabrik's Fujian PBF. ODbL 1.0."""
from pathlib import Path
import osmium, gzip, json, hashlib, sys, math, heapq
from collections import defaultdict

src=Path(sys.argv[1])
assets=Path('app/src/main/assets/cities')
meta=json.loads((assets/'fujian.json').read_text(encoding='utf8'))
assert hashlib.sha256(src.read_bytes()).hexdigest()==meta['sha256']
points={}
graph=defaultdict(list)
def dist(a,b):
    return math.hypot(111200*(a[0]-b[0]),101200*(a[1]-b[1]))
blocked=set()
for obj in osmium.FileProcessor(str(src),osmium.osm.NODE|osmium.osm.WAY).with_locations().with_filter(osmium.filter.KeyFilter('highway','barrier','access','foot')):
    t=obj.tags
    denied=t.get('access') in ('no','private','customers','permit') or t.get('foot') in ('no','private')
    if obj.is_node():
        if denied or t.get('barrier') in ('wall','fence','block'):blocked.add(obj.id)
        continue
    if denied or t.get('highway') not in ('path','pedestrian','footway','steps','residential','living_street','unclassified','secondary','tertiary','service') or t.get('area')=='yes':continue
    nodes=list(obj.nodes)
    for a,b in zip(nodes,nodes[1:]):
        if a.ref in blocked or b.ref in blocked or not a.location.valid() or not b.location.valid():continue
        if not(24.436<a.lat<24.456 and 118.05<a.lon<118.075):continue
        points[a.ref]=(a.lat,a.lon)
        points[b.ref]=(b.lat,b.lon)
        meters=dist(points[a.ref],points[b.ref])
        if t.get('oneway:foot')!='-1':graph[a.ref].append((meters,b.ref,obj.id))
        if t.get('oneway:foot') not in ('yes','1','true'):graph[b.ref].append((meters,a.ref,obj.id))

def route(a,b):
    queue=[(0,a)]
    best={a:0}
    prev={}
    while queue:
        m,u=heapq.heappop(queue)
        if u==b:break
        if m!=best[u]:continue
        for length,v,way in graph[u]:
            if best.get(v,math.inf)>m+length:
                prev[v]=(u,way)
                best[v]=m+length
                heapq.heappush(queue,(m+length,v))
    assert b in best
    nodes=[b]; ways=[]
    while nodes[-1]!=a:
        u,w=prev[nodes[-1]]
        nodes.append(u)
        if not ways or ways[-1]!=w:ways.append(w)
    return dict(meters=round(best[b]),ways=ways[::-1],points=[points[i] for i in nodes[::-1]])

targets=['三丘田码头','协和礼拜堂','海天堂构','毓园','菽庄花园北门','港仔后沙滩','三丘田码头']
sites={}
for row in gzip.open(assets/'厦门.tsv.pack','rt',encoding='utf8'):
    name,lat,lon,ref,*rest=row.split('\t')
    if name in targets:
        p=float(lat),float(lon)
        nearest=min(graph,key=lambda i:dist(points[i],p))
        sites[name]=(nearest,ref,round(dist(points[nearest],p)))
print(sites,flush=True)
walks=[]
for count in (3,5,6):
    sequence=targets[:count]+targets[-1:]
    legs=[]
    for a,b in zip(sequence,sequence[1:]):
        leg=route(sites[a][0],sites[b][0])
        leg.update(start=a,end=b,ref=sites[b][1],offset=sites[b][2])
        legs.append(leg)
    print(count,sum(l['meters'] for l in legs))
    walks.append(legs)
(assets/'island-walk.json').write_text(json.dumps(walks,ensure_ascii=False,separators=(',',':')),encoding='utf8')
