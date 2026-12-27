"""Coordinates are (latitude, longitude) internally. Never guess the datum.

The caller establishes the covered mainland region before requesting the
GCJ-02 projection. A bounding box alone cannot distinguish mainland China,
Hong Kong, Macau, Taiwan, or a location across a border.
"""
from math import atan2, cos, hypot, isfinite, pi, radians, sin, sqrt

from .quota import Failure


def pair(lat, lon):
    try:
        if isinstance(lat, bool) or isinstance(lon, bool):
            raise ValueError()
        lat, lon = float(lat), float(lon)
        if not (isfinite(lat) and isfinite(lon) and -85 <= lat <= 85 and -180 <= lon <= 180 and
                (lat != 0 or lon != 0)):
            raise ValueError()
        return lat, lon
    except (ValueError, OverflowError, TypeError):
        raise Failure("invalid") from None


def mainland(lat, lon):
    if not (17.5 < lat < 54.5 and 72 < lon < 135.5):
        return False
    # Fail closed at the SAR land boundaries. For adjoining mainland
    # districts the caller may instead use an authorized WGS84 provider.
    return not ((21.85 < lat < 22.55 and 113.82 < lon < 114.46) or
                (22.06 < lat < 22.22 and 113.52 < lon < 113.61) or
                (21.6 < lat < 25.5 and 119.9 < lon < 122.3))


def gcj(lat, lon):
    x, y = lon - 105., lat - 35.
    common = (.1*x*y + (40/3)*(sin(6*pi*x)+sin(2*pi*x)))
    dy = (-100 + 2*x + 3*y + .2*y*y + .2*sqrt(abs(x)) + common +
          (2/3)*(20*sin(pi*y) + 40*sin(pi*y/3) + 160*sin(pi*y/12) + 320*sin(pi*y/30)))
    dx = (300 + x + 2*y + .1*x*x + .1*sqrt(abs(x)) + common +
          (2/3)*(20*sin(pi*x) + 40*sin(pi*x/3) + 150*sin(pi*x/12) + 300*sin(pi*x/30)))
    rad = radians(lat)
    s = 1 - .006693421622965943 * sin(rad)**2
    return (lat + dy*180*s*sqrt(s)/(pi*6378245*(1-.006693421622965943)),
            lon + dx*180*sqrt(s)/(pi*6378245*cos(rad)))


def transform(point, source, target, region):
    lat, lon = pair(*point)
    if source not in ("BD09","GCJ02","WGS84") or target not in ("BD09","GCJ02","WGS84"):
        raise Failure("invalid")
    if source == target:
        return lat, lon
    if region != "CN" or not mainland(lat, lon):
        raise Failure("unsupported")
    angle = pi*3000/180
    if source == "WGS84":
        lat, lon = gcj(lat, lon)
    elif source == "BD09":
        y, x = lat-.006, lon-.0065
        theta = atan2(y, x) - .000003*cos(x*angle)
        dist = hypot(x, y) - .00002*sin(y*angle)
        lat, lon = dist*sin(theta), dist*cos(theta)
    if target == "BD09":
        theta = atan2(lat, lon) + .000003*cos(lon*angle)
        dist = hypot(lon, lat) + .00002*sin(lat*angle)
        return dist*sin(theta)+.006, dist*cos(theta)+.0065
    if target == "GCJ02":
        return lat, lon
    y, x = lat, lon
    for _ in range(4):
        a, b = gcj(y, x)
        y += lat-a
        x += lon-b
    return pair(y, x)


def wire(point, datum, region, lon_first=False):
    a, b = transform((point["lat"], point["lon"]), point["crs"], datum, region)
    return f"{b:.6f},{a:.6f}" if lon_first else f"{a:.6f},{b:.6f}"


def projected(value, datum, region):
    lat, lon = transform(value, datum, "WGS84", region)
    return [round(lat, 6), round(lon, 6)]
