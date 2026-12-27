"""Filter map text before packaging and check decoded text independently.

These extracts contain public map labels only. A name tag with an embedded
contact, private home marker or account identifier must not reach the assets.
Coordinates, OSM source IDs and routes are separate typed fields.
"""
from __future__ import annotations

import re
from unicodedata import normalize


_CONTACT = re.compile(
    r"https?[:/]|www\.|@|"
    r"\b[\w-]+\.(?:com|org|net|cn|info|asia|shop|vip|xyz|io|me|tv|app)\b|"
    r"[0-9]{7,}|(?:\+?86[- .]?)?1[3-9][0-9][- .]?[0-9]{4}[- .]?[0-9]{4}|"
    r"0[0-9]{2,3}[- .]+[0-9]{3,4}[- .]?[0-9]{4}|"
    r"(?:电话|電話|热线|手機|手机|微信|微訊|邮箱|帐号|账号|联系|聯繫|"
    r"(?<![a-z])(?:wechat|qq|whatsapp|tel|phone)(?![a-z]))"
    r"\s*[:：号碼]?\s*(?:\+?\d|[a-z][a-z0-9._-]{3,})", re.I
)
_PRIVATE = re.compile(
    r"私人(?:宅邸|住宅|别墅|住所|住址|宅院)|家庭住址|家庭地址|我(?:的)?家$|"
    r"(?:[的の]|爷爷|奶奶|姥姥|外婆|外公|妈妈|爸爸|朋友|舅舅|姑姑|叔叔)家$|"
    r"(?:^|\s)(?:my|private) (?:home|house|residence|address)$|"
    r"\w+['’]s (?:home|house|residence|address)$|"
    r"室[０-９0-9]+号?$|[0-9]+(?:栋|幢|号楼|单元)[\s0-9\-单元室]+$", re.I
)
_CONTROL = re.compile(r"[\x00-\x1f\x7f-\x9f\u200b-\u200f\u202a-\u202e\u2066-\u2069\ufeff]")


def label_issue(name: str) -> str | None:
    """Return only the reason, never echo potentially sensitive input to logs."""
    if not name:
        return None  # unnamed physical facilities are allowed
    if _CONTROL.search(name):
        return "control"
    value = normalize("NFKC", name)
    if _CONTACT.search(value):
        return "contact"
    if _PRIVATE.search(value):
        return "private"
    return None


def public_map_label(name: str) -> str | None:
    """Remove hidden characters and refuse links or private dedications."""
    value = _CONTROL.sub("", name).strip()
    return None if label_issue(value) or (name and not value) else value
