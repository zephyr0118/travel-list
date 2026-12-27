"""Count public administrative boundary layers for a pinned extract. No points."""
from __future__ import annotations

import argparse
from collections import Counter
import json
from pathlib import Path

from .common import public_label
from .international import area_label
from .regional import _layer
from .regions import REGIONS, SINGAPORE, SOUTH_KOREA
from .survey import verify


def inspect(source, region):
    import osmium as osm
    verify(source, region)
    levels, skipped, kept = Counter(), [], []
    items = osm.FileProcessor(str(source), osm.osm.RELATION).with_filter(
        osm.filter.TagFilter(("boundary", "administrative")))
    for rel in items:
        tags = dict(rel.tags)
        level = tags.get("admin_level", "-")
        label = tags.get("name:ko", tags.get("name", "")) if region == SOUTH_KOREA else tags.get("name", "")
        if not public_label(label):
            continue
        if region in (SOUTH_KOREA, SINGAPORE):
            _, layer = area_label(tags, region)
        else:
            layer = _layer(tags, region)
        levels[(level, label[-1] if region == SOUTH_KOREA else "", layer or "other")] += 1
        if region == SOUTH_KOREA and not (label.endswith(("시", "군", "구")) and level in {"4","5","6","7","8"}):
            continue
        if region == SINGAPORE and not (level == "2" or "johor bahru" in label.casefold()):
            continue
        if region not in (SINGAPORE, SOUTH_KOREA) and layer != "city":
            continue
        zh = next((tags[k] for k in ("name:zh-Hans", "name:zh", "name:zh-Hant") if tags.get(k)), "")
        description = [level,label,zh if public_label(zh) else "",tags.get("wikidata",""),layer]
        (kept if layer else skipped).append(description)
    return dict(region=region, counts=[[*k,v] for k,v in sorted(levels.items())],
                omitted=sorted(skipped), recognized=sorted(kept))


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("region", choices=sorted(set(REGIONS)-{"china"}))
    parser.add_argument("source", type=Path)
    args = parser.parse_args()
    print(json.dumps(inspect(args.source, args.region), ensure_ascii=False, separators=(",",":")))

