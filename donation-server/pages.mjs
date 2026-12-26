// HTML of the donation site. Every value that did not come from this file goes through esc().
import { CONSENTS, PUBLISHER, notices } from './consent.mjs';

const COUNTRY_CODES = [
  'AE', 'AM', 'AT', 'AU', 'AZ', 'BE', 'BG', 'BR', 'CA', 'CH', 'CY', 'CZ', 'DE', 'DK', 'EE', 'ES',
  'FI', 'FR', 'GB', 'GE', 'GR', 'HK', 'HU', 'ID', 'IE', 'IN', 'IT', 'JP', 'KR', 'KZ', 'LT', 'LU',
  'LV', 'MD', 'MY', 'NL', 'NO', 'NZ', 'OM', 'PL', 'PT', 'QA', 'RO', 'RS', 'SE', 'SG', 'SK', 'TH',
  'TR', 'TW', 'UA', 'US', 'VN', 'ZA',
];
const persianNames = new Intl.DisplayNames(['fa'], { type: 'region' });
export const COUNTRIES = new Map(
  COUNTRY_CODES.map((code) => [code, persianNames.of(code)]).sort((a, b) => a[1].localeCompare(b[1], 'fa')),
);

const esc = (value) => String(value).replace(/[&<>"']/g, (c) => `&#${c.charCodeAt(0)};`);

const page = (title, body) => `<!DOCTYPE html>
<html lang="fa" dir="rtl"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1"><meta name="color-scheme" content="dark">
<title>${esc(title)}</title><style>
@font-face{font-family:Vazirmatn;src:url(/fonts/vazirmatn_regular.ttf);font-display:swap}
@font-face{font-family:Vazirmatn;src:url(/fonts/vazirmatn_bold.ttf);font-weight:600 700;font-display:swap}
*{box-sizing:border-box}
body{margin:0;background:#030816;color:#E8EEF8;font:16px/1.9 Vazirmatn,Tahoma,system-ui,sans-serif}
main{max-width:640px;margin:0 auto;padding:32px 16px 64px}
h1{font-size:26px;line-height:1.5;margin:0 0 8px}h2{font-size:19px;margin:32px 0 8px}
p{margin:0 0 16px}footer{margin-top:48px;font-size:14px}a{color:#8FC2FF}.muted{color:#98A8C8}
.card{background:#0C1530;border-radius:16px;padding:16px;margin:0 0 16px}
label.field{display:block;font-weight:600;margin:0 0 6px}
textarea,select,input[type=text]{width:100%;background:#081024;color:inherit;border:1px solid #2A3C66;border-radius:12px;padding:12px;font:inherit}
textarea{direction:ltr;text-align:left;min-height:140px;font:13px/1.6 monospace;word-break:break-all}
.check{display:flex;gap:12px;padding:10px 0;align-items:flex-start}
.check input{width:22px;height:22px;flex:none;margin:4px 0 0;accent-color:#1A5CFF}
button{background:linear-gradient(90deg,#0A8DFF,#1246FF);color:#fff;border:0;border-radius:16px;padding:12px 24px;min-height:48px;font:inherit;font-weight:700;cursor:pointer}
button:disabled{opacity:.45;cursor:default}button.quiet{background:#1A2A52}
:focus-visible{outline:3px solid #F4D28A;outline-offset:2px}
.error{border:1px solid #FF9DAF;color:#FFC2C2}.warn{color:#F4D28A}
code{display:block;direction:ltr;text-align:center;font-size:18px;word-break:break-all;background:#081024;border-radius:12px;padding:12px;user-select:all}
.row{display:flex;gap:12px;flex-wrap:wrap;margin-top:12px}
</style></head><body><main>${body}
<footer class="muted">HardVPN · <span dir="ltr">${PUBLISHER}</span> · <a href="https://hardvpn.net">hardvpn.net</a></footer></main></body></html>`;

const errorCard = (error) => error ? `<p class="card error" role="alert">${esc(error)}</p>` : '';

const paragraphs = (channel) => notices(channel).map((text) => `<p class="muted">${esc(text)}</p>`).join('\n');

const consentCard = () => `<h2>رضایت تو</h2>
<div class="card">${Object.entries(CONSENTS).map(([key, text]) =>
    `<label class="check"><input type="checkbox" name="${key}" value="yes" required><span>${esc(text)}</span></label>`).join('')}</div>`;

function countryField(country) {
  const options = [...COUNTRIES].map(([code, name]) =>
    `<option value="${code}"${code === country ? ' selected' : ''}>${esc(name)}</option>`).join('');
  return `<label class="field" for="country">کشور سرور</label>
<select id="country" name="country"><option value="">نمی‌دانم یا در فهرست نیست</option>${options}</select>`;
}

/** Other ways to donate; each is shown only when it is configured. */
function otherChannels({ bot, email }) {
  const ways = [
    email && `کانفیگ رایگانت را به <a href="mailto:${esc(email)}" dir="ltr">${esc(email)}</a> بفرست. یک لینک برای تأیید رضایت برایت می‌آید.`,
    bot && `کانفیگ را برای ربات تلگرام <a href="https://t.me/${esc(bot)}" dir="ltr">@${esc(bot)}</a> بفرست.`,
  ].filter(Boolean);
  return ways.length ? `<h2>با ایمیل یا تلگرام</h2>${ways.map((way) => `<p>${way}</p>`).join('')}` : '';
}

export function donatePage({ error = '', config = '', country = '', contacts = {} } = {}) {
  return page('اهدای سرور به HardVPN', `
<h1>سرورت را به HardVPN اهدا کن</h1>
<p class="muted">سرور تو بعد از بررسی، در بخش سرورهای عمومی برنامه قرار می‌گیرد تا دیگران رایگان از آن استفاده کنند.</p>
${errorCard(error)}
<form method="post" action="/donate">
<div class="card">
<label class="field" for="config">کانفیگ سرور</label>
<textarea id="config" name="config" required spellcheck="false" autocomplete="off" aria-describedby="config-help">${esc(config)}</textarea>
<p id="config-help" class="muted">یک لینک vless، vmess، trojan، ss یا hysteria2، یا متن کامل یک فایل ovpn.</p>
${countryField(country)}
</div>
${consentCard()}
${paragraphs('web')}
<button>ارسال برای بررسی</button>
</form>
${otherChannels(contacts)}
<h2>پشیمان شدی؟</h2>
<p><a href="/remove">سرورت را با کد حذف پس بگیر</a></p>`);
}

/** Opened from the link in our reply to an email. */
export function confirmPage({ token, parsed, country = '', error = '' }) {
  const list = parsed.map(({ protocol }) => `<li>${esc(protocol)}</li>`).join('');
  return page('تأیید سرورهای ارسالی', `
<h1>تأیید سرورهایی که با ایمیل فرستادی</h1>
${errorCard(error)}
<form method="post" action="/confirm"><input type="hidden" name="t" value="${esc(token)}">
<div class="card"><p>${parsed.length} کانفیگ:</p><ul dir="ltr">${list}</ul>${countryField(country)}</div>
${consentCard()}
${paragraphs('email')}
<button>قبول دارم و بفرست</button></form>`);
}

export const donatedPage = (code) => page('سرور دریافت شد', `
<h1>ممنون، سرورت رسید</h1>
<p>اگر در بررسی قبول شود به برنامه اضافه می‌شود.</p>
<div class="card"><p><strong>کد حذف را همین حالا ذخیره کن.</strong> فقط یک بار نشان داده می‌شود و برای پس گرفتن سرور لازم است.</p>
<code>${esc(code)}</code></div>
<p><a href="/remove">صفحهٔ حذف سرور</a></p>`);

export const removePage = ({ error = '' } = {}) => page('حذف سرور اهدایی', `
<h1>حذف سرور اهدایی</h1>
<p class="muted">سرور فوراً از فهرست ما پاک می‌شود. گوشی‌ها معمولاً روزی یک بار فهرست را به‌روز می‌کنند، پس کانفیگ ممکن است مدتی روی بعضی گوشی‌ها بماند. برای قطع قطعی، همان کاربر را روی سرورت هم حذف کن.</p>
${errorCard(error)}
<form method="post" action="/remove"><div class="card">
<label class="field" for="code">کد حذف</label>
<input type="text" id="code" name="code" dir="ltr" required autocomplete="off"></div>
<button>حذف سرور</button></form>`);

export const messagePage = (title, text) => page(title,
  `<h1>${esc(title)}</h1><p>${esc(text)}</p><p><a href="/">صفحهٔ اهدای سرور</a></p>`);

const CHANNELS = { web: 'سایت', telegram: 'تلگرام', email: 'ایمیل' };

function checkLine({ check }) {
  if (!check) return '<p class="muted">در صف بررسی خودکار</p>';
  const at = `<time datetime="${esc(check.at)}" dir="ltr">${esc(check.at.slice(0, 16).replace('T', ' '))}</time>`;
  return check.ok ? `<p>بررسی خودکار: قبول · ${at}</p>`
    : `<p class="warn">بررسی خودکار: رد، ${esc(check.reason)} · ${check.failures} بار پشت هم · ${at}</p>`;
}

const donationCard = (donation, actions) => `<article class="card">
<p><strong>${esc(donation.country ? persianNames.of(donation.country) : 'کشور نامشخص')} ${donation.number}</strong> · ${esc(donation.protocol)} · ${CHANNELS[donation.channel]}
 · <time datetime="${esc(donation.submittedAt)}" dir="ltr">${esc(donation.submittedAt.slice(0, 10))}</time></p>
${checkLine(donation)}
${donation.warnings.map((warning) => `<p class="warn">هشدار: ${esc(warning)}</p>`).join('')}
<textarea readonly aria-label="کانفیگ">${esc(donation.config)}</textarea>
<form class="row" method="post" action="/admin"><input type="hidden" name="id" value="${esc(donation.id)}">${actions(donation)}</form></article>`;

export function adminPage(pending, approved) {
  const section = (title, donations, actions) => `<h2>${title} (${donations.length})</h2>${
    donations.length ? donations.map((d) => donationCard(d, actions)).join('') : '<p class="muted">موردی نیست.</p>'}`;
  return page('بررسی سرورها', `<h1>بررسی سرورها</h1>
<p class="muted">فقط سروری را می‌شود منتشر کرد که در بررسی خودکار قبول شده باشد. بررسی خودکار نمی‌فهمد صاحب سرور قابل اعتماد است یا نه. رد یا حذف کردن، کانفیگ را برای همیشه پاک می‌کند.</p>
${section('منتظر بررسی', pending, ({ check }) => `<button name="action" value="approve"${check?.ok ? '' : ' disabled'}>تأیید و انتشار</button><button class="quiet" name="action" value="delete">رد و پاک کردن</button>`)}
${section('منتشرشده', approved, () => '<button class="quiet" name="action" value="delete">حذف از برنامه</button>')}`);
}
