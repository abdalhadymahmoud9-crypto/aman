// Integration tests for the service worker: it is imported as a real ES module
// against a mock chrome API, so the listeners it registers are the ones the
// browser would call.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { gzipSync } from 'node:zlib';

import { makeChrome } from './chrome-mock.js';

const DOMAINS = ['blocked.example', 'other.example', 'family.example'];

/** Installs a fresh mock on globalThis.chrome and imports the worker fresh. */
async function loadWorker(overrides = {}) {
  const mock = makeChrome(overrides);
  globalThis.chrome = mock.chrome;
  // The worker fetches its list from an extension URL; serve it from memory.
  globalThis.fetch = async () => new Response(gzipSync(Buffer.from(DOMAINS.join('\n') + '\n')));
  const url = new URL('../extension/background.js', import.meta.url);
  url.search = 'v=' + Math.random();          // bypass the module cache between tests
  const mod = await import(url.href);
  return { mock, mod };
}

function send(mock, msg) {
  return new Promise((resolve) => {
    const keep = mock.listeners.message(msg, {}, resolve);
    assert.equal(keep, true, 'the worker must keep the channel open for an async reply');
  });
}

test('status reports the real list size and a clean default state', async () => {
  const { mock } = await loadWorker();
  const r = await send(mock, { type: 'getStatus' });
  assert.equal(r.ok, true);
  assert.equal(r.enabled, true);
  assert.equal(r.active, true);
  assert.equal(r.builtinSize, DOMAINS.length);
  assert.deepEqual(r.customBlocked, []);
  assert.deepEqual(r.customAllowed, []);
});

test('a blocked navigation is redirected to the block page, once, with the reason', async () => {
  const { mock } = await loadWorker();
  await mock.listeners.beforeNavigate({ frameId: 0, tabId: 7, url: 'https://sub.blocked.example/x?y=1' });
  assert.equal(mock.updates.length, 1);
  const target = mock.updates[0].url;
  assert.ok(target.startsWith('chrome-extension://test-id/block.html?'), target);
  assert.match(target, /d=sub\.blocked\.example/);
  assert.match(target, /m=blocked\.example/);
  assert.match(target, /r=builtin/);
  assert.equal(mock.storage.sessionBlocked, 1);
});

test('an allowed site is not redirected even when the list has it', async () => {
  const { mock } = await loadWorker();
  await mock.chrome.storage.local.set({ customAllowed: ['blocked.example'] });
  await mock.listeners.beforeNavigate({ frameId: 0, tabId: 7, url: 'https://blocked.example/' });
  assert.equal(mock.updates.length, 0);
});

test('subframes and non-web URLs are left alone', async () => {
  const { mock } = await loadWorker();
  await mock.listeners.beforeNavigate({ frameId: 3, tabId: 7, url: 'https://blocked.example/' });
  await mock.listeners.beforeNavigate({ frameId: 0, tabId: 7, url: 'chrome://settings' });
  await mock.listeners.beforeNavigate({ frameId: 0, tabId: 7, url: 'about:blank' });
  await mock.listeners.beforeNavigate({ frameId: 0, tabId: 7, url: 'file:///etc/hosts' });
  assert.equal(mock.updates.length, 0);
});

test('nothing is blocked while the filter is paused, and pause expires by itself', async () => {
  const { mock } = await loadWorker();
  await send(mock, { type: 'pause', minutes: 15 });
  await mock.listeners.beforeNavigate({ frameId: 0, tabId: 7, url: 'https://blocked.example/' });
  assert.equal(mock.updates.length, 0);
  assert.equal(mock.enabledRulesets.size, 0, 'the static ruleset must be off while paused');
  assert.ok(mock.alarms.has('aman-resume'));

  // Time passes: the alarm fires after the pause window.
  mock.advance(16 * 60_000);
  await mock.listeners.alarm({ name: 'aman-resume' });
  const r = await send(mock, { type: 'getStatus' });
  assert.equal(r.active, true);
  await mock.listeners.beforeNavigate({ frameId: 0, tabId: 7, url: 'https://blocked.example/' });
  assert.equal(mock.updates.length, 1);
});

test('the alarm re-arms if it fires early', async () => {
  const { mock } = await loadWorker();
  await send(mock, { type: 'pause', minutes: 30 });
  mock.alarms.delete('aman-resume');
  await mock.listeners.alarm({ name: 'aman-resume' });
  assert.ok(mock.alarms.has('aman-resume'), 'an early alarm must be re-armed, not end the pause');
  const r = await send(mock, { type: 'getStatus' });
  assert.equal(r.active, false);
});

test('adding to a list moves the host off the other list and rebuilds rules', async () => {
  const { mock } = await loadWorker();
  let r = await send(mock, { type: 'addCustom', list: 'blocked', domain: 'example.com' });
  assert.equal(r.ok, true);
  assert.deepEqual(r.customBlocked, ['example.com']);
  assert.equal(mock.dynamicRules.length, 1);
  assert.equal(mock.dynamicRules[0].action.type, 'block');

  r = await send(mock, { type: 'addCustom', list: 'allowed', domain: 'https://www.Example.com/path' });
  assert.equal(r.ok, true);
  assert.deepEqual(r.customAllowed, ['www.example.com']);
  assert.deepEqual(r.customBlocked, ['example.com'], 'a different host stays on its own list');
  const allowRule = mock.dynamicRules.find(x => x.action.type === 'allow');
  assert.ok(allowRule, 'an allow rule must exist');
  assert.equal(allowRule.priority, 3);
  assert.equal(allowRule.condition.urlFilter, '||www.example.com^');
  assert.ok(!allowRule.condition.resourceTypes.includes('main_frame'),
    'page loads are left to the guard so the block page can explain itself');
});

test('a bad domain is refused instead of stored', async () => {
  const { mock } = await loadWorker();
  const r = await send(mock, { type: 'addCustom', list: 'blocked', domain: 'not a domain' });
  assert.equal(r.ok, false);
  assert.deepEqual(mock.storage.customBlocked, []);
});

test('removing a custom entry updates storage and rules', async () => {
  const { mock } = await loadWorker();
  await send(mock, { type: 'addCustom', list: 'blocked', domain: 'example.com' });
  const r = await send(mock, { type: 'removeCustom', list: 'blocked', domain: 'example.com' });
  assert.equal(r.ok, true);
  assert.deepEqual(r.customBlocked, []);
  assert.equal(mock.dynamicRules.length, 0);
});

test('checkDomain uses the same matcher as the app', async () => {
  const { mock } = await loadWorker();
  let r = await send(mock, { type: 'checkDomain', host: 'deep.blocked.example' });
  assert.equal(r.blocked, true);
  assert.equal(r.reason, 'builtin');
  assert.equal(r.matched, 'blocked.example');

  r = await send(mock, { type: 'checkDomain', host: 'clean.example' });
  assert.equal(r.blocked, false);

  r = await send(mock, { type: 'checkDomain', host: 'not a domain' });
  assert.equal(r.reason, 'invalid');
});

test('turning the filter off disables the ruleset and clears dynamic rules', async () => {
  const { mock } = await loadWorker();
  await send(mock, { type: 'addCustom', list: 'blocked', domain: 'example.com' });
  await send(mock, { type: 'setEnabled', enabled: false });
  assert.equal(mock.enabledRulesets.size, 0);
  assert.equal(mock.dynamicRules.length, 0);
  const r = await send(mock, { type: 'getStatus' });
  assert.equal(r.active, false);
  assert.equal(r.enabled, false);
});

test('export and import round-trip the lists', async () => {
  const { mock } = await loadWorker();
  await send(mock, { type: 'addCustom', list: 'blocked', domain: 'a.example' });
  const exported = await send(mock, { type: 'exportLists' });
  assert.deepEqual(exported.customBlocked, ['a.example']);
  await send(mock, { type: 'importLists', customBlocked: ['b.example'], customAllowed: ['c.example'] });
  const r = await send(mock, { type: 'getStatus' });
  assert.deepEqual(r.customBlocked, ['b.example']);
  assert.deepEqual(r.customAllowed, ['c.example']);
});

test('a missing list does not block the whole web', async () => {
  const mock = makeChrome();
  globalThis.chrome = mock.chrome;
  globalThis.fetch = async () => new Response('not found', { status: 404 });
  const url = new URL('../extension/background.js', import.meta.url);
  url.search = 'v=' + Math.random();
  await import(url.href);
  await mock.listeners.beforeNavigate({ frameId: 0, tabId: 7, url: 'https://blocked.example/' });
  assert.equal(mock.updates.length, 0, 'no list means no blocking, not blocking everything');
  const r = await send(mock, { type: 'getStatus' });
  assert.ok(r.builtinError, 'the status must say the list is missing');
});

test('an unknown message gets an error instead of silence', async () => {
  const { mock } = await loadWorker();
  const r = await send(mock, { type: 'nonsense' });
  assert.equal(r.ok, false);
  assert.equal(r.error, 'unknown message');
});
