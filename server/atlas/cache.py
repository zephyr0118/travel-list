"""Withdraw a single authorised thumbnail. Only an operator may call this.

    python3 -m atlas.cache CACHE_DIR withdraw SHA256

No user database is opened. The persistent marker also vetoes republication
from the read-only release, an in-flight request or a subsequent recheck.
"""
from __future__ import annotations

import argparse
from contextlib import closing
import json
from pathlib import Path
import sqlite3
import time

from .media import _DIGEST


def withdraw(root: Path, fingerprint: str):
    if not isinstance(fingerprint, str) or not _DIGEST.fullmatch(fingerprint):
        raise ValueError("Expected a single lowercase SHA-256")
    root = root.resolve(strict=True)
    public, markers = root / "media", root / "blocked"
    db = root / "commons.sqlite"
    if not public.is_dir() or any(p.is_symlink() or p.resolve().parent != root for p in (public, markers, db)):
        raise ValueError("Unexpected public cache layout")
    file = public / (fingerprint+".jpg")
    marker = markers / fingerprint
    if file.is_symlink() or marker.is_symlink():
        raise ValueError("Unexpected public cache entry")
    markers.mkdir(exist_ok=True, mode=0o700)
    marker.touch(mode=0o600)
    file.unlink(missing_ok=True)
    removed = 0
    if db.is_file():
        with closing(sqlite3.connect(db.as_uri()+"?mode=rw", uri=True, timeout=1)) as connection, connection:
            rows = connection.execute("select q, data from result where instr(data,?) > 0", (fingerprint,))
            for ident, raw in rows.fetchall():
                items = json.loads(raw)
                kept = [p for p in items if p["sha256"] != fingerprint]
                removed += len(items)-len(kept)
                if kept:
                    connection.execute("update result set data=? where q=?", (json.dumps(kept), ident))
                elif items:
                    connection.execute("update result set data='[]',code='withdrawn',expires=? where q=?",
                                       (int(time.time())+6*3600, ident))
                connection.execute("delete from pending where q=?", (ident,))
    return {"status": "withdrawn", "sha256": fingerprint, "cacheEntries": removed}


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("cache", type=Path)
    parser.add_argument("action", choices=("withdraw",))
    parser.add_argument("sha256")
    args = parser.parse_args()
    print(json.dumps(withdraw(args.cache, args.sha256)))

