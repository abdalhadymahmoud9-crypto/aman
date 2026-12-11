# أمان (Aman)

فلتر مواقع تطوعي، لموبايلي ومتصفحي أنا. مش قفل: بتشغّله وتوقفه وقت ما تحب، وبتشيله وقت ما تحب.

A voluntary content filter for the whole phone (Android) and for Chrome. It is a
personal tool, not a lock: you start it, you pause it, you remove it whenever you
want, and it never argues with you.

- `android-source/` — Android app. A local VPN slot used only to see the phone's
  DNS questions; no VPN server, no traffic leaves the phone except ordinary DNS.
- `extension/` — Chrome extension (MV3). Same list, plus a block page that says
  why a site was blocked and offers to allow it.
- `docs/` — the install page and a "is this domain blocked?" checker that runs
  the real matcher on the real list.
- `shared/` — the matcher spec, the two implementations and the conformance
  vectors that keep them honest.

## What it actually does

- ~94,000 adult-content domains from [StevenBlack/hosts](https://github.com/StevenBlack/hosts)
  (MIT, see `ATTRIBUTION.md`), plus your own blocked and allowed lists.
  **Allow always wins.**
- Android: blocked names get `NXDOMAIN`, everything else is forwarded to
  `1.1.1.1`, falling back to `9.9.9.9` when that does not answer. IPv4 and IPv6.
- Chrome: page loads are decided by the extension itself, so a blocked page can
  explain itself and let you allow the site on the spot; subresources (iframes,
  scripts, images) are blocked by `declarativeNetRequest`.
- No account, no logs, no analytics, no network calls of its own. The "blocked
  this session" list lives in memory and is cleared when the filter stops.

## What it does NOT do

- It is not a lock. You can pause or uninstall it at any time.
- It cannot block everything. DNS filtering is bypassed by DNS-over-HTTPS inside
  a browser, by visiting a site by IP address, or by another VPN.
- The Chrome extension covers Chrome only, not other browsers or other apps.
- Android builds are compile-checked and unit tested, but not yet validated on a
  physical device by the author.

## How the matching works

One spec, `shared/matcher-spec.md`, two implementations: `Matcher.java` (app) and
`shared/matcher.js` (extension + docs checker). Suffix matching on label
boundaries, allow wins at any level, punycode and trailing dots normalized, and
single-label entries ignored so a stray `com` cannot take the whole internet
down.

Both test suites read the same `shared/vectors.json`, so the two implementations
cannot drift apart without a red build on one side.

## Tests

```sh
node --test tests/*.test.js                      # 21 tests: matcher, extension worker
cd android-source && gradle testDebugUnitTest    # 39 tests: matcher, DNS packets, streak, ring
```

What the Java tests cover, beyond the vectors: IPv4 and IPv6 packet parsing,
NXDOMAIN and SERVFAIL replies (including the IPv6 UDP checksum, which is
mandatory and easy to get wrong), upstream reply id matching, the TCP reset for
DNS over TCP, and forwarding against a local UDP server instead of the internet,
so the suite passes with the network unplugged.

CI (`.github/workflows/ci.yml`) runs both suites on every push, and fails if a
committed generated asset no longer matches `tools/assets-manifest.json`.

## Generated assets (committed on purpose)

The domain lists and the Chrome ruleset are generated once and committed, so a
build needs no network:

```sh
sh tools/fetch-blocklist.sh        # downloads the upstream hosts file
python3 tools/generate-assets.py   # writes the three list files + the ruleset + manifest
python3 tools/generate-icons.py    # writes the icons (not committed; the build makes them)
python3 tools/verify-assets.py     # CI check: assets match the manifest
```

`tools/generate-assets.py` collapses subdomains already covered by a parent,
drops names the matcher cannot use, and writes the same list three ways: the
Android asset, the extension's full list for the navigation guard, and the docs
checker's copy.

Chrome guarantees 30,000 static `declarativeNetRequest` rules per extension, so
the ruleset covers ~13,700 domains for subresources and the service worker
covers the **full** list for page loads. That split is deliberate: it is what
makes the extension match the app instead of quietly covering a third of the
list.

## Build

```sh
# Android (needs JDK 17 + Android SDK 34)
cd android-source && gradle assembleDebug     # app/build/outputs/apk/debug/app-debug.apk

# Chrome: chrome://extensions -> Developer mode -> Load unpacked -> extension/
```

Releases (`v1.2`, `v1.1`, ...) carry `aman.apk` and `aman-extension.zip`, built by
`.github/workflows/build-apk.yml`.

## Layout

```
android-source/app/src/main/java/com/aman/filter/
  FilterVpnService.java   tunnel, worker pool, counters, notification
  DnsFilter.java          IPv4/IPv6 UDP DNS, NXDOMAIN, SERVFAIL, TCP reset
  Matcher.java            the matcher (pure Java, no Android imports)
  Blocklist.java          loads the asset + the user's lists
  RecentBlocks.java       in-memory ring of what was just blocked
  Stats.java, Streak.java honest counters and "is it really running?"
  MainActivity.java, ListsActivity.java, BootReceiver.java
extension/
  background.js           navigation guard, pause alarms, message API
  state.js                pause arithmetic, rule building, navigation verdicts
  matcher.js              copy of shared/matcher.js (CI checks it matches)
  block.html/js           the block page
  popup.html/js           status, pause, numbers
  options.html/js         your lists, the checker, JSON export/import
shared/                   spec, matcher.js, vectors.json
tests/                    node:test suites + the chrome mock
tools/                    fetch, generate, verify, icons
docs/                     install page + domain checker (GitHub Pages)
```

## License

MIT (`LICENSE`). The built-in list keeps its own MIT license from
StevenBlack/hosts (`ATTRIBUTION.md`).
