"""Generalized coast, rivers and road/rail network for regional views. See cities/*.json for ODbL and source snapshots."""
import osmium,struct,sys,math
from pathlib import Path
p=Path(sys.argv[1])
file=Path('app/src/main/assets',p.stem+'.bin')
def xy(a,b):return ((b+180)/360,(1-math.asinh(math.tan(math.radians(a)))/math.pi)/2)
with file.open("wb") as out:
 for w in osmium.FileProcessor(str(p),osmium.osm.NODE|osmium.osm.WAY).with_locations().with_filter(osmium.filter.EntityFilter(osmium.osm.WAY)).with_filter(osmium.filter.KeyFilter("natural","highway","waterway","railway")):
    t=w.tags
    if t.get('natural')=='coastline' or t.get('waterway')=='river':k=0
    elif t.get('railway')=='rail' and not t.get('service'):k=1
    elif t.get('highway') in ('motorway','trunk','primary'):k=2
    else:continue
    points=[xy(n.lat,n.lon) for n in w.nodes if n.location.valid()]
    if len(points)<2:continue
    keep=[points[0]]
    for pos in points[1:-1]:
        if math.dist(pos,keep[-1])>0.000004:keep.append(pos)
    keep.append(points[-1])
    out.write(struct.pack('>Bi',k,len(keep)))
    out.write(b''.join(struct.pack('>ff',*pt) for pt in keep))
print(file,file.stat().st_size)
