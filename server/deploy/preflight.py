"""Deployment checks for the service UID. No HTTP requests or access to seal.

Run with /usr/bin/python3 -I -B. Package validation uses an empty isolated
database. Only the explicit 'providers' check loads the live capability policy.
"""
from contextlib import closing
import os
from pathlib import Path
import sqlite3
import stat
import sys
from tempfile import TemporaryDirectory
import time


class CheckFailed(Exception):
    """All messages are fixed. Never print a path, a row or a provider error."""


def require(ok, code):
    if not ok:
        raise CheckFailed(code)


def offline(event, args):
    if event in ("socket.connect", "socket.getaddrinfo", "socket.gethostbyname",
                 "socket.sendto", "subprocess.Popen", "os.system"):
        raise CheckFailed("unexpected_network_or_subprocess")


def enhanced(root):
    # Treat a partial v8 directory as broken, never as a valid legacy package.
    modules = ("air.py", "airports.tsv", "discovery.py", "capabilities.py", "quota.py", "mcp.py")
    files = [root / "travel" / name for name in modules]
    if not any(p.exists() for p in files):
        return False
    require(all(p.is_file() and not p.is_symlink() for p in files), "incomplete_tools")
    return True


def package(root, geography):
    from atlas import Atlas
    from cryptography.fernet import Fernet
    from travel import service
    from travel.store import Store

    require(Path(service.__file__).resolve() == root / "travel" / "service.py", "wrong_service")
    require(Atlas(geography, online=False).health().get("status") == "ready", "index_not_ready")
    pack = root / "atlas" / "photo-pack"
    if pack.exists() or pack.is_symlink():
        from atlas.media_pack import verify
        require(verify(geography, pack)["verified"], "invalid_photo_pack")
    tables = {"plans", "turns", "accounts", "commands", "tools", "events", "beats"}
    airports = 0
    if enhanced(root):
        from travel.air import airports as read_airports
        airports = len(read_airports())
        # The same bounds are enforced by tools/airport_index.py.
        require(3000 < airports < 10000, "airport_index_invalid")
        tables.update({"resource", "dispatch", "breaker", "dispatch_stats"})
    if (root / "travel" / "album.py").is_file():
        tables.update({"albums", "album_snapshots", "art_calls"})
    if (root / "travel" / "preflight.py").is_file():
        tables.add("preflight")
    with TemporaryDirectory(prefix="along-preflight-") as sandbox:
        store = Store(sandbox, Fernet.generate_key())
        store.init()
        store.init()
        with store.db() as db:
            actual = {row[0] for row in db.execute("SELECT name FROM sqlite_master WHERE type='table'")}
            require(tables <= actual and db.execute("PRAGMA user_version").fetchone()[0] == 1,
                    "schema_mismatch")
            require(not db.execute("SELECT 1 FROM plans LIMIT 1").fetchone(), "sandbox_not_empty")
    print("package ready, airports", airports)


def check_providers(caps, allowed, expected, sockets):
    ready = sum(caps.enabled(name) for name in allowed)
    print("enabled", ready, "configuration_issues", len(caps.errors))
    for request in expected:
        name, _, operation = request.partition(".")
        require(name in allowed and caps.enabled(name, operation or None), "provider_not_enabled")
        if name in ("rail", "notes"):
            path = sockets / (name + ".sock")
            # Never connect: a handshake can launch Chromium or load rail data.
            st = path.lstat()
            require(stat.S_ISSOCK(st.st_mode) and st.st_uid == 0 and not st.st_mode & 0o007
                    and os.access(path, os.W_OK), "socket_inaccessible")


def read_only(path):
    require(path.is_file() and not path.is_symlink(), "state_missing")
    return closing(sqlite3.connect(path.resolve().as_uri() + "?mode=ro", uri=True, timeout=4))


def rollback(path, now):
    # A 7.0 planner would ignore the v8 enrichment queue and use a different
    # tool receipt signature. Do not unseal or rewrite any checkpoint here.
    with read_only(path) as db:
        db.execute("BEGIN")
        active = db.execute("""SELECT count(*) FROM plans
            WHERE state IS NULL OR state NOT IN ('completed','cancelled','failed','unknown') OR lease IS NOT NULL""").fetchone()[0]
        outbox = db.execute("""SELECT count(*) FROM turns
            WHERE state IS NULL OR state NOT IN ('completed','failed','aborted','unknown')""").fetchone()[0]
        held = 0
        tables = {r[0] for r in db.execute("SELECT name FROM sqlite_master WHERE type='table'")}
        if "dispatch" in tables:
            held = db.execute("SELECT count(*) FROM dispatch WHERE outcome IS NULL OR outcome='sent' AND (expires IS NULL OR expires>?)",
                              (now,)).fetchone()[0]
        # 8.0 has no worker for 8.5 photos. A paused album is resumable,
        # and a cancelled album may still have a request in flight.
        if "albums" in tables:
            held += db.execute("""SELECT count(*) FROM albums
                WHERE state IS NULL OR state NOT IN ('done','cancelled','failed') OR lease IS NOT NULL OR auth IS NOT NULL
                """).fetchone()[0]
        if "art_calls" in tables:
            held += db.execute("""SELECT count(*) FROM art_calls
                WHERE state IS NULL OR state NOT IN ('ready','rejected','removed','unknown')""").fetchone()[0]
        if "album_snapshots" in tables:
            # Undo can restore a paused, authorized queue whose priority
            # policy a legacy album worker would interpret as unlimited.
            held += db.execute("""SELECT count(*) FROM album_snapshots
                WHERE state IS NULL OR state NOT IN ('done','cancelled','failed')
                   OR authorized IS NOT 0""").fetchone()[0]
        if "art_controls" in tables:
            # A completed album can still be refilled. Older workers ignore
            # the plan cap and remove dispatch markers while the plan lives.
            held += db.execute("""SELECT count(*) FROM art_controls c
                WHERE c.cap IS NOT NULL OR EXISTS
                  (SELECT 1 FROM art_calls a WHERE a.job=c.job)""").fetchone()[0]
        # Older executors cannot resume an opted-in review even when the
        # original plan and its album are already complete.
        if "preflight" in tables:
            held += db.execute("""SELECT count(*) FROM preflight
                WHERE state IS NOT 'done' OR lease IS NOT NULL""").fetchone()[0]
    require(not (active or outbox or held), "rollback_requires_idle_queue")


def workers(path, since, now):
    with read_only(path) as db:
        roles = {row[0] for row in db.execute(
            "SELECT role FROM beats WHERE stamp>=? AND stamp>? AND stamp<=?", (since, now - 45, now + 5))}
    require({"planner", "executor"} <= roles, "waiting_for_workers")


def main(args):
    sys.addaudithook(offline)
    if args[:1] == ["rollback"] and len(args) == 2:
        rollback(Path(args[1]), time.time())
    elif args[:1] == ["workers"] and len(args) == 3:
        workers(Path(args[1]), int(args[2]), time.time())
    elif args[:1] in (["package"], ["providers"]) and len(args) >= 3:
        root = Path(args[1]).resolve(strict=True)
        sys.path.insert(0, str(root))
        if args[0] == "package" and len(args) == 3:
            package(root, Path(args[2]).resolve(strict=True))
        elif args[0] == "providers":
            require(enhanced(root), "legacy_service")
            from travel.capabilities import SPEC, ADDITIONAL
            from travel.discovery import Registry
            check_providers(Registry()(), set(SPEC) | ADDITIONAL, args[2:], Path("/run/along-travel-tools"))
        else:
            raise CheckFailed("invalid_check")
    else:
        raise CheckFailed("invalid_check")


if __name__ == "__main__":
    try:
        main(sys.argv[1:])
    except CheckFailed as exc:
        print("preflight:", str(exc), file=sys.stderr)
        sys.exit(1)
    except Exception:
        print("preflight: unavailable", file=sys.stderr)
        sys.exit(1)
