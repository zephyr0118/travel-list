"""Derive an offline lookup of scheduled airports, without fetching at runtime.

Input: airports.csv from https://ourairports.com/data/ (public domain).
Keep airport names and geography only, never third-party links or comments.
"""
import argparse
import csv
import hashlib
from pathlib import Path
import re


def build(source, output):
    records = {}
    with source.open(encoding="utf-8-sig",newline="") as f:
        for row in csv.DictReader(f):
            code = row["iata_code"]
            if row["scheduled_service"]!="yes" or not re.fullmatch("[A-Z]{3}",code):
                continue
            if code in records:
                raise ValueError("ambiguous airport code")
            lat,lon = float(row["latitude_deg"]),float(row["longitude_deg"])
            if not (-85<lat<85 and -180<=lon<=180) or (lat==lon==0) or row["type"] not in (
                    "small_airport","medium_airport","large_airport"):
                continue
            name = " ".join(row["name"].split())
            country = row["iso_country"]
            if not re.fullmatch("[A-Z]{2}",country) or not name or re.search(r"https?://|[<>@]",name):
                continue
            size = {"large_airport":3,"medium_airport":2}.get(row["type"],1)
            records[code] = f"{code}\t{country}\t{size}\t{lat:.5f}\t{lon:.5f}\t{name[:110]}"
    if not 3000<len(records)<10000:
        raise ValueError("unexpected dataset size")
    data = "\n".join(records[k] for k in sorted(records))+"\n"
    output.write_text(data,encoding="utf8",newline="\n")
    print("Source SHA256",hashlib.sha256(source.read_bytes()).hexdigest())
    print("Scheduled airports",len(records))


if __name__ == "__main__":
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument("source",type=Path)
    parser.add_argument("output",type=Path)
    args=parser.parse_args()
    build(args.source,args.output)
