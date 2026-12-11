// Options page: the user's own lists, a domain checker that uses the same
// matcher the app and the site use, and a plain JSON export/import.
const msg = document.getElementById('msg');
const json = document.getElementById('json');
const verdictEl = document.getElementById('verdict');

function say(text, good) {
  msg.textContent = text;
  msg.className = good ? 'ok' : 'bad';
}

function ar(n) {
  return String(n).replace(/\d/g, d => '٠١٢٣٤٥٦٧٨٩'[d]);
}

function renderList(ul, items, listName) {
  ul.innerHTML = '';
  items.slice().sort().forEach((d) => {
    const li = document.createElement('li');
    const span = document.createElement('span');
    span.textContent = d;
    const btn = document.createElement('button');
    btn.textContent = 'شيل';
    btn.addEventListener('click', () => {
      chrome.runtime.sendMessage({ type: 'removeCustom', list: listName, domain: d }, (r) => {
        if (!r || !r.ok) return say('مقدرتش أشيله. مفيش حاجة اتغيرت.', false);
        say(d + ' اتشال.', true);
        refresh();
      });
    });
    li.append(span, btn);
    ul.appendChild(li);
  });
}

function refresh() {
  chrome.runtime.sendMessage({ type: 'getStatus' }, (r) => {
    if (!r || !r.ok) return say('مقدرتش أقرأ القوائم. اقفل الصفحة وافتحها تاني.', false);
    document.getElementById('builtin').textContent = r.builtinSize ? ar(r.builtinSize) : 'مش موجودة';
    renderList(document.getElementById('blockList'), r.customBlocked, 'blocked');
    renderList(document.getElementById('allowList'), r.customAllowed, 'allowed');
  });
}

function add(inputId, listName) {
  const input = document.getElementById(inputId);
  chrome.runtime.sendMessage({ type: 'addCustom', list: listName, domain: input.value }, (r) => {
    if (!r || !r.ok) {
      return say('ده مش اسم موقع صحيح (مثال: example.com). مفيش حاجة اتضافت.', false);
    }
    input.value = '';
    say(listName === 'allowed' ? 'بقى مسموح.' : 'بقى محجوب.', true);
    refresh();
  });
}

document.getElementById('addBlock').addEventListener('click', () => add('blockInput', 'blocked'));
document.getElementById('addAllow').addEventListener('click', () => add('allowInput', 'allowed'));
for (const [id, list] of [['blockInput', 'blocked'], ['allowInput', 'allowed'], ['checkInput', 'check']]) {
  document.getElementById(id).addEventListener('keydown', (e) => {
    if (e.key !== 'Enter') return;
    if (list === 'check') document.getElementById('check').click();
    else add(id, list);
  });
}

document.getElementById('check').addEventListener('click', () => {
  const host = document.getElementById('checkInput').value;
  chrome.runtime.sendMessage({ type: 'checkDomain', host }, (r) => {
    if (!r || !r.ok) {
      verdictEl.className = 'verdict blocked';
      verdictEl.textContent = r && r.error ? r.error : 'الفحص مش شغال دلوقتي.';
      return;
    }
    if (r.reason === 'invalid') {
      verdictEl.className = 'verdict blocked';
      verdictEl.textContent = 'ده مش اسم موقع صحيح.';
      return;
    }
    if (r.blocked) {
      verdictEl.className = 'verdict blocked';
      verdictEl.textContent = 'محجوب (' + (r.reason === 'custom' ? 'من قايمتك' : 'من القايمة المدمجة') + '): ' + r.host;
    } else if (r.reason === 'allowed') {
      verdictEl.className = 'verdict allowed';
      verdictEl.textContent = 'مسموح: ' + r.host + ' (إنت اللي سمحت بيه).';
    } else {
      verdictEl.className = 'verdict allowed';
      verdictEl.textContent = 'مش في القايمة: ' + r.host;
    }
  });
});

document.getElementById('exportBtn').addEventListener('click', () => {
  chrome.runtime.sendMessage({ type: 'exportLists' }, (r) => {
    if (!r || !r.ok) return say('مقدرتش أصدّر.', false);
    json.value = JSON.stringify({ customBlocked: r.customBlocked, customAllowed: r.customAllowed }, null, 2);
    say('اتنسخ في الصندوق. انسخه واحفظه.', true);
  });
});

document.getElementById('importBtn').addEventListener('click', () => {
  let data;
  try {
    data = JSON.parse(json.value);
  } catch (e) {
    return say('الـ JSON مش مفهوم. مفيش حاجة اتغيرت.', false);
  }
  chrome.runtime.sendMessage({
    type: 'importLists',
    customBlocked: data.customBlocked || [],
    customAllowed: data.customAllowed || [],
  }, (r) => {
    if (!r || !r.ok) return say('مقدرتش أستورد. مفيش حاجة اتغيرت.', false);
    say('اتستورد.', true);
    refresh();
  });
});

document.getElementById('resetBtn').addEventListener('click', () => {
  chrome.runtime.sendMessage({ type: 'resetStats' }, (r) => {
    if (!r || !r.ok) return say('مقدرتش أصفّر العدّاد.', false);
    say('العدّاد اتصفّر.', true);
  });
});

refresh();
