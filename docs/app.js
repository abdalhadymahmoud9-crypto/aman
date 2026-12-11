// The docs checker: the real matcher, on the real list, in the browser.
// Nothing is sent anywhere; the list is a static file next to this page.
import { decide, parseDomainList } from './lib/matcher.js';

const statusEl = document.getElementById('status');
const verdictEl = document.getElementById('verdict');
const hostEl = document.getElementById('host');
const countEl = document.getElementById('count');

let builtin = null;
let loading = null;

function ar(n) {
  return String(n).replace(/\d/g, (d) => '٠١٢٣٤٥٦٧٨٩'[d]);
}

async function loadList() {
  if (builtin) return builtin;
  if (loading) return loading;
  statusEl.textContent = 'بتحميل القايمة…';
  loading = (async () => {
    const res = await fetch('data/domains.txt.gz');
    if (!res.ok) throw new Error('HTTP ' + res.status);
    const buf = await res.arrayBuffer();
    const text = typeof DecompressionStream === 'function'
      ? await new Response(new Response(buf).body.pipeThrough(new DecompressionStream('gzip'))).text()
      : new TextDecoder().decode(buf);
    return parseDomainList(text);
  })();
  try {
    builtin = await loading;
    return builtin;
  } finally {
    loading = null;
  }
}

function render(verdict) {
  verdictEl.hidden = false;
  if (verdict.reason === 'invalid') {
    verdictEl.className = 'verdict warn';
    verdictEl.textContent = 'ده مش اسم موقع صحيح. جرّب حاجة زي example.com';
    return;
  }
  if (verdict.blocked) {
    verdictEl.className = 'verdict blocked';
    verdictEl.textContent = 'محجوب: ' + verdict.host
      + (verdict.matched && verdict.matched !== verdict.host ? ' (عن طريق ' + verdict.matched + ')' : '');
    return;
  }
  verdictEl.className = 'verdict ok';
  verdictEl.textContent = 'مش في القايمة: ' + verdict.host;
}

async function check() {
  verdictEl.hidden = true;
  const raw = hostEl.value;
  if (!raw.trim()) {
    verdictEl.hidden = false;
    verdictEl.className = 'verdict warn';
    verdictEl.textContent = 'اكتب اسم موقع الأول.';
    return;
  }
  try {
    const list = await loadList();
    countEl.textContent = ar(list.size);
    statusEl.textContent = '';
    render(decide(raw, { builtin: list }));
  } catch (e) {
    statusEl.textContent = 'القايمة مش موجودة دلوقتي. جرّب تحديث الصفحة.';
  }
}

document.getElementById('check').addEventListener('click', check);
hostEl.addEventListener('keydown', (e) => { if (e.key === 'Enter') check(); });

// Show the list size without waiting for a click, and keep the page usable offline.
loadList().then((list) => { countEl.textContent = ar(list.size); })
  .catch(() => { countEl.textContent = '…'; });

if ('serviceWorker' in navigator) {
  navigator.serviceWorker.register('sw.js').catch(() => {});
}
