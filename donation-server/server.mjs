// Donation site of HardVPN: form, review page and the two lists the app downloads.
// No dependencies; needs Node.js 22 or newer and an HTTPS reverse proxy in front of it.
import { createHash, timingSafeEqual } from 'node:crypto';
import { readFileSync } from 'node:fs';
import { createServer } from 'node:http';
import { pathToFileURL } from 'node:url';
import { InvalidConfig, parseDonation } from './config.mjs';
import {
  CONSENTS, CONSENT_VERSION, COUNTRIES, adminPage, donatePage, donatedPage, messagePage, removePage,
} from './pages.mjs';
import { Store } from './store.mjs';

const MAX_BODY = 256 * 1024;
const WINDOW_MS = 10 * 60 * 1000;
const POSTS_PER_WINDOW = 10;
const LOGIN_FAILURES_PER_WINDOW = 10;

const FONTS = new Map(['vazirmatn_regular.ttf', 'vazirmatn_bold.ttf'].map((name) =>
  [`/fonts/${name}`, readFileSync(new URL(`fonts/${name}`, import.meta.url))]));

const PAGE_HEADERS = {
  'Content-Type': 'text/html; charset=utf-8',
  'Cache-Control': 'no-store',
  'Content-Security-Policy':
    "default-src 'none'; style-src 'unsafe-inline'; font-src 'self'; form-action 'self'; frame-ancestors 'none'; base-uri 'none'",
  // Not no-referrer: browsers then send "Origin: null" and the same-site check below would fail.
  'Referrer-Policy': 'same-origin',
  'X-Content-Type-Options': 'nosniff',
};

class HttpError extends Error {
  constructor(status, title, text, headers = {}) {
    super(title);
    Object.assign(this, { status, title, text, headers });
  }
}

/** Counts per address in memory only: addresses are never written to disk or logged. */
class Limiter {
  constructor(limit) {
    this.limit = limit;
    this.reset(0);
  }
  reset(now) {
    this.counts = new Map();
    this.startedAt = now;
  }
  roll() {
    if (Date.now() - this.startedAt > WINDOW_MS) this.reset(Date.now());
  }
  hit(key) {
    this.roll();
    this.counts.set(key, (this.counts.get(key) ?? 0) + 1);
  }
  exceeded(key) {
    this.roll();
    return (this.counts.get(key) ?? 0) >= this.limit;
  }
}

async function readForm(request) {
  const chunks = [];
  let size = 0;
  for await (const chunk of request) {
    size += chunk.length;
    if (size > MAX_BODY) throw new HttpError(413, 'متن خیلی بزرگ است', 'لطفاً فقط یک کانفیگ بفرستید.', { Connection: 'close' });
    chunks.push(chunk);
  }
  return new URLSearchParams(Buffer.concat(chunks).toString('utf8'));
}

function requireSameSite(request) {
  let host = null;
  try {
    host = new URL(request.headers.origin).host;
  } catch { /* missing or opaque origin: refused below */ }
  if (!host || host !== request.headers.host) {
    throw new HttpError(403, 'درخواست پذیرفته نشد', 'فرم را از همین سایت باز کنید و دوباره بفرستید.');
  }
}

export function createApp({ store, adminPassword, trustProxy = false }) {
  if (!adminPassword || adminPassword.length < 16) {
    throw new Error('ADMIN_PASSWORD must have at least 16 characters');
  }
  const digest = (text) => createHash('sha256').update(text).digest();
  const expected = digest(`admin:${adminPassword}`);
  const posts = new Limiter(POSTS_PER_WINDOW);
  const failedLogins = new Limiter(LOGIN_FAILURES_PER_WINDOW);

  // The last entry is the one our own proxy appended; earlier ones are chosen by the client.
  const addressOf = (request) =>
    (trustProxy && request.headers['x-forwarded-for']?.split(',').at(-1).trim()) || request.socket.remoteAddress;

  const tooMany = () => new HttpError(429, 'تعداد درخواست زیاد است', 'چند دقیقهٔ دیگر دوباره امتحان کنید.');

  function requireAdmin(request) {
    const address = addressOf(request);
    if (failedLogins.exceeded(address)) throw tooMany();
    const [scheme, value = ''] = (request.headers.authorization ?? '').split(' ');
    const given = Buffer.from(value, 'base64').toString('utf8');
    if (scheme.toLowerCase() === 'basic' && timingSafeEqual(digest(given), expected)) return;
    if (value) failedLogins.hit(address);
    throw new HttpError(401, 'ورود لازم است', 'این صفحه فقط برای مدیر است.',
      { 'WWW-Authenticate': 'Basic realm="HardVPN", charset="UTF-8"' });
  }

  function limitPosts(request) {
    const address = addressOf(request);
    if (posts.exceeded(address)) throw tooMany();
    posts.hit(address);
  }

  async function donate(request) {
    limitPosts(request);
    const form = await readForm(request);
    const config = form.get('config') ?? '';
    const country = COUNTRIES.has(form.get('country')) ? form.get('country') : '';
    const again = (error) => [400, donatePage({ error, config, country })];
    if (!Object.keys(CONSENTS).every((key) => form.get(key) === 'yes')) {
      return again('برای اهدای سرور باید همهٔ موارد رضایت را بپذیرید.');
    }
    let parsed;
    try {
      parsed = parseDonation(config);
    } catch (error) {
      if (error instanceof InvalidConfig) return again(error.message);
      throw error;
    }
    const result = store.add(parsed, country, CONSENT_VERSION);
    if (result.error === 'duplicate') return again('این سرور قبلاً فرستاده شده است.');
    if (result.error === 'full') throw new HttpError(503, 'فعلاً ظرفیت بررسی پر است', 'لطفاً چند روز دیگر دوباره بفرستید.');
    return [200, donatedPage(result.code)];
  }

  async function withdraw(request) {
    limitPosts(request);
    const form = await readForm(request);
    return store.removeByCode(form.get('code') ?? '')
      ? [200, messagePage('سرور حذف شد', 'کانفیگ از فهرست ما پاک شد.')]
      : [404, removePage({ error: 'سروری با این کد پیدا نشد.' })];
  }

  async function review(request) {
    const form = await readForm(request);
    const id = form.get('id');
    if (form.get('action') === 'approve') store.approve(id);
    else if (form.get('action') === 'delete') store.removeById(id);
    return [303, '', { Location: '/admin' }];
  }

  function feed(request, response, { body, etag }) {
    const headers = { ETag: etag, 'Cache-Control': 'public, max-age=3600', 'X-Content-Type-Options': 'nosniff' };
    if (request.headers['if-none-match'] === etag) return response.writeHead(304, headers).end();
    return response.writeHead(200, { ...headers, 'Content-Type': 'text/plain; charset=utf-8' })
      .end(request.method === 'HEAD' ? undefined : body);
  }

  async function route(request, path) {
    const isPost = request.method === 'POST';
    if (!isPost && request.method !== 'GET' && request.method !== 'HEAD') {
      throw new HttpError(405, 'درخواست نادرست', 'این روش پشتیبانی نمی‌شود.');
    }
    if (path === '/admin') {
      requireAdmin(request);
      if (!isPost) return [200, adminPage(store.list('pending'), store.list('approved'))];
      requireSameSite(request);
      return review(request);
    }
    if (isPost) requireSameSite(request);
    if (path === '/' && !isPost) return [200, donatePage()];
    if (path === '/donate') return isPost ? donate(request) : [303, '', { Location: '/' }];
    if (path === '/remove') return isPost ? withdraw(request) : [200, removePage()];
    throw new HttpError(404, 'صفحه پیدا نشد', 'این آدرس وجود ندارد.');
  }

  return createServer(async (request, response) => {
    try {
      const path = request.url.split('?')[0];
      const list = { '/feed/xray': store.feeds.xray, '/feed/openvpn': store.feeds.openvpn }[path];
      if (list && (request.method === 'GET' || request.method === 'HEAD')) return feed(request, response, list);
      if (FONTS.has(path) && request.method === 'GET') {
        return response.writeHead(200, { 'Content-Type': 'font/ttf', 'Cache-Control': 'public, max-age=31536000' })
          .end(FONTS.get(path));
      }
      const [status, body, headers = {}] = await route(request, path);
      response.writeHead(status, { ...PAGE_HEADERS, ...headers }).end(request.method === 'HEAD' ? undefined : body);
    } catch (error) {
      if (response.headersSent) return response.destroy();
      const known = error instanceof HttpError;
      // The message only: request bodies hold configurations and must not reach a log.
      if (!known) console.error('request failed:', error.message);
      const { status, title, text, headers } = known ? error
        : { status: 500, title: 'خطایی پیش آمد', text: 'لطفاً دوباره امتحان کنید.', headers: {} };
      response.writeHead(status, { ...PAGE_HEADERS, ...headers }).end(messagePage(title, text));
    }
  });
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  const { ADMIN_PASSWORD, DATA_DIR = './data', HOST = '127.0.0.1', PORT = '8080', TRUST_PROXY } = process.env;
  const app = createApp({
    store: new Store(DATA_DIR),
    adminPassword: ADMIN_PASSWORD,
    trustProxy: TRUST_PROXY === '1',
  });
  app.listen(Number(PORT), HOST, () => console.log(`listening on ${HOST}:${PORT}`));
}
