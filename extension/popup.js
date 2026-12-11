// Toolbar popup: one honest status line, the numbers, and a pause that expires.
const dot = document.getElementById('dot');
const toggle = document.getElementById('toggle');
const err = document.getElementById('err');
const pausedEl = document.getElementById('paused');

function showError(text) {
  err.textContent = text;
  err.style.display = 'block';
}

function ar(n) {
  return String(n).replace(/\d/g, d => '٠١٢٣٤٥٦٧٨٩'[d]);
}

function minutesLeft(until) {
  return Math.max(0, Math.round((until - Date.now()) / 60000));
}

function render(s) {
  err.style.display = 'none';
  dot.className = 'dot ' + (s.active ? 'on' : (s.enabled ? 'paused' : ''));
  toggle.className = s.active ? '' : 'off';
  toggle.textContent = s.active ? 'وقّف الفلتر' : 'شغّل الفلتر';
  document.getElementById('builtin').textContent = s.builtinSize ? ar(s.builtinSize) : 'مش موجودة';
  document.getElementById('cblocked').textContent = ar(s.customBlocked.length);
  document.getElementById('callowed').textContent = ar(s.customAllowed.length);
  document.getElementById('session').textContent = ar(s.sessionBlocked);
  if (s.pausedUntil > Date.now()) {
    pausedEl.style.display = 'block';
    pausedEl.textContent = 'متوقف مؤقتًا، هيرجع لوحده بعد ' + ar(minutesLeft(s.pausedUntil)) + ' دقيقة.';
  } else {
    pausedEl.style.display = 'none';
  }
  if (s.builtinError) showError('القايمة المدمجة مش موجودة في النسخة دي.');
}

function refresh() {
  chrome.runtime.sendMessage({ type: 'getStatus' }, (r) => {
    if (!r || !r.ok) {
      showError('مقدرتش أقرأ الحالة. اقفل النافذة وافتحها تاني.');
      return;
    }
    render(r);
  });
}

toggle.addEventListener('click', () => {
  chrome.runtime.sendMessage({ type: 'getStatus' }, (cur) => {
    if (!cur || !cur.ok) return showError('مقدرتش أقرأ الحالة.');
    chrome.runtime.sendMessage({ type: 'setEnabled', enabled: !cur.active }, (r) => {
      if (!r || !r.ok) return showError('مقدرتش أغيّر الحالة، ومفيش حاجة اتغيرت.');
      refresh();
    });
  });
});

for (const btn of document.querySelectorAll('.pause button')) {
  btn.addEventListener('click', () => {
    const minutes = Number(btn.dataset.min);
    chrome.runtime.sendMessage({ type: minutes > 0 ? 'pause' : 'resume', minutes }, (r) => {
      if (!r || !r.ok) return showError('مقدرتش أطبّق التغيير.');
      refresh();
    });
  });
}

document.getElementById('openOptions').addEventListener('click', (e) => {
  e.preventDefault();
  chrome.runtime.openOptionsPage();
});

refresh();
