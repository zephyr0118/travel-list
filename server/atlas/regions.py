"""Public regional supplements are opt-in. Always validate the exact source."""

from __future__ import annotations

from .common import PBF_SHA256
from .europe import CATALUNYA, LANGUEDOC

REGIONS = {
    "china": ("https://download.geofabrik.de/asia/china/china-261225.osm.pbf", PBF_SHA256),
    "kansai": ("https://download.geofabrik.de/asia/japan/kansai/kansai-261225.osm.pbf",
               "43768c8ff7537f56993ab7061d063055e7ea2b2eedbf9428de9c0bbac8b26408"),
    "kanto": ("https://download.geofabrik.de/asia/japan/kanto/kanto-261225.osm.pbf",
              "7b4137083d27dcff8c8db2a730ec703b5b8e83766449a4cdd612eebff928848f"),
    "kyushu": ("https://download.geofabrik.de/asia/japan/kyushu/kyushu-261225.osm.pbf",
               "f686bfb24f85fd10c2c59a6588e36e47a11ede02824aec2a0657706a3e3252ca"),
    "chugoku": ("https://download.geofabrik.de/asia/japan/chugoku/chugoku-261225.osm.pbf",
                "f841312f44bf18f7b337ccb7ca70f56ef766b687ca0ed89549fe570d764e65a9"),
    "hokkaido": ("https://download.geofabrik.de/asia/japan/hokkaido/hokkaido-261225.osm.pbf",
                 "fdcc649040209e9740f78fb19463613b140feb8d13c30182848e4d85a610f268"),
    "south-korea": ("https://download.geofabrik.de/asia/south-korea/south-korea-261225.osm.pbf",
                    "d0fdb4da54572e78f2903fda58b0f1ee4a506cd0da8b59848f7bf8febc18e4ba"),
    "malaysia-singapore-brunei": (
        "https://download.geofabrik.de/asia/malaysia-singapore-brunei/malaysia-singapore-brunei-261225.osm.pbf",
        "f84cc4e5d60141f2ffaa785747acadc7f1d2e868e76fd972f135571efa11affc"),
    "taiwan": ("https://download.geofabrik.de/asia/taiwan/taiwan-261225.osm.pbf",
               "b4b1c4377bd1164d170a94a89e7eea2ac65380e1f48d5d9d94284b0d1299ce8f"),
    CATALUNYA: ("https://download.geofabrik.de/europe/spain/cataluna/cataluna-261225.osm.pbf",
                "9cf7f208033095735c6d48e59e5714189de6320cf24224034518052b970db3e1"),
    LANGUEDOC: ("https://download.geofabrik.de/europe/france/languedoc-roussillon/languedoc-roussillon-261225.osm.pbf",
                "e29003c2502472ededa621a2c4b75ebba5313c791164da9478813145bda604e2"),
}

SOUTH_KOREA = "south-korea"
SINGAPORE = "malaysia-singapore-brunei"
JAPANESE = ("kansai", "kanto", "kyushu", "chugoku", "hokkaido")


def pack_hint(xy):
    """Select a graph bucket, never a city or a coordinate.

    These bounds deliberately target connected travel corridors. The
    regional compiler additionally requires municipal polygon membership.
    A location outside one of the extracts cannot create any missing edge.
    """
    lat, lon = xy
    # Select a local graph only. A municipal polygon and a verified
    # statistical code, never this routing hint, establish a place's city.
    if 40.45 <= lat <= 45.05 and .10 <= lon <= 4.95:
        if lon <= 3.38 and lat < (42.76 if lon < 1.9 else 42.44):
            return CATALUNYA
        return LANGUEDOC
    if 1.10 <= lat <= 1.80 and 103.45 <= lon <= 104.13:
        return SINGAPORE
    if 41.30 <= lat <= 45.65 and 139.3 <= lon <= 146.0:
        return "hokkaido"
    # The Japanese islands of Tsushima and Iki must not be assigned to the
    # Korean peninsula by a simple longitude split.
    if 34.0 <= lat <= 34.73 and 129.12 <= lon <= 129.54 or 33.7 <= lat < 34.0 and 129.58 <= lon <= 129.86:
        return "kyushu"
    if 33.05 <= lat <= 38.65 and 124.0 <= lon <= (129.75 if lat < 34.45 else 131.0):
        return SOUTH_KOREA
    if 30.10 <= lat <= 34.0 and 128.45 <= lon <= 132.14:
        if 33.94 <= lat and lon >= 130.88 and (lat > 33.966 or lon > 130.99):
            return "chugoku"
        return "kyushu"
    if 33.8 <= lat <= 35.85 and 130.8 <= lon < 134.14:
        return "chugoku"
    if 32.5 <= lat <= 36.8 and 133.0 <= lon <= 137.7:
        return "kansai"
    if 34.7 <= lat <= 37.3 and 138.2 <= lon <= 141.0:
        return "kanto"
    if 21.7 <= lat <= 25.5 and (119.9 if lat <= 24.4 else 120.5) <= lon <= 122.2:
        return "taiwan"
    return "china"


def local_pack(root, xy):
    """Never interpolate across independently processed graphs."""
    region = pack_hint(xy)
    return root if region == "china" else root / region


def timezone_hint(xy):
    region = pack_hint(xy)
    if region == CATALUNYA:
        return "Europe/Madrid"
    if region == LANGUEDOC:
        return "Europe/Paris"
    if region in JAPANESE:
        return "Asia/Tokyo"
    if region == "taiwan":
        return "Asia/Taipei"
    if region == SOUTH_KOREA:
        return "Asia/Seoul"
    if region == SINGAPORE:
        return "Asia/Singapore"
    return None

