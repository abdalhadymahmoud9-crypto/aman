# Blocklist matcher spec (v1)

One rule set, three consumers: the Android app (Java), the Chrome extension (JS),
and the public "is this domain blocked?" checker on the docs site (JS). The two
implementations must agree on every case in `shared/vectors.json`; both test
suites read that file, so a change to the semantics has to be made in three
places and cannot land without the vectors agreeing.

## 1. Normalizing a hostname

Input may be a bare host, or something a person pasted: `https://WWW.Example.COM:8443/a?b=1`.

1. Trim whitespace (including tabs and newlines).
2. Drop a leading scheme (`http://`, `chrome-extension://`, ...).
3. Cut at the first `/`, `?` or `#`.
4. Drop a trailing `:port`.
5. Drop trailing dots (`example.com.` is the same name as `example.com`).
6. Lowercase.
7. If the name is not ASCII, convert to an A-label (punycode) form.
8. Validate: 1 to 253 characters, every label 1 to 63 characters, labels built
   from `a-z 0-9 - _`, and no label starting or ending with `-`. A label may
   start with `_`: real DNS queries contain them (`_dmarc.example.com`) and a
   filter that dropped those would silently stop matching the parent domain.

Invalid input normalizes to `null` and is never blocked.

Wildcards are not part of the format. `*.example.com` is invalid; the list holds
`example.com`, and suffix matching already covers every subdomain.

## 2. Deciding

Lists are compared as **suffixes**, on label boundaries:

```
host: a.b.example.com
candidates: a.b.example.com, b.example.com, example.com
```

A single-label candidate (`com`) is never matched: a block entry for a bare TLD
would take the whole internet down, and an allow entry for one would switch the
filter off. Entries without a dot are therefore ignored by both implementations.

Order of precedence, first hit wins:

1. **allowed** list -> not blocked, `reason: "allowed"`
2. **blocked** list (the user's own) -> blocked, `reason: "custom"`
3. **builtin** list (the shipped domain list) -> blocked, `reason: "builtin"`
4. no hit -> not blocked, `reason: "none"`

Allow wins at any level: allowing `example.com` unblocks `a.example.com`, and
allowing `safe.example.com` unblocks only that one host while the rest of
`example.com` stays blocked.

`matched` reports the list entry that decided the case, which is what the block
page and the checker show the user.

## 3. Where the lists come from

`tools/generate-assets.py` parses the StevenBlack `porn` hosts file, collapses
subdomains covered by a parent entry, drops invalid names and single-label
entries, and writes:

| output | consumer |
| --- | --- |
| `android-source/app/src/main/assets/blocklist.txt.gz` | Android asset |
| `extension/rules/rules_1.json` | Chrome static ruleset |
| `docs/data/domains.txt.gz` | docs checker |

The three files are generated from the same normalized list, so the app, the
extension and the checker agree on what is in it.
