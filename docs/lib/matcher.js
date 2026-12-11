// Aman blocklist matcher (v1). See shared/matcher-spec.md.
//
// This file is the single JS implementation. It is copied to extension/matcher.js
// and docs/lib/matcher.js by tools/build-shared.py; CI fails if a copy drifts.
// The Java implementation in android-source/app/src/main/java/com/aman/filter/Matcher.java
// must answer every case in shared/vectors.json the same way.

const LABEL = /^[a-z0-9_-]{1,63}$/;
const SCHEME = /^[a-z][a-z0-9+.-]*:\/\//;

/** Lowercase, punycode, strip scheme/port/path/trailing dots. null when not a hostname. */
export function normalizeHost(raw) {
  if (typeof raw !== 'string') return null;
  let h = raw.trim().toLowerCase();
  if (!h) return null;
  h = h.replace(SCHEME, '');
  h = h.split(/[/?#]/)[0];
  h = h.replace(/:(\d+)$/, '');
  h = h.replace(/\.+$/, '');
  if (!h) return null;
  if (!/^[\x00-\x7f]*$/.test(h)) {
    try {
      // The URL parser is the standard IDNA implementation in every browser and in node.
      h = new URL('http://' + h + '/').hostname.replace(/\.+$/, '');
    } catch (e) {
      return null;
    }
    if (!h || !/^[\x00-\x7f]*$/.test(h)) return null;
  }
  if (h.length > 253) return null;
  const labels = h.split('.');
  for (const label of labels) {
    if (!LABEL.test(label)) return null;
    if (label.startsWith('-') || label.endsWith('-')) return null;
  }
  return h;
}

/** Every suffix of host that has at least two labels, longest first. */
export function candidateSuffixes(host) {
  if (typeof host !== 'string' || !host) return [];
  const labels = host.split('.');
  const out = [];
  for (let i = 0; i + 1 < labels.length; i++) out.push(labels.slice(i).join('.'));
  return out;
}

function asSet(list) {
  if (list instanceof Set) return list;
  if (Array.isArray(list)) return new Set(list);
  return new Set();
}

/**
 * Decide one hostname.
 * @param {string} raw hostname as typed, navigated to, or seen in a DNS query
 * @param {{builtin?: Set<string>|string[], blocked?: Set<string>|string[], allowed?: Set<string>|string[]}} lists
 * @returns {{blocked: boolean, reason: 'allowed'|'custom'|'builtin'|'none'|'invalid', matched: string|null, host: string|null}}
 */
export function decide(raw, lists = {}) {
  const host = normalizeHost(raw);
  if (host === null) return { blocked: false, reason: 'invalid', matched: null, host: null };
  const candidates = candidateSuffixes(host);
  const allowed = asSet(lists.allowed);
  const blocked = asSet(lists.blocked);
  const builtin = asSet(lists.builtin);
  for (const c of candidates) {
    if (allowed.has(c)) return { blocked: false, reason: 'allowed', matched: c, host };
  }
  for (const c of candidates) {
    if (blocked.has(c)) return { blocked: true, reason: 'custom', matched: c, host };
  }
  for (const c of candidates) {
    if (builtin.has(c)) return { blocked: true, reason: 'builtin', matched: c, host };
  }
  return { blocked: false, reason: 'none', matched: null, host };
}

/** Loads a newline-separated domain list into a Set, dropping blanks and comments. */
export function parseDomainList(text) {
  const set = new Set();
  for (const line of String(text).split('\n')) {
    const s = line.trim();
    if (!s || s.startsWith('#')) continue;
    set.add(s.toLowerCase());
  }
  return set;
}
