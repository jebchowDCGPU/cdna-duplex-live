"""Local, dependency-free Python sandbox bootstrap for Omni Live.

The Android service controls process lifetime and transport. This module applies
small convenience/policy limits; it is not a defense against hostile native code.
"""
import base64
import bisect
import collections
import contextlib
import datetime
import decimal
import fractions
import functools
import hashlib
import heapq
import io
import itertools
import json
import math
import operator
import random
import re
import statistics
import string
import textwrap
import time
import traceback

_MODULES = {
    "base64": base64,
    "bisect": bisect,
    "collections": collections,
    "datetime": datetime,
    "decimal": decimal,
    "fractions": fractions,
    "functools": functools,
    "hashlib": hashlib,
    "heapq": heapq,
    "io": io,
    "itertools": itertools,
    "json": json,
    "math": math,
    "operator": operator,
    "random": random,
    "re": re,
    "statistics": statistics,
    "string": string,
    "textwrap": textwrap,
    "time": time,
}

# Networking, shell access and arbitrary native loading are intentionally not
# offered by the basic sandbox API. Names are rejected at their package root.
_BLOCKED = {
    "os", "sys", "subprocess", "ctypes", "multiprocessing", "threading",
    "concurrent", "importlib", "pathlib", "shutil", "socket", "ssl", "http",
    "urllib", "requests", "ftplib", "socketserver", "webbrowser", "asyncio",
}


def _policy_import(name, globals=None, locals=None, fromlist=(), level=0):
    root = str(name).split(".", 1)[0]
    if root in _BLOCKED:
        raise ImportError("module is outside the basic sandbox library: " + root)
    if root in _MODULES:
        return _MODULES[root]
    return _ORIGINAL_IMPORT(name, globals, locals, fromlist, level)


_ORIGINAL_IMPORT = __builtins__["__import__"]


def _bounded_text(value, limit=12_000):
    value = str(value)
    if len(value) > limit:
        return value[:limit] + "\n...[truncated by Python sandbox]"
    return value


def _safe_dumps(value):
    return json.dumps(value, ensure_ascii=False, separators=(",", ":"), allow_nan=False)


def _safe_loads(text):
    value = str(text)
    if len(value) > 65_536:
        raise ValueError("JSON input exceeds 64 KiB")
    return json.loads(value)


def _sha256(text):
    return hashlib.sha256(str(text).encode("utf-8")).hexdigest()


def _now():
    return datetime.datetime.now(datetime.timezone.utc).isoformat()


def _filename(value):
    name = str(value)
    if not name or name in (".", "..") or "/" in name or "\\" in name or "\x00" in name:
        raise ValueError("only a simple filename inside the sandbox workspace is allowed")
    if len(name) > 96:
        raise ValueError("filename is too long")
    return name


def _read_text(name):
    with open(_filename(name), "r", encoding="utf-8") as stream:
        return stream.read(32_768)


def _write_text(name, content):
    text = str(content)
    if len(text.encode("utf-8")) > 16_384:
        raise ValueError("sandbox file output exceeds 16 KiB")
    with open(_filename(name), "w", encoding="utf-8") as stream:
        stream.write(text)


def execute(source):
    started = time.monotonic()
    stdout = io.StringIO()
    stderr = io.StringIO()
    require_source = str(source)
    if len(require_source.encode("utf-8")) > 65_536:
        raise ValueError("script exceeds 64 KiB")

    if not require_source.strip():
        raise ValueError("script must not be empty")

    builtins = dict(__builtins__)
    builtins["__import__"] = _policy_import
    sandbox = {
        "dumps": _safe_dumps,
        "loads": _safe_loads,
        "sha256": _sha256,
        "now": _now,
        "read_text": _read_text,
        "write_text": _write_text,
    }
    try:
        resource = _ORIGINAL_IMPORT("resource")
        # CPU time backs the outer Android service's wall-clock kill deadline.
        resource.setrlimit(resource.RLIMIT_CPU, (6, 6))
        resource.setrlimit(resource.RLIMIT_FSIZE, (65_536, 65_536))
        resource.setrlimit(resource.RLIMIT_CORE, (0, 0))
    except Exception:
        # Some Android CPython builds do not expose all these resource controls.
        # The isolated service watchdog remains the primary timeout guard.
        pass

    result = {
        "ok": True,
        "sandbox": "isolated-cpython/3.10",
        "library": sorted(_MODULES),
        "stdout": "",
        "stderr": "",
        "duration_ms": 0,
    }
    environment = {
        "__builtins__": builtins,
        "__name__": "__main__",
        "sandbox": sandbox,
        "json": json,
        "now": _now,
        "sha256": _sha256,
    }
    environment.update(_MODULES)
    try:
        with contextlib.redirect_stdout(stdout), contextlib.redirect_stderr(stderr):
            exec(require_source, environment, environment)
    except BaseException as error:
        result["ok"] = False
        result["error_type"] = type(error).__name__
        result["error"] = str(error)[:2_000]
        result["traceback"] = _bounded_text(traceback.format_exc(), 3_000)
    result["stdout"] = _bounded_text(stdout.getvalue())
    result["stderr"] = _bounded_text(stderr.getvalue())
    result["duration_ms"] = round((time.monotonic() - started) * 1000, 3)
    return _safe_dumps(result)
