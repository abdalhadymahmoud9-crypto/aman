#!/usr/bin/env python3
"""Build every generated asset from the upstream hosts file.

    sh tools/fetch-blocklist.sh          # writes porn-hosts.txt
    python3 tools/generate-assets.py     # writes everything below
    python3 tools/generate-icons.py      # icons (unchanged, separate)

Outputs (all committed, so a build needs no network):
    android-source/app/src/main/assets/blocklist.txt.gz   the app's list
    extension/data/domains.txt.gz                         the extension's full list
    extension/rules/rules_1.json                          Chrome subresource rules
    docs/data/domains.txt.gz                              the docs checker's list
    tools/assets-manifest.json                            counts + sha256 of each

Why the same list is written three times: the app, the extension and the public
checker must agree on what is blocked, and each one needs a different shape.
`tools/verify-assets.py` fails CI if these files drift from the manifest.
"""
import gzip
import hashlib
import json
import os
import re
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))

# Chrome guarantees 30,000 static rules per extension. Page loads are handled by
# the service worker (which has the full list), so this ruleset only covers
# subresources and is capped by size as well as by count.
RULE_COUNT_CAP = 28000
RULE_BYTES_CAP = 3 * 1024 * 1024
SUBRESOURCE_TYPES = [
    "sub_frame", "stylesheet", "script", "image", "font", "object",
    "xmlhttprequest", "ping", "csp_report", "media", "other",
]
LABEL = re.compile(r"^[a-z0-9_-]{1,63}$")


def read_hosts(path):
    if not os.path.isfile(path):
        sys.exit("missing %s - run tools/fetch-blocklist.sh first" % path)
    out = []
    with open(path, encoding="utf-8", errors="replace") as f:
        for line in f:
            if not line.startswith("0.0.0.0 "):
                continue
            parts = line.split()
            if len(parts) < 2:
                continue
            d = parts[1].strip().lower().rstrip(".")
            if d and not d.startswith("0.0.0.0"):
                out.append(d)
    return sorted(set(out))


def collapse(domains):
    """Drop a domain when a parent suffix is already in the set."""
    present = set(domains)
    keep = []
    for d in domains:
        parts = d.split(".")
        if any(".".join(parts[i:]) in present for i in range(1, len(parts))):
            continue
        keep.append(d)
    return keep


def clean(domains):
    """Keep only names the matcher can use: at least two labels, valid labels."""
    out = []
    for d in domains:
        labels = d.split(".")
        if len(labels) < 2:
            continue                      # a bare TLD would block the whole internet
        if not all(LABEL.match(p) for p in labels):
            continue
        if len(d) > 253:
            continue
        out.append(d)
    return out


def write_gz(path, text):
    os.makedirs(os.path.dirname(path), exist_ok=True)
    with open(path, "wb") as raw:
        with gzip.GzipFile(fileobj=raw, mode="wb", mtime=0) as gz:   # reproducible bytes
            gz.write(text.encode("utf-8"))


def write_rules(path, domains):
    os.makedirs(os.path.dirname(path), exist_ok=True)
    chunk = []
    size = 0
    for i, d in enumerate(domains[:RULE_COUNT_CAP]):
        rule = json.dumps({
            "id": i + 1,
            "priority": 1,
            "action": {"type": "block"},
            "condition": {"urlFilter": "||" + d + "^", "resourceTypes": SUBRESOURCE_TYPES},
        }, separators=(",", ":"))
        if size + len(rule) + 2 > RULE_BYTES_CAP:
            break
        chunk.append(rule)
        size += len(rule) + 2
    with open(path, "w", encoding="utf-8") as f:
        f.write("[" + ",".join(chunk) + "]\n")
    return len(chunk)


def sha256(path):
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for block in iter(lambda: f.read(1 << 16), b""):
            h.update(block)
    return h.hexdigest()


def main():
    hosts = os.path.join(ROOT, "porn-hosts.txt")
    all_domains = read_hosts(hosts)
    domains = clean(collapse(all_domains))
    print("hosts=%d collapsed+clean=%d" % (len(all_domains), len(domains)))
    if len(domains) < 10000:
        sys.exit("refusing to write an asset set from %d domains" % len(domains))

    text = "\n".join(domains) + "\n"
    android = os.path.join(ROOT, "android-source/app/src/main/assets/blocklist.txt.gz")
    ext_data = os.path.join(ROOT, "extension/data/domains.txt.gz")
    docs_data = os.path.join(ROOT, "docs/data/domains.txt.gz")
    rules = os.path.join(ROOT, "extension/rules/rules_1.json")
    for path in (android, ext_data, docs_data):
        write_gz(path, text)
    rule_count = write_rules(rules, domains)

    manifest = {
        "source": "https://github.com/StevenBlack/hosts (alternates/porn/hosts)",
        "domains": len(domains),
        "subresource_rules": rule_count,
        "files": {},
    }
    for path in (android, ext_data, docs_data, rules):
        rel = os.path.relpath(path, ROOT)
        manifest["files"][rel] = {"bytes": os.path.getsize(path), "sha256": sha256(path)}
    with open(os.path.join(ROOT, "tools/assets-manifest.json"), "w", encoding="utf-8") as f:
        json.dump(manifest, f, indent=2, sort_keys=True)
        f.write("\n")
    for rel, info in sorted(manifest["files"].items()):
        print("%-52s %8d bytes" % (rel, info["bytes"]))
    print("rules in rules_1.json: %d" % rule_count)


if __name__ == "__main__":
    main()
