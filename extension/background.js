// Aman Web Filter - service worker (MV3, ES module)
//
// Two layers, on purpose:
//
//  1. declarativeNetRequest blocks subresources (iframes, scripts, images) from
//     the built-in list. Chrome guarantees 30,000 static rules per extension, so
//     that ruleset holds the first 28,000 domains and cannot grow.
//  2. A navigation guard in this worker decides every page load against the
//     FULL list. It is what makes the extension match the app: without it the
//     extension would quietly cover 28,000 of the domains instead of all of
//     them. It also lets a blocked page explain itself and offer "allow this
//     site" instead of Chrome's blank error.
//
// No network calls of its own, no account, nothing leaves the browser.

import { decide, parseDomainList } from './matcher.js';
import {
  DEFAULT_STATE, isActive, pauseUntil, dynamicRules, classifyNavigation,
  blockPageUrl, withHostAdded,
} from './state.js';

const RULESET_ID = 'rules_1';
const BLOCK_PAGE = 'block.html';
const BUILTIN_URL = 'data/domains.txt.gz';

let builtin = null;          // Set of domains, loaded once per worker lifetime
let builtinLoading = null;

async function getState() {
  return chrome.storage.local.get(DEFAULT_STATE);
}

async function loadBuiltin() {
  if (builtin) return builtin;
  if (builtinLoading) return builtinLoading;
  builtinLoading = (async () => {
    const res = await fetch(chrome.runtime.getURL(BUILTIN_URL));
    if (!res.ok) throw new Error('built-in list missing (' + res.status + ')');
    const buf = await res.arrayBuffer();
    return parseDomainList(await gunzip(buf));
  })();
  try {
    builtin = await builtinLoading;
    return builtin;
  } finally {
    builtinLoading = null;
  }
}

async function gunzip(buf) {
  if (typeof DecompressionStream === 'function') {
    const stream = new Response(buf).body.pipeThrough(new DecompressionStream('gzip'));
    return new Response(stream).text();
  }
  return new TextDecoder().decode(buf);   // uncompressed fallback
}

async function apply() {
  const state = await getState();
  const active = isActive(state, Date.now());
  if (active) {
    await chrome.declarativeNetRequest.updateEnabledRulesets({ enableRulesetIds: [RULESET_ID] });
  } else {
    await chrome.declarativeNetRequest.updateEnabledRulesets({ disableRulesetIds: [RULESET_ID] });
  }
  const existing = await chrome.declarativeNetRequest.getDynamicRules();
  await chrome.declarativeNetRequest.updateDynamicRules({
    removeRuleIds: existing.map(r => r.id),
    addRules: active ? dynamicRules(state.customBlocked, state.customAllowed) : [],
  });
  await refreshBadge(state, active);
}

async function refreshBadge(state, active) {
  const text = active ? 'ON' : (state.enabled ? '⏸' : 'OFF');
  await chrome.action.setBadgeText({ text });
  await chrome.action.setBadgeBackgroundColor({ color: active ? '#1a7f4b' : '#8a8a8a' });
}

async function bumpBlocked() {
  const { sessionBlocked = 0, blockedTotal = 0 } = await chrome.storage.local.get({
    sessionBlocked: 0, blockedTotal: 0,
  });
  await chrome.storage.local.set({ sessionBlocked: sessionBlocked + 1, blockedTotal: blockedTotal + 1 });
}

chrome.runtime.onInstalled.addListener(() => { apply(); });
chrome.runtime.onStartup.addListener(() => { apply(); });

// Layer 2: every top-level navigation, checked against the full list.
chrome.webNavigation.onBeforeNavigate.addListener((details) => {
  return (async () => {
    if (!details || details.frameId !== 0 || details.tabId < 0) return;
    const state = await getState();
    if (!isActive(state, Date.now())) return;
    let list;
    try {
      list = await loadBuiltin();
    } catch (e) {
      return;                     // no list loaded: do nothing rather than block everything
    }
    const verdict = classifyNavigation(details.url, {
      builtin: list,
      blocked: state.customBlocked,
      allowed: state.customAllowed,
    });
    if (!verdict.block) return;
    await bumpBlocked();
    const target = blockPageUrl(chrome.runtime.getURL(BLOCK_PAGE), verdict);
    try {
      await chrome.tabs.update(details.tabId, { url: target });
    } catch (e) {
      // tab closed mid-navigation: nothing to show
    }
  })();
});

// Pause is a loan, not a switch: it ends by itself.
chrome.alarms.onAlarm.addListener((alarm) => {
  return (async () => {
    if (alarm.name !== 'aman-resume') return;
    const state = await getState();
    if (Number(state.pausedUntil) > Date.now()) {
      await chrome.alarms.create('aman-resume', { when: Number(state.pausedUntil) });
      return;
    }
    await chrome.storage.local.set({ pausedUntil: 0 });
    await apply();
  })();
});

async function setPaused(minutes) {
  const until = minutes > 0 ? pauseUntil(Date.now(), minutes) : 0;
  await chrome.storage.local.set({ pausedUntil: until, enabled: true });
  if (until > 0) await chrome.alarms.create('aman-resume', { when: until });
  else await chrome.alarms.clear('aman-resume');
  await apply();
  return until;
}

async function status() {
  const state = await getState();
  const now = Date.now();
  const counts = await chrome.storage.local.get({ sessionBlocked: 0, blockedTotal: 0 });
  let builtinSize = 0;
  let builtinError = null;
  try {
    builtinSize = (await loadBuiltin()).size;
  } catch (e) {
    builtinError = String(e && e.message ? e.message : e);
  }
  return {
    ok: true,
    enabled: state.enabled,
    active: isActive(state, now),
    pausedUntil: Number(state.pausedUntil) || 0,
    customBlocked: state.customBlocked || [],
    customAllowed: state.customAllowed || [],
    sessionBlocked: counts.sessionBlocked,
    blockedTotal: counts.blockedTotal,
    builtinSize,
    builtinError,
    version: chrome.runtime.getManifest().version,
  };
}

chrome.runtime.onMessage.addListener((msg, sender, sendResponse) => {
  (async () => {
    try {
      if (!msg || typeof msg.type !== 'string') {
        sendResponse({ ok: false, error: 'unknown message' });
        return;
      }
      if (msg.type === 'getStatus') {
        sendResponse(await status());
      } else if (msg.type === 'setEnabled') {
        await chrome.storage.local.set({ enabled: !!msg.enabled, pausedUntil: 0 });
        await chrome.alarms.clear('aman-resume');
        await apply();
        sendResponse({ ok: true, enabled: !!msg.enabled });
      } else if (msg.type === 'pause') {
        const until = await setPaused(Number(msg.minutes) || 0);
        sendResponse({ ok: true, pausedUntil: until });
      } else if (msg.type === 'resume') {
        await chrome.storage.local.set({ enabled: true, pausedUntil: 0 });
        await chrome.alarms.clear('aman-resume');
        await apply();
        sendResponse({ ok: true, pausedUntil: 0 });
      } else if (msg.type === 'addCustom') {
        const state = await getState();
        const next = withHostAdded(state, msg.list === 'allowed' ? 'allowed' : 'blocked', msg.domain);
        if (!next) {
          sendResponse({ ok: false, error: 'not a domain' });
          return;
        }
        await chrome.storage.local.set(next);
        await apply();
        sendResponse({ ok: true, ...next });
      } else if (msg.type === 'removeCustom') {
        const state = await getState();
        const key = msg.list === 'allowed' ? 'customAllowed' : 'customBlocked';
        const next = { ...state, [key]: (state[key] || []).filter(d => d !== msg.domain) };
        await chrome.storage.local.set({ [key]: next[key] });
        await apply();
        sendResponse({ ok: true, customBlocked: next.customBlocked, customAllowed: next.customAllowed });
      } else if (msg.type === 'checkDomain') {
        let list;
        try {
          list = await loadBuiltin();
        } catch (e) {
          sendResponse({ ok: false, error: 'built-in list missing' });
          return;
        }
        const state = await getState();
        const verdict = decide(msg.host, {
          builtin: list, blocked: state.customBlocked, allowed: state.customAllowed,
        });
        sendResponse({ ok: true, ...verdict });
      } else if (msg.type === 'resetStats') {
        await chrome.storage.local.set({ sessionBlocked: 0, blockedTotal: 0 });
        sendResponse({ ok: true });
      } else if (msg.type === 'exportLists') {
        const state = await getState();
        sendResponse({ ok: true, customBlocked: state.customBlocked, customAllowed: state.customAllowed });
      } else if (msg.type === 'importLists') {
        const clean = (arr) => (Array.isArray(arr) ? arr.filter(d => typeof d === 'string').slice(0, 5000) : []);
        await chrome.storage.local.set({
          customBlocked: clean(msg.customBlocked),
          customAllowed: clean(msg.customAllowed),
        });
        await apply();
        sendResponse({ ok: true });
      } else {
        sendResponse({ ok: false, error: 'unknown message' });
      }
    } catch (e) {
      sendResponse({ ok: false, error: String(e && e.message ? e.message : e) });
    }
  })();
  return true;   // keep the channel open for the async reply
});
