"""Optional single-process launcher for the European PBF stages.

Windows pyosmium may open a sparse binary file in text mode and remove a
real trailing 0x1a byte. Temporarily select binary mode for this build CLI.
No format conversion, machine configuration or metadata workaround is used.
"""
from __future__ import annotations

from contextlib import contextmanager
import os
import runpy
import sys

from .europe import EUROPE


@contextmanager
def binary_files():
    if os.name != "nt":
        yield
        return
    import ctypes
    crt = ctypes.CDLL("ucrtbase.dll")
    original = ctypes.c_int()
    if crt._get_fmode(ctypes.byref(original)) != 0 or crt._set_fmode(os.O_BINARY) != 0:
        raise OSError("Cannot select binary I/O for pyosmium")
    try:
        yield
    finally:
        crt._set_fmode(original.value)


def main():
    if len(sys.argv) < 3 or not any(s in EUROPE for s in sys.argv[2:]):
        raise SystemExit("Specify a European regional stage and its normal arguments")
    stage = sys.argv.pop(1)
    if stage not in {"regional", "survey", "build_roads", "eu_access"}:
        raise SystemExit("Unsupported European stage")
    with binary_files():
        runpy.run_module("atlas."+stage, run_name="__main__")


if __name__ == "__main__":
    main()

