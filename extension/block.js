// Block page: explains what happened, and lets the user allow the site on the
// spot. The page shows the domain the user was opening, never anything else.
const params = new URLSearchParams(location.search);
const host = params.get('d') || '';
const matched = params.get('m') || '';
const reason = params.get('r') || '';

const hostEl = document.getElementById('host');
const whyEl = document.getElementById('why');
const msgEl = document.getElementById('msg');
const allowBtn = document.getElementById('allow');

hostEl.textContent = host || 'موقع غير معروف';

if (reason === 'custom') {
  whyEl.textContent = 'إنت اللي ضفت الموقع ده لقايمة الحجب بتاعتك.';
} else if (reason === 'builtin') {
  whyEl.textContent = 'الموقع ده موجود في قايمة أمان المدمجة'
    + (matched && matched !== host ? ' (عن طريق ' + matched + ')' : '') + '.';
} else {
  whyEl.textContent = 'أمان حجب الموقع ده.';
}

document.getElementById('back').addEventListener('click', () => {
  if (history.length > 1) history.back();
  else location.replace('about:blank');
});

allowBtn.addEventListener('click', () => {
  if (!host) return;
  allowBtn.disabled = true;
  chrome.runtime.sendMessage({ type: 'addCustom', list: 'allowed', domain: host }, (r) => {
    if (!r || !r.ok) {
      allowBtn.disabled = false;
      msgEl.textContent = 'مقدرتش أضيفه. جرّب من صفحة الإعدادات.';
      return;
    }
    msgEl.textContent = 'تم. الموقع ده بقى مسموح، افتحه تاني وهيفتح.';
    setTimeout(() => {
      if (host) location.replace('https://' + host + '/');
    }, 700);
  });
});
