"""Extract unambiguous Chinese names from GeoNames cities15000.zip (CC BY 4.0).
Usage: python tools/town_index.py path/to/cities15000.zip
"""
from collections import defaultdict
from pathlib import Path
from zipfile import ZipFile
import sys, re

def build(path):
    places=defaultdict(set)
    capitals=defaultdict(set)
    with ZipFile(path) as z:
        for line in z.read("cities15000.txt").decode().splitlines():
            c=line.split("\t")
            if c[7] in ("PPLX","PPLH","PPLQ","PPLW"): continue
            for name in set(c[3].split(",")):
                if not re.fullmatch("[一-龥]{2,9}",name): continue
                if name.endswith(("镇","村","区","街道","乡")):continue
                if name.endswith("市") and len(name)>2:name=name[:-1]
                point=(c[0],c[4],c[5],c[8],c[17])
                places[name].add(point)
                if c[8]=="CN" and c[7] in ("PPLC","PPLA","PPLA2"):
                    capitals[name].add(point)
    dst=Path("app/src/main/assets/cities/towns.tsv")
    with dst.open("w",encoding="utf8",newline="\n") as out:
        for name,rows in sorted(places.items()):
            # For the city viewport only, prefer a unique prefecture over homonymous towns.
            if len(capitals[name])==1:rows=capitals[name]
            if len(rows)==1:out.write("\t".join((name,*next(iter(rows))))+"\n")
    print(dst,len(dst.read_text("utf8").splitlines()))
if __name__=="__main__":build(sys.argv[1])
