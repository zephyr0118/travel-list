from collections import defaultdict
"""Build ODbL administrative and travel POI index. Inputs match cities/*.json."""
import gzip, hashlib, json, re, sys
from pathlib import Path
import osmium as osm
import shapely as geo

root = Path('app/src/main/assets/cities')
factory = osm.geom.WKBFactory()
rows = set()
def clean(s):
    return bool(s and 1 < len(s) <= 38 and re.search('[一-龥]',s) and not re.search(r'[\t\r\n|]',s))
def extract(path):
    meta = json.loads((root/(path.stem+'.json')).read_text('utf8'))
    assert hashlib.sha256(path.read_bytes()).hexdigest()==meta['sha256']
    divisions={o.tags.get('name'):o.tags.get('division_code') for o in osm.FileProcessor(str(path),osm.osm.RELATION)
               if o.tags.get('division_code') and o.tags.get('admin_level') in ('5','6')}
    names={code:name for name,code in divisions.items()}
    admin = []
    sites = []
    for obj in osm.FileProcessor(str(path)).with_areas().with_filter(osm.filter.KeyFilter('name','name:zh')):
        tags = obj.tags
        name = tags.get('name:zh') or tags.get('name')
        if not clean(name): continue
        if obj.is_area() and tags.get('boundary')=='administrative' and tags.get('admin_level') in ('5','6'):
            try:
                shape=geo.from_wkb(factory.create_multipolygon(obj))
                if not shape.is_valid: shape=geo.make_valid(shape)
                if not shape.is_empty: admin.append((name,shape,tags.get('admin_level')))
            except (RuntimeError,ValueError): pass
            continue
        if obj.is_node() and name in divisions and tags.get('place') in ('city','county','town'):
            rows.add(f'@\t{name}\t{obj.location.lat:.6f}\t{obj.location.lon:.6f}\t0\tadmin')
        kind=tags.get('tourism') or tags.get('historic') or tags.get('place') or tags.get('railway') or tags.get('leisure') or tags.get('amenity') or tags.get('natural')
        if kind in ('hamlet','village') and not name.endswith('村'):continue
        if kind not in {'attraction','museum','artwork','viewpoint','ruins','archaeological_site','monument','memorial','park','garden','peak','island','place_of_worship','station','town','village','theme_park','gallery','zoo','castle','beach','nature_reserve','hamlet','university','theatre'}:continue
        try:
            if obj.is_node():
                point=geo.Point(obj.location.lon,obj.location.lat)
                ref='n'+str(obj.id)
            elif obj.is_area():
                point=geo.from_wkb(factory.create_multipolygon(obj)).representative_point()
                ref=('w' if obj.from_way() else 'r')+str(obj.orig_id())
            else:continue
        except (RuntimeError,ValueError):continue
        for alias in {name,tags.get('short_name'),tags.get('alt_name'),tags.get('name:zh')}:
            if clean(alias) and ';' not in alias: sites.append((alias,point,ref,kind))
    index=geo.STRtree([s for _,s,_ in admin])
    for name,shape,level in admin:
        p=shape.representative_point()
        rows.add(f'@\t{name}\t{p.y:.6f}\t{p.x:.6f}\t{level}\tadmin')
    for name,point,ref,kind in sites:
        if kind=='station':
            for suffix in ('县','市'):
                region=name.removesuffix('站')+suffix
                if region in divisions:
                    for dest in {region,names.get(divisions[region][:4]+'00')} - {None}:
                        rows.add(f'{dest}\t{name}\t{point.y:.6f}\t{point.x:.6f}\t{ref}\t{kind}')
        for i in index.query(point,predicate='within'):
            town=admin[i][0]
            code=divisions.get(town,'')
            parent=names.get(code[:4]+'00')
            if parent and parent!=town and kind not in ('village','hamlet'):
                rows.add(f'{parent}\t{name}\t{point.y:.6f}\t{point.x:.6f}\t{ref}\t{kind}')
            rows.add(f'{town}\t{name}\t{point.y:.6f}\t{point.x:.6f}\t{ref}\t{kind}')
    print(path.stem,len(admin),len(sites),len(rows),flush=True)

for source in sys.argv[1:]:extract(Path(source))
groups=defaultdict(list)
for row in sorted(rows):
    key,data=row.split('\t',1)
    groups[key].append(data)
with (root/'districts.bin').open('wb') as blob,(root/'districts.tsv').open('w',encoding='utf8',newline='\n') as index:
    for name,lines in sorted(groups.items()):
        if name=='@':
            for line in lines:index.write('@\t'+line+'\n')
        else:
            chunk=gzip.compress(('\n'.join(lines)+'\n').encode(),mtime=0)
            index.write(f'{name}\t{blob.tell()}\t{len(chunk)}\n')
            blob.write(chunk)
