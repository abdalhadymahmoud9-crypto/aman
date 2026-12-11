#!/usr/bin/env python3
"""Fail if a committed generated asset no longer matches tools/assets-manifest.json.

The assets are generated once and committed so a build needs no network. That
only stays true if nobody hand-edits them, and if the manifest is regenerated
whenever the list changes. This is the CI check for both.
"""
import hashlib
import json
import os
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))


def sha256(path):
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for block in iter(lambda: f.read(1 << 16), b""):
            h.update(block)
    return h.hexdigest()


def main():
    manifest_path = os.path.join(ROOT, "tools/assets-manifest.json")
    with open(manifest_path, encoding="utf-8") as f:
        manifest = json.load(f)
    problems = []
    for rel, info in sorted(manifest["files"].items()):
        path = os.path.join(ROOT, rel)
        if not os.path.isfile(path):
            problems.append("%s is missing" % rel)
            continue
        size = os.path.getsize(path)
        if size != info["bytes"]:
            problems.append("%s is %d bytes, manifest says %d" % (rel, size, info["bytes"]))
        if sha256(path) != info["sha256"]:
            problems.append("%s does not match its manifest hash" % rel)
    shared = os.path.join(ROOT, "shared/matcher.js")
    with open(shared, "rb") as f:
        canonical = f.read()
    for copy in ("extension/matcher.js", "docs/lib/matcher.js"):
        path = os.path.join(ROOT, copy)
        if not os.path.isfile(path):
            problems.append("%s is missing (copy of shared/matcher.js)" % copy)
        elif open(path, "rb").read() != canonical:
            problems.append("%s drifted from shared/matcher.js" % copy)

    if problems:
        print("generated assets are out of date:")
        for p in problems:
            print("  - " + p)
        print("run: sh tools/fetch-blocklist.sh && python3 tools/generate-assets.py")
        return 1
    print("generated assets match the manifest (%d files, %d domains), matcher copies in sync"
          % (len(manifest["files"]), manifest["domains"]))
    return 0


if __name__ == "__main__":
    sys.exit(main())
