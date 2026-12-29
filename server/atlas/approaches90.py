"""Reviewed public street references for walking, never a venue entrance.

© OpenStreetMap contributors, ODbL 1.0. Coordinates use the RD70 snapshot
and its metre-scale rounding. The public sources identify a street or parcel,
not an exact door. No road is selected by proximity alone.
"""
from .common import coords


# The key includes the identity and pin used during review. A changed map,
# branch or independently supplied pin needs a fresh survey.
_SITES = {
    # The museum is inside 朝天宫 (w446638070). Its east-side street is
    # explicitly listed by the city. Stay north of the bridge; do not route
    # through the isolated service way w1094065355 or the compound wall.
    ("w1094066480", "南京市", "秦淮区", "南京市博物馆", "museum", "SUBJECT",
     (32.03757, 118.769966)): (
        "n10019970994", 32.034859, 118.770505, "朝天宫东侧王府大街与建邺路口", "w146496700",
        "https://www.nanjing.gov.cn/xxgkn/jytabljggk/2025njytabl/shizxta/202512/t20251203_5704528.html"),
    # The hotel's mapped parcel lists 汉中路. Stop at the junction, before
    # crossing to the hotel. Do not use the carriageway tagged foot=no, the
    # underground concourse or a private service driveway as the door.
    ("w155883046", "南京市", "鼓楼区", "金陵饭店", "hotel", "BRANCH",
     (32.045054, 118.777803)): (
        "n4225751323", 32.043961, 118.776172, "西南侧汉中路与王府大街口，过街另核",
        "w61879252", "https://www.openstreetmap.org/way/155883046"),
    # Public pedestrian access on 鸣羊街, adjacent to the garden's east
    # perimeter. Path w318162964 leads away from the garden, not into it.
    ("w91997119", "南京市", "秦淮区", "愚园", "park", "AREA",
     (32.018051, 118.768481)): (
        "n1068746683", 32.018220, 118.769341, "东侧鸣羊街临街段", "w91997117",
        "https://dfz.nanjing.gov.cn/gzdt/202506/t20250617_5587688.html"),
    # 赤峰道 72 号. Use the street intersection only; n420510625 is a
    # crossing marker, and is not a connected entrance in this road pack.
    ("w300425536", "天津市", "和平区", "瓷房子", "park", "AREA",
     (39.123725, 117.196055)): (
        "n420510627", 39.123267, 117.195991, "西南侧赤峰道与新华路口", "w468600186",
        "https://s.visitbeijing.com.cn/attraction/118490"),
}


def reviewed_frontage(place):
    if place.get("snapshotAt") != "2026-12-25T21:21:35Z" or place.get("confidence") != "high":
        return None
    key = (place.get("id"), place.get("city"), place.get("district"), place.get("name"),
           place.get("kind"), place.get("role"), coords(place))
    site = _SITES.get(key)
    if site:
        return place["name"], place["district"], *site
    return None
