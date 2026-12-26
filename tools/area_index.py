"""OSM named multipolygon areas, matched by the existing city windows. No online calls."""
from pathlib import Path
import osmium,sys,gzip,hashlib,json
out=Path('app/src/main/assets/cities')
loc={r.split('\t')[0]:tuple(map(float,r.split('\t')[1:])) for r in (out/'index.tsv').read_text('utf8').splitlines()}
for f in sys.argv[1:]:
 p=Path(f)
 source=out/(p.stem+'.json')
 ledger=json.loads(source.read_text('utf8'))
 assert ledger['sha256']==hashlib.sha256(p.read_bytes()).hexdigest()
 additions={n:set() for n in loc if n+'.tsv.pack' in ledger['files']}
 proc=osmium.FileProcessor(str(p)).with_areas().with_filter(osmium.filter.EntityFilter(osmium.osm.AREA)).with_filter(osmium.filter.KeyFilter('name','name:zh'))
 for area in proc:
    if area.from_way():continue
    t=area.tags
    kind=t.get('tourism') or t.get('amenity') or t.get('historic') or t.get('leisure') or t.get('railway') or t.get('natural') or t.get('place')
    if not kind or kind in ('city','county','district','region','suburb','province','town','village','hamlet','state','neighbourhood'):continue
    name=t.get('name:zh') or t.get('name','')
    if not (2<=len(name)<=40) or any(ch in name for ch in '\n\r\t;'):continue
    pts=[(n.lat,n.lon) for ring in area.outer_rings() for n in ring if n.location.valid()]
    if not pts or len(pts)>30000:continue
    lat,lon=[sum(v)/len(v) for v in zip(*pts)]
    city=min(additions,key=lambda c:(loc[c][0]-lat)**2+(loc[c][1]-lon)**2)
    a,b=loc[city]
    if abs(a-lat)>.32 or abs(b-lon)>.34:continue
    additions[city].add(f'{name}\t{lat:.6f}\t{lon:.6f}\tr{area.orig_id()}\t1\t{kind}')
 for n,add in additions.items():
    target=out/(n+'.tsv.pack')
    rows=set(gzip.open(target,'rt',encoding='utf8').read().splitlines())
    rows.update(add)
    with gzip.open(target,'wt',encoding='utf8') as stream:stream.write('\n'.join(sorted(rows)))
    ledger['files'][target.name]=hashlib.sha256(target.read_bytes()).hexdigest()
    print(n,len(add),flush=True)
 source.write_text(json.dumps(ledger,ensure_ascii=False),'utf8')
