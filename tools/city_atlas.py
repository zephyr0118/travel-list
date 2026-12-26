"""Build ODbL city extracts from Geofabrik provincial PBFs. pip install osmium."""
from pathlib import Path
import subprocess
import sys, math, struct, gzip, hashlib, re, json
import osmium as osm

# Search windows, never used for POI coordinates.
regions = {
 'henan':{'洛阳':(34.67345, 112.43684),'开封':(34.7986, 114.30742),'郑州':(34.75778, 113.64861),'安阳':(36.096, 114.38278),'新乡':(35.19033, 113.80151)},
 'jiangxi':{'景德镇':(29.2947, 117.20789),'上饶':(28.45179, 117.94287),'南昌':(28.68396, 115.85306),'九江':(29.70475, 116.00206),'赣州':(25.84664, 114.9326)},
 'shanxi':{'长治':(36.18389, 113.10528),'忻州':(38.40917, 112.73333),'大同':(40.09361, 113.29139),'太原':(37.795,112.505)},
 'jiangsu':{'扬州':(32.395,119.43),'苏州':(31.311,120.615),'南京':(32.05,118.79),'无锡':(31.575,120.3),'常州':(31.78,119.97),'镇江':(32.19,119.44)},
 'zhejiang':{'杭州':(30.25,120.16),'绍兴':(30.0,120.58),'宁波':(29.87,121.55),'嘉兴':(30.75,120.75),'温州':(28.01,120.66)},
 'fujian':{'莆田':(25.43944, 119.01028),'宁德':(26.66167, 119.52278),'福州':(26.08,119.3),'泉州':(24.91,118.59),'厦门':(24.48,118.10),'平潭':(25.5,119.79),'漳州':(24.51,117.65)},
 'guangdong':{'潮州':(23.67,116.635),'广州':(23.13,113.27),'深圳':(22.55,114.06),'佛山':(23.03,113.12),'汕头':(23.36,116.69)},
 'shanghai':{'上海':(31.23,121.47)},
 'hainan':{'海口':(20.03,110.33),'万宁':(18.71,110.32),'琼海':(19.20,110.52),'文昌':(19.61,110.82),'三亚':(18.25,109.5)}
}
out=Path('app/src/main/assets/cities')
out.mkdir(parents=True,exist_ok=True)
def build(p):
 cities=regions[p.stem]
 files={k:gzip.open(out/(k+'.pack'),'wb',compresslevel=6) for k in cities}
 names={k:set() for k in cities}
 proc=osm.FileProcessor(str(p),osm.osm.NODE|osm.osm.WAY).with_locations().with_filter(osm.filter.KeyFilter('name','name:zh','natural','highway','waterway','leisure','railway','landuse'))
 for obj in proc:
    way=obj.is_way()
    if way:
        if len(obj.nodes)<2 or not obj.nodes[0].location.valid():continue
        lat,lon=obj.nodes[0].lat,obj.nodes[0].lon
    else:lat,lon=obj.location.lat,obj.location.lon
    city=next((k for k,(a,b) in cities.items() if abs(a-lat)<.175 and abs(b-lon)<.21),None)
    if city is None and p.stem=='hainan':
        # East-coast shore excursions near Longlou, Boao and Xinglong
        city=min((k for k,(a,b) in cities.items() if abs(a-lat)<.34 and abs(b-lon)<.35),key=lambda k: math.dist(cities[k],(lat,lon)),default=None)
    if not city:continue
    a,b=cities[city]
    dist=max(abs(a-lat),abs(b-lon)*.85)
    t=obj.tags
    name=t.get('name:zh') or t.get('name','')
    hw=t.get('highway','')
    rail=t.get('railway','')
    typ=t.get('tourism') or t.get('amenity') or t.get('historic') or t.get('leisure') or t.get('shop') or t.get('place') or rail or hw or t.get('natural') or t.get('building','')
    kind=0
    if way:
        if t.get('natural')=='water' or t.get('waterway')=='riverbank':kind=1
        elif t.get('leisure') in ('park','garden','nature_reserve') or t.get('landuse')=='forest':kind=2
        elif t.get('waterway') in ('river','canal','stream') or t.get('natural')=='coastline':kind=3
        elif hw in ('motorway','trunk','primary','secondary'):kind=6
        elif hw in ('tertiary','unclassified'):kind=5
        elif dist<.085 and hw in ('residential','living_street','pedestrian','footway','path','service'):kind=4
        elif rail=='rail':kind=7
    if not name and not kind:continue
    if way:
        pts=[(n.lat,n.lon) for n in obj.nodes if n.location.valid()]
        if len(pts)<2:continue
        if kind and len(pts)<65536:
            f=files[city]
            f.write(struct.pack('>BH',kind,len(pts)))
            f.write(b''.join(struct.pack('>ii',round(x*1e5),round(y*1e5)) for x,y in pts))
        lat,lon=[sum(v)/len(v) for v in zip(*pts)]
    if name and len(name)<55 and (not hw or typ in ('attraction','monument','museum','historic') or hw in ('pedestrian','primary','secondary','tertiary','bus_stop')) and typ not in ('parking','toilets','bus_stop','platform','subway_entrance','traffic_signals','yes','apartments','residential'):
        label=1 if typ in ('station','attraction','museum','park','garden','town','city','university','island') else 2 if hw else 0
        for alias in set([name,t.get('short_name',''),t.get('alt_name',''),t.get('alt_name:zh',''),t.get('name:zh-Hans',''),t.get('official_name:zh','')]):
            if alias and not re.search('[;\r\t\n]',alias):
                names[city].add(f'{alias}\t{lat:.6f}\t{lon:.6f}\t{obj.type_str()}{obj.id}\t{label}\t{typ}')
 for k,f in files.items():
    f.close()
    with gzip.open(out/(k+'.tsv.pack'),'wt',encoding='utf8') as gz:gz.write('\n'.join(sorted(names[k])))
 version=proc.header.get('osmosis_replication_timestamp')
 (out/(p.stem+'.json')).write_text(json.dumps(dict(source='https://download.geofabrik.de/asia/china/'+p.stem+'.html',license='© OpenStreetMap contributors, ODbL 1.0',version=version,sha256=hashlib.sha256(p.read_bytes()).hexdigest(),files={f.name:hashlib.sha256(f.read_bytes()).hexdigest() for k in cities for f in out.glob(k+'.*pack')}),ensure_ascii=False),encoding='utf8')
 print(p,version,{k:len(v) for k,v in names.items()},flush=True)
for path in sys.argv[1:]:build(Path(path))
(out/'index.tsv').write_text('\n'.join(f'{k}\t{a}\t{b}' for cities in regions.values() for k,(a,b) in cities.items() if (out/(k+'.tsv.pack')).exists()),encoding='utf8')

# Complete features such as a museum or an enclosed park may only be named on the relation.
if len(sys.argv)>1:
    subprocess.run([sys.executable, str(Path(__file__).with_name("area_index.py")), *sys.argv[1:]], check=True)
