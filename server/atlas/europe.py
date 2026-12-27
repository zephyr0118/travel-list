"""Optional municipal imports for the Catalan and southern French extracts.

Keep aliases narrow and reversible. Coordinates always come from the same
feature in the pinned PBF, never from a city list or a search suggestion.
"""
from __future__ import annotations

import re
from unicodedata import normalize

from .common import key, public_label

CATALUNYA = "cataluna"
LANGUEDOC = "languedoc-roussillon"
EUROPE = (CATALUNYA, LANGUEDOC)
FIELDS = ("name:ca", "name:fr", "name:es", "name:oc", "loc_name")
_CITIES = {
    "Barcelona": ("巴塞罗那", "巴塞隆拿", "巴塞隆纳", "西班牙巴塞罗那"),
    "Perpignan": ("佩皮尼昂", "佩皮尼扬", "Perpinyà", "Perpiñán", "法国佩皮尼昂"),
    "Girona": ("赫罗纳", "吉罗纳", "Gerona"),
    "Tarragona": ("塔拉戈纳",), "Lleida": ("莱里达", "Lérida"),
    "Figueres": ("菲格拉斯", "菲格雷斯", "Figueras"),
    "Sitges": ("锡切斯",), "Badalona": ("巴达洛纳",),
    "Montpellier": ("蒙彼利埃",), "Nîmes": ("尼姆", "Nimes"),
    "Carcassonne": ("卡尔卡松",), "Narbonne": ("纳博讷", "纳博纳"),
    "Béziers": ("贝济耶", "Beziers"), "Sète": ("塞特", "Sete"),
    "Collioure": ("科利乌尔",), "Cerbère": ("瑟贝尔", "Cerbere"),
}
MUNICIPAL_NAMES = {key(form): labels[0] for city, labels in _CITIES.items() for form in (city, *labels)}
LOCAL_NAMES = {labels[0]: city for city, labels in _CITIES.items()}

# Sants, metro and tram signs can contain a literal pipe. It must not
# become the separator between independent search aliases in the index.
_TRANSIT_PAIR = re.compile(r"([a-zA-ZÀ-ž][a-zA-ZÀ-ž'’. -]{1,42})\s*\|\s*([a-zA-ZÀ-ž][a-zA-ZÀ-ž'’. -]{1,42})")


def sign(text):
    if not isinstance(text, str) or "|" not in text:
        return text
    m = _TRANSIT_PAIR.fullmatch(text.strip())
    return m[1].strip()+" - "+m[2].strip() if m else text


def folded(text):
    """Generate a searchable Latin spelling while retaining the actual sign."""
    if not re.fullmatch(r"[a-zA-ZÀ-ž0-9&'’.·,() /‐–-]+", text):
        return text
    return re.sub(r"[\u0300-\u036f]", "", normalize("NFD", text))


def alternatives(names, kind, region):
    for text in tuple(names):
        bare = folded(text)
        if bare != text and public_label(bare):
            names.append(bare)
    if kind in {"station", "halt"}:
        station = names[0]
        if region == LANGUEDOC and not key(station).startswith("gare"):
            names.append("Gare de "+station)
        if region == CATALUNYA and not key(station).startswith(("estacio", "estació", "estación")):
            names.extend(("Estació de "+station, "Estación de "+station))
        if not key(station).endswith("station"):
            names.append(station+" Station")


def municipality(tags, region):
    if tags.get("admin_level") != "8" or tags.get("boundary") != "administrative":
        return "", ""
    # Validate the administrative codes before accepting a border polygon.
    if region == LANGUEDOC:
        if not re.fullmatch(r"(?:11|30|34|48|66)[0-9]{3}", tags.get("ref:INSEE", "")):
            return "", ""
    elif region == CATALUNYA:
        code = tags.get("ine:municipio", "")
        if (not re.fullmatch(r"(?:08|17|25|43)[0-9]{3}", code)
                or not re.fullmatch(code + r"[0-9]{6}", tags.get("ref:ine", ""))):
            return "", ""
    else:
        return "", ""
    name = tags.get("name", "")
    return (MUNICIPAL_NAMES.get(key(name), name), "city") if public_label(name) else ("", "")

