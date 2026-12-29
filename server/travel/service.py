"""Entrypoints for three separately supervised processes on the same host."""
import argparse
import logging
import os
from pathlib import Path
import signal
import queue
import sqlite3
import threading

from atlas import Atlas
from .api import Service, Server
from .executor import Executor
from .gateway import Gateway
from .store import Store, busy
from .workflow import Planner
from .discovery import Registry
from .album import AlbumWorker
from .preflight import Worker as PreflightWorker


def serve_workers(role, workers, closing):
    """One process owns recovery. A normal SIGTERM lets sent calls finish."""
    leader = workers[0]
    errors = queue.SimpleQueue()
    while not closing.is_set():
        try:
            leader.recover()
            for worker in workers[1:]:
                if isinstance(worker, AlbumWorker):
                    worker.recover()
            break
        except sqlite3.OperationalError as exc:
            if not busy(exc):
                raise
            closing.wait(0.5)

    def perform(worker):
        try:
            while not closing.is_set():
                try:
                    if not worker.step():
                        closing.wait(0.45)
                except sqlite3.OperationalError as exc:
                    if not busy(exc):
                        raise
                    # No outgoing calls are replayed. The next step will claim
                    # a fresh lease or read the persisted outbox.
                    closing.wait(0.5)
        except BaseException as exc:
            errors.put(exc)
            closing.set()

    threads = [threading.Thread(target=perform, args=(worker,), name=f"{role}-{n}")
               for n, worker in enumerate(workers)]
    for thread in threads:
        thread.start()
    tick = 0
    def maintenance(action):
        try:
            action()
        except sqlite3.OperationalError as exc:
            if not busy(exc):
                raise
            logging.warning("db_busy role=%s operation=maintenance", role)

    try:
        while any(thread.is_alive() for thread in threads):
            if not tick % 6:
                maintenance(lambda: leader.store.heartbeat(role, leader.instance))
            if role == "executor":
                for worker in workers:
                    maintenance(worker.watch)
            else:
                for worker in workers[1:]:
                    if isinstance(worker, AlbumWorker):
                        maintenance(worker.watch)
                if not tick % 4:
                    maintenance(leader.store.cleanup)
            tick += 1
            if closing.is_set():
                # Keep the socket watchdog active while draining for deployment.
                for thread in threads:
                    thread.join(0.25)
            else:
                closing.wait(0.5)
    finally:
        closing.set()
        for thread in threads:
            thread.join()
    if not errors.empty():
        raise errors.get()


def run_worker(role, workers):
    import fcntl
    lock = (workers[0].store.root / (role + ".lock")).open("a")
    fcntl.flock(lock.fileno(), fcntl.LOCK_EX | fcntl.LOCK_NB)
    closing = threading.Event()
    signal.signal(signal.SIGTERM, lambda *_: closing.set())
    signal.signal(signal.SIGINT, lambda *_: closing.set())
    try:
        with workers[0].store.keep_wal():
            serve_workers(role, workers, closing)
    finally:
        lock.close()


def main():
    logging.basicConfig(level=logging.INFO, format="%(levelname)s %(name)s %(message)s")
    os.umask(0o077)
    parser = argparse.ArgumentParser()
    parser.add_argument("role", choices=["init", "api", "planner", "executor", "cleanup", "status", "inline-images"])
    parser.add_argument("--root", default="/var/lib/along-travel")
    parser.add_argument("--data", default="/opt/along-travel/data")
    parser.add_argument("--media", default="https://140.83.39.23/along-travel/media")
    parser.add_argument("--cache", default="/var/cache/along-travel")
    parser.add_argument("--port", type=int, default=18783)
    parser.add_argument("--lanes", type=int, choices=(1, 2),
                        default=int(os.environ.get("ALONG_TRAVEL_LANES", "1")))
    args = parser.parse_args()
    if args.lanes not in (1, 2):
        parser.error("executor lanes must be one or two")
    key = (Path(os.environ["CREDENTIALS_DIRECTORY"]) / "seal").read_bytes().strip()
    store = Store(args.root, key)
    atlas = Atlas(args.data, args.cache, online=True, media_url=args.media)
    atlas.tools_registry = Registry()
    gateway = Gateway()
    if args.role == "init":
        store.init()
        if atlas.health()["status"] != "ready":
            raise RuntimeError("Invalid geography index")
    elif args.role == "cleanup":
        store.cleanup()
    elif args.role == "inline-images":
        store.inline_images()
    elif args.role == "status":
        with store.db() as db:
            print(dict(db.execute("SELECT state,count(*) FROM plans GROUP BY state")))
            print(dict(db.execute("SELECT state,count(*) FROM turns GROUP BY state")))
            print(dict(db.execute("SELECT role,stamp FROM beats")))
        print(atlas.health())
    elif args.role == "api":
        with store.keep_wal(), Server(Service(store, gateway, atlas), args.port) as httpd:
            httpd.serve_forever()
    else:
        workers = ([Executor(store, gateway) for _ in range(args.lanes)]
                   if args.role == "executor" else [Planner(store, atlas), AlbumWorker(store, atlas, gateway),
                                                     PreflightWorker(store, atlas)])
        run_worker(args.role, workers)


if __name__ == "__main__":
    main()

