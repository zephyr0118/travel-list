"""Narrow, evidence-based reuse between stops already resolved in this plan."""
import re

from atlas.common import coords, key, locality
from .localities import public
from .tickets import endpoint

_TERMINAL = re.compile(r"[\u3400-\u9fff]{2,19}机场t[1-9]\d?")
_TRAIN = re.compile(r".{2,40}(?:站|駅)$")
_RIDES = {"TRANSPORT", "TRANSIT"}


def _confirmed(point, city, town=""):
    return (coords(point) and point.get("id") and point.get("source")
            and point.get("confidence")=="high" and city and point.get("city")
            and (locality(point["city"])==locality(city) or
                 (point.get("district")==city and town and locality(town)==locality(point["city"]))))


def _arrival(stop, following):
    """Match the numbered terminal in an adjacent public arrival stop.
    Neither the boarding point nor an airport centroid is a substitute.
    """
    if (stop.get("type") not in _RIDES or stop.get("arrivalPoint") or
            not stop.get("dropoff") or not stop.get("arrivalCity") or
            following.get("type") not in ("BUFFER","ACTIVITY","FREE_TIME","NOTE")):
        return
    dest = endpoint(stop["dropoff"],"flight")
    pin = following.get("point")
    if (not _TERMINAL.fullmatch(dest) or not _confirmed(pin,stop["arrivalCity"])
            or pin.get("role") not in ("STATION","SUBJECT")
            or pin.get("kind") not in ("terminal","aerodrome","attraction","airport","building")
            or pin.get("precision") in ("building","street_corner")
            or dest!=endpoint(following.get("title",""),"flight")
            or dest!=endpoint(pin.get("name",""),"flight")
            or pin["id"]==(stop.get("point") or {}).get("id")):
        return
    # An exact passenger terminal can be supplied as a building by the
    # POI source. Expose the transfer role and preserve the original ID.
    stop["arrivalPoint"] = dict(pin, kind="terminal", role="STATION")


def _station(stop, day, vicinity):
    """A meal named for a station is a meeting area, not a restaurant POI."""
    if (stop.get("type")!="FOOD" or stop.get("point") or
            (stop.get("location") or {}).get("status")=="ambiguous" or
            any(stop.get(k) for k in ("address","entryName","exitName"))):
        return
    label = stop["title"]
    city = stop.get("city") or day.get("city")
    if not city or not _TRAIN.fullmatch(label) or not public(label):
        return
    sources = {}
    for row in vicinity:
        if row.get("type") not in _RIDES | {"NOTE","BUFFER","ACTIVITY","FREE_TIME"}:
            continue
        for name,pin in ((row.get("title"),row.get("point")), (row.get("dropoff"),row.get("arrivalPoint"))):
            if (name!=label or not _confirmed(pin,city,day.get("city")) or pin.get("role")!="STATION"
                    or pin.get("kind") not in ("station","railway_station","train_station","metro_station")
                    or key(pin.get("name",""))!=key(label)):
                continue
            sources[pin["id"]]=pin
    if len(sources)!=1:
        return
    stop.pop("location",None)
    stop["point"] = dict(next(iter(sources.values())),precision="station_meeting")
    stop["locationNote"] = "只定位到车站集合点，尚未选定餐厅，请另留站内步行和用餐时间。"


def bind_stops(data):
    # Called at the transition from place to route, before any road lookup.
    for day in data["days"]:
        rows = day["items"]
        for left, right in zip(rows,rows[1:]):
            _arrival(left,right)
        for idx,row in enumerate(rows):
            _station(row,day,rows[max(0,idx-1):idx]+rows[idx+1:idx+2])
