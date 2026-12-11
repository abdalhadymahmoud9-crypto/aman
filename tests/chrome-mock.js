// A chrome.* mock just big enough to run extension/background.js for real:
// listeners are captured, so tests call the same callbacks the browser would.
import { DEFAULT_STATE } from '../extension/state.js';

export function makeChrome() {
  const store = { ...DEFAULT_STATE, sessionBlocked: 0, blockedTotal: 0 };
  const enabledRulesets = new Set(['rules_1']);
  let dynamicRules = [];
  const updates = [];
  const alarms = new Map();
  const listeners = {};
  let fakeNow = Date.now();
  Date.now = () => fakeNow;

  const chrome = {
    runtime: {
      getURL: (p) => 'chrome-extension://test-id/' + p,
      getManifest: () => ({ version: '1.2.0' }),
      onInstalled: { addListener: (fn) => { listeners.installed = fn; } },
      onStartup: { addListener: (fn) => { listeners.startup = fn; } },
      onMessage: { addListener: (fn) => { listeners.message = fn; } },
      openOptionsPage: () => {},
    },
    storage: {
      local: {
        get: async (defaults) => {
          const out = {};
          for (const k of Object.keys(defaults || {})) {
            out[k] = k in store ? store[k] : defaults[k];
          }
          return out;
        },
        set: async (obj) => { Object.assign(store, obj); },
      },
    },
    declarativeNetRequest: {
      getDynamicRules: async () => dynamicRules.slice(),
      updateDynamicRules: async ({ removeRuleIds = [], addRules = [] } = {}) => {
        dynamicRules = dynamicRules.filter(r => !removeRuleIds.includes(r.id)).concat(addRules);
      },
      updateEnabledRulesets: async ({ enableRulesetIds = [], disableRulesetIds = [] } = {}) => {
        for (const id of enableRulesetIds) enabledRulesets.add(id);
        for (const id of disableRulesetIds) enabledRulesets.delete(id);
      },
    },
    webNavigation: {
      onBeforeNavigate: { addListener: (fn) => { listeners.beforeNavigate = fn; } },
    },
    alarms: {
      create: async (name, opts) => { alarms.set(name, opts); },
      clear: async (name) => alarms.delete(name),
      onAlarm: { addListener: (fn) => { listeners.alarm = fn; } },
    },
    tabs: {
      update: async (tabId, props) => { updates.push({ tabId, ...props }); },
    },
    action: {
      setBadgeText: async () => {},
      setBadgeBackgroundColor: async () => {},
    },
  };

  return {
    chrome,
    listeners,
    updates,
    alarms,
    storage: store,
    get dynamicRules() { return dynamicRules; },
    get enabledRulesets() { return enabledRulesets; },
    advance(ms) { fakeNow += ms; },
    now() { return fakeNow; },
  };
}
