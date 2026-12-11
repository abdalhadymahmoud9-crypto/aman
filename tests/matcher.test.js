// Conformance suite: the JS matcher against shared/vectors.json.
// The Java side runs the same vectors in MatcherVectorsTest.java.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

import { normalizeHost, candidateSuffixes, decide, parseDomainList } from '../shared/matcher.js';

const here = path.dirname(fileURLToPath(import.meta.url));
const vectors = JSON.parse(fs.readFileSync(path.join(here, '..', 'shared', 'vectors.json'), 'utf8'));

test('normalizeHost matches every vector', () => {
  for (const c of vectors.normalize) {
    assert.equal(normalizeHost(c.input), c.expect, `normalize: ${c.name}`);
  }
});

test('candidateSuffixes matches every vector', () => {
  for (const c of vectors.suffixes) {
    assert.deepEqual(candidateSuffixes(c.host), c.expect, `suffixes: ${c.host}`);
  }
});

test('decide matches every vector', () => {
  for (const c of vectors.decide) {
    const got = decide(c.host, {
      builtin: c.builtin || [],
      blocked: c.blocked || [],
      allowed: c.allowed || [],
    });
    assert.equal(got.blocked, c.expect.blocked, `blocked: ${c.name}`);
    assert.equal(got.reason, c.expect.reason, `reason: ${c.name}`);
    assert.equal(got.matched, c.expect.matched, `matched: ${c.name}`);
  }
});

test('decide accepts Sets as well as arrays', () => {
  const got = decide('a.example.com', {
    builtin: new Set(['example.com']),
    blocked: new Set(),
    allowed: new Set(),
  });
  assert.equal(got.blocked, true);
  assert.equal(got.matched, 'example.com');
});

test('decide tolerates missing lists', () => {
  assert.equal(decide('example.com').blocked, false);
  assert.equal(decide('example.com', {}).reason, 'none');
});

test('parseDomainList drops blanks and comments, lowercases the rest', () => {
  const set = parseDomainList('Example.com\n\n# a comment\nfoo.test\r\n');
  assert.deepEqual([...set].sort(), ['example.com', 'foo.test']);
});

test('a real blocklist shape: 100k entries decide in linear time', () => {
  const big = new Set();
  for (let i = 0; i < 100000; i++) big.add(`d${i}.example`);
  const started = process.hrtime.bigint();
  for (let i = 0; i < 200; i++) decide(`sub.d${i * 7}.example`, { builtin: big });
  const ms = Number(process.hrtime.bigint() - started) / 1e6;
  assert.ok(ms < 2000, `200 lookups took ${ms.toFixed(0)}ms`);
});
