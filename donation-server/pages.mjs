// HTML of the donation site. Every value that did not come from this file goes through esc().
// CONSENT.md holds the English copy of every version; change both together.
export const CONSENT_VERSION = 1;

export const CONSENTS = {
  owner: 'به سن قانونی رسیده‌ام و این سرور مال من است یا از صاحبش اجازه دارم، و قوانین شرکت میزبان اجازهٔ این کار را می‌دهد.',
  sharing: 'قبول دارم HardVPN این کانفیگ را رایگان در اختیار همهٔ کاربرانش بگذارد. می‌دانم HardVPN ممکن است تبلیغ نشان دهد و درآمد آن به خودش می‌رسد.',
  risk: 'می‌دانم اینترنت افراد ناشناس با آی‌پی سرور من باز می‌شود و ممکن است شکایت یا گزارش سوءاستفاده به من برسد.',
  privacy: 'اطلاعات و سایت‌های کاربران را ثبت نمی‌کنم، تغییر نمی‌دهم و به کسی نمی‌دهم.',
};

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
p{margin:0 0 16px}a{color:#8FC2FF}.muted{color:#98A8C8}
.card{background:#0C1530;border-radius:16px;padding:16px;margin:0 0 16px}
label.field{display:block;font-weight:600;margin:0 0 6px}
textarea,select,input[type=text]{width:100%;background:#081024;color:inherit;border:1px solid #2A3C66;border-radius:12px;padding:12px;font:inherit}
textarea{direction:ltr;text-align:left;min-height:140px;font:13px/1.6 monospace;word-break:break-all}
.check{display:flex;gap:12px;padding:10px 0;align-items:flex-start}
.check input{width:22px;height:22px;flex:none;margin:4px 0 0;accent-color:#1A5CFF}
button{background:linear-gradient(90deg,#0A8DFF,#1246FF);color:#fff;border:0;border-radius:16px;padding:12px 24px;min-height:48px;font:inherit;font-weight:700;cursor:pointer}
button.quiet{background:#1A2A52}
:focus-visible{outline:3px solid #F4D28A;outline-offset:2px}
.error{border:1px solid #FF9DAF;color:#FFC2C2}.warn{color:#F4D28A}
code{display:block;direction:ltr;text-align:center;font-size:18px;word-break:break-all;background:#081024;border-radius:12px;padding:12px;user-select:all}
.row{display:flex;gap:12px;flex-wrap:wrap;margin-top:12px}
</style></head><body><main>${body}</main></body></html>`;

const errorCard = (error) => error ? `<p class="card error" role="alert">${esc(error)}</p>` : '';

export function donatePage({ error = '', config = '', country = '' } = {}) {
  const options = [...COUNTRIES].map(([code, name]) =>
    `<option value="${code}"${code === country ? ' selected' : ''}>${esc(name)}</option>`).join('');
  const consents = Object.entries(CONSENTS).map(([key, text]) =>
    `<label class="check"><input type="checkbox" name="${key}" value="yes" required><span>${esc(text)}</span></label>`).join('');
  return page('اهدای سرور به HardVPN', `
<h1>سرورت را به HardVPN اهدا کن</h1>
<p class="muted">سرور تو بعد از بررسی، در بخش سرورهای عمومی برنامه قرار می‌گیرد تا دیگران رایگان از آن استفاده کنند.</p>
${errorCard(error)}
<form method="post" action="/donate">
<div class="card">
<label class="field" for="config">کانفیگ سرور</label>
<textarea id="config" name="config" required spellcheck="false" autocomplete="off" aria-describedby="config-help">${esc(config)}</textarea>
<p id="config-help" class="muted">یک لینک vless، vmess، trojan، ss یا hysteria2، یا متن کامل یک فایل ovpn. این کانفیگ عمومی می‌شود، پس برای اهدا یک کاربر جدا بساز و کانفیگ شخصی‌ات را نفرست. آدرس سرور هم عمومی می‌شود، پس سروری را که روی اینترنت خانه‌ات است نفرست.</p>
<label class="field" for="country">کشور سرور</label>
<select id="country" name="country"><option value="">نمی‌دانم یا در فهرست نیست</option>${options}</select>
</div>
<h2>رضایت تو</h2>
<div class="card">${consents}</div>
<p class="muted">هر وقت بخواهی می‌توانی سرورت را پس بگیری. HardVPN هم ممکن است هر سروری را قبول نکند یا حذف کند.</p>
<p class="muted">نام، شماره یا ایمیل نمی‌خواهیم. کانفیگ، کشور، زمان ارسال و همین رضایت ذخیره می‌شود. آی‌پی تو روی دیسک ذخیره نمی‌شود و فقط برای جلوگیری از سوءاستفاده حداکثر ۱۰ دقیقه در حافظه می‌ماند.</p>
<p class="muted">اگر سرورت منتشر شده باشد، بعد از حذف فقط یک اثر رمزی (هش) از کانفیگ، نسخهٔ رضایت و زمان ارسال و حذف را به‌عنوان مدرک اجازهٔ تو نگه می‌داریم.</p>
<button>ارسال برای بررسی</button>
</form>
<h2>پشیمان شدی؟</h2>
<p><a href="/remove">سرورت را با کد حذف پس بگیر</a></p>`);
}

export const donatedPage = (code) => page('سرور دریافت شد', `
<h1>ممنون، سرورت رسید</h1>
<p>بعد از بررسی به برنامه اضافه می‌شود.</p>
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

const donationCard = (donation, actions) => `<article class="card">
<p><strong>${esc(COUNTRIES.get(donation.country) ?? 'کشور نامشخص')} ${donation.number}</strong> · ${esc(donation.protocol)}
 · <time datetime="${esc(donation.submittedAt)}" dir="ltr">${esc(donation.submittedAt.slice(0, 10))}</time></p>
${donation.warnings.map((warning) => `<p class="warn">هشدار: ${esc(warning)}</p>`).join('')}
<textarea readonly aria-label="کانفیگ">${esc(donation.config)}</textarea>
<form class="row" method="post" action="/admin"><input type="hidden" name="id" value="${esc(donation.id)}">${actions}</form></article>`;

export function adminPage(pending, approved) {
  const section = (title, donations, actions) => `<h2>${title} (${donations.length})</h2>${
    donations.length ? donations.map((d) => donationCard(d, actions)).join('') : '<p class="muted">موردی نیست.</p>'}`;
  return page('بررسی سرورها', `<h1>بررسی سرورها</h1>
<p class="muted">قبل از تأیید، کانفیگ را در یک گوشی آزمایشی امتحان کن. رد یا حذف کردن، کانفیگ را برای همیشه پاک می‌کند.</p>
${section('منتظر بررسی', pending, '<button name="action" value="approve">تأیید و انتشار</button><button class="quiet" name="action" value="delete">رد و پاک کردن</button>')}
${section('منتشرشده', approved, '<button class="quiet" name="action" value="delete">حذف از برنامه</button>')}`);
}
