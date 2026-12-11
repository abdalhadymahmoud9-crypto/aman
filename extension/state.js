// Pure extension logic: state, pause arithmetic, rule building, navigation
// classification. No chrome.* calls here, so tests/extension.test.js can test
// every decision directly.

import { decide, normalizeHost } from './matcher.js';

export const DEFAULT_STATE = {
  enabled: true,
  customBlocked: [],
  customAllowed: [],
  pausedUntil: 0,
};

// Page loads are decided by the service-worker guard, so the block page can
// explain itself and offer "allow this site". declarativeNetRequest handles
// subresources only; if it also took main_frame the user would get Chrome's
// blank ERR_BLOCKED_BY_CLIENT instead.
export const SUBRESOURCE_TYPES = [
  'sub_frame', 'stylesheet', 'script', 'image', 'font', 'object',
  'xmlhttprequest', 'ping', 'csp_report', 'media', 'other',
];

export const BLOCK_RULE_ID_BASE = 1;
export const ALLOW_RULE_ID_BASE = 5000;
/** Chrome guarantees 5000 dynamic rules per extension; stay under it. */
export const MAX_CUSTOM_RULES = 5000;

/** True when filtering should be enforced right now. */
export function isActive(state, now) {
  if (!state || state.enabled !== true) return false;
  const until = Number(state.pausedUntil) || 0;
  return until <= now;
}

export function pauseUntil(now, minutes) {
  return now + Math.max(0, Number(minutes) || 0) * 60_000;
}

export function remainingPauseMs(state, now) {
  const until = Number(state.pausedUntil) || 0;
  return until > now ? until - now : 0;
}

function rule(domain, id, type, priority) {
  return {
    id,
    priority,
    action: { type },
    condition: { urlFilter: '||' + domain + '^', resourceTypes: SUBRESOURCE_TYPES },
  };
}

/**
 * Dynamic rules for the user's own lists. Allow rules get a higher priority so
 * an allowed site wins over a blocked one, matching the app and the checker.
 */
export function dynamicRules(customBlocked = [], customAllowed = []) {
  const addRules = [];
  const seen = new Set();
  let n = 0;
  for (const raw of customBlocked) {
    if (n >= MAX_CUSTOM_RULES) break;
    const host = normalizeHost(raw);
    if (!host || seen.has(host)) continue;
    seen.add(host);
    addRules.push(rule(host, BLOCK_RULE_ID_BASE + n, 'block', 1));
    n++;
  }
  for (const raw of customAllowed) {
    if (n >= MAX_CUSTOM_RULES) break;
    const host = normalizeHost(raw);
    if (!host) continue;
    const existing = addRules.findIndex(r => r.condition.urlFilter === '||' + host + '^');
    if (existing >= 0) addRules.splice(existing, 1);   // allow wins: drop the block rule
    addRules.push(rule(host, ALLOW_RULE_ID_BASE + n, 'allow', 3));
    n++;
  }
  return addRules;
}

/** What to do with a navigation: block it, or leave it alone. */
export function classifyNavigation(url, lists) {
  let parsed;
  try {
    parsed = new URL(url);
  } catch (e) {
    return { block: false, reason: 'invalid', host: null, matched: null };
  }
  if (parsed.protocol !== 'http:' && parsed.protocol !== 'https:') {
    return { block: false, reason: 'not-web', host: parsed.hostname || null, matched: null };
  }
  const v = decide(parsed.hostname, lists);
  return { block: v.blocked, reason: v.reason, host: v.host, matched: v.matched };
}

/** The block page URL for one verdict, with the facts it needs to explain itself. */
export function blockPageUrl(blockPageBase, verdict) {
  const params = new URLSearchParams({
    d: verdict.host || '',
    m: verdict.matched || '',
    r: verdict.reason || '',
  });
  return blockPageBase + '?' + params.toString();
}

/** Adds one host to a list, keeping the lists mutually exclusive (allow wins). */
export function withHostAdded(state, list, rawHost) {
  const host = normalizeHost(rawHost);
  if (!host) return null;
  const blocked = (state.customBlocked || []).filter(d => d !== host);
  const allowed = (state.customAllowed || []).filter(d => d !== host);
  if (list === 'allowed') allowed.push(host);
  else blocked.push(host);
  return { customBlocked: blocked, customAllowed: allowed };
}
