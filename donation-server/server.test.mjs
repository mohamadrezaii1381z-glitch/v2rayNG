import assert from 'node:assert/strict';
import { mkdtempSync, readFileSync, rmSync, statSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { after, before, test } from 'node:test';
import { InvalidConfig, parseDonation, parseMessage } from './config.mjs';
import { createApp } from './server.mjs';
import { Intake } from './intake.mjs';
import { Monitor } from './monitor.mjs';
import { MAX_PENDING, Store } from './store.mjs';

const PASSWORD = 'correct-horse-battery';
const UUID = '6f1c1e0a-5a3b-4a53-9a53-3b0f6a0d7a11';
const VLESS = `vless://${UUID}@de.hardvpn-test.net:443?security=reality&pbk=k&sni=a.com`;
const OVPN = `client
dev tun
proto udp
up /bin/evil.sh
remote 8.8.4.4 1194
<ca>
-----BEGIN CERTIFICATE-----
AAAA
-----END CERTIFICATE-----
</ca>`;
const vmess = (fields) => `vmess://${Buffer.from(JSON.stringify(fields)).toString('base64')}`;
const CONSENT = { owner: 'yes', sharing: 'yes', risk: 'yes', privacy: 'yes' };

/** Stands in for check.mjs, which check.test.mjs covers with real servers. */
const checker = { result: { ok: true }, online: true, check: async () => checker.result, isOnline: async () => checker.online };

let directory; let store; let monitor; let intake; let server; let base;

before(async () => {
  directory = mkdtempSync(join(tmpdir(), 'donations-'));
  store = new Store(directory);
  monitor = new Monitor({ store, checker });
  intake = new Intake({ store, monitor });
  server = createApp({ store, intake, adminPassword: PASSWORD, trustProxy: true });
  await new Promise((resolve) => server.listen(0, '127.0.0.1', resolve));
  base = `http://127.0.0.1:${server.address().port}`;
});
after(() => {
  server.close();
  rmSync(directory, { recursive: true });
});

const auth = { Authorization: `Basic ${Buffer.from(`admin:${PASSWORD}`).toString('base64')}` };
let nextAddress = 1;
/** Every call uses its own client address unless one is given, so limits do not leak between tests. */
const post = (path, fields, headers = {}) => fetch(base + path, {
  method: 'POST',
  redirect: 'manual',
  headers: { Origin: base, 'X-Forwarded-For': `198.51.100.${nextAddress++}`, ...headers },
  body: new URLSearchParams(fields),
});
const donate = (config, fields = {}) => post('/donate', { ...CONSENT, country: 'DE', config, ...fields });
const codeIn = (html) => /<code>([^<]+)<\/code>/.exec(html)[1];
const xrayFeed = async () => Buffer.from(await (await fetch(`${base}/feed/xray`)).text(), 'base64').toString();

test('a donation is published only after approval and disappears on withdrawal', async () => {
  const response = await donate(`${VLESS}#my name @channel`.replaceAll(' ', '%20'));
  assert.equal(response.status, 200);
  const code = codeIn(await response.text());
  assert.equal(await xrayFeed(), '');

  await monitor.running;
  const [pending] = store.list('pending');
  assert.equal((await post('/admin', { id: pending.id, action: 'approve' }, auth)).status, 303);
  assert.equal(await xrayFeed(), `${VLESS}#Germany%20${pending.number}`);

  assert.equal((await post('/remove', { code: 'wrong' })).status, 404);
  assert.equal((await post('/remove', { code })).status, 200);
  assert.equal(await xrayFeed(), '');
  const saved = readFileSync(join(directory, 'donations.json'), 'utf8');
  assert.ok(!saved.includes(UUID));
  const { receipts } = JSON.parse(saved);
  assert.equal(receipts.length, 1);
  assert.deepEqual(Object.keys(receipts[0]), ['fingerprint', 'channel', 'consentVersion', 'submittedAt', 'removedAt']);
  assert.equal(receipts[0].fingerprint, pending.fingerprint);
});

test('every consent is required and nothing is stored without it', async () => {
  for (const missing of Object.keys(CONSENT)) {
    assert.equal((await donate(VLESS, { [missing]: '' })).status, 400);
  }
  assert.equal(store.list('pending').length, 0);
});

test('an OpenVPN donation becomes a row of the list the app parses', async () => {
  await donate(OVPN);
  await monitor.running;
  const [pending] = store.list('pending');
  store.approve(pending.id);
  const [header, row] = (await (await fetch(`${base}/feed/openvpn`)).text()).split('\n');
  assert.equal(header, '#Score,CountryLong,CountryShort,OpenVPN_ConfigData_Base64');
  const [score, name, country, config] = row.split(',');
  assert.deepEqual([score, name, country], [`${pending.number}`, `Germany ${pending.number}`, 'DE']);
  const text = Buffer.from(config, 'base64').toString();
  assert.match(text, /remote 8\.8\.4\.4 1194/);
  assert.match(text, /BEGIN CERTIFICATE/);
  assert.doesNotMatch(text, /evil/);
  store.removeById(pending.id);
  assert.equal(await (await fetch(`${base}/feed/openvpn`)).text(), `${header}\n*end\n`);
});

test('unusable or unsafe configurations are refused', () => {
  const refused = [
    '', 'hello', 'https://example.org/sub', '{"outbounds":[]}',
    `${VLESS}\n${VLESS}`,
    VLESS.replace('de.hardvpn-test.net', '127.0.0.1'),
    VLESS.replace('de.hardvpn-test.net', '192.168.1.1'),
    VLESS.replace('de.hardvpn-test.net', '[::1]'),
    VLESS.replace('de.hardvpn-test.net', '[::ffff:10.0.0.1]'),
    VLESS.replace('de.hardvpn-test.net', 'localhost'),
    VLESS.replace(':443', ''), VLESS.replace(':443', ':70000'),
    `${VLESS}&allowInsecure=1`,
    vmess({ add: '10.0.0.1', port: 443, id: UUID }),
    vmess({ add: 'a.hardvpn-test.net', port: 443, id: UUID, insecure: '1' }),
    vmess(null), 'vmess://%%%',
    OVPN.replace(/<ca>[^]*<\/ca>/, ''),
    OVPN.replace('dev tun', 'dev tap'),
    OVPN.replace('client', 'client\nauth-user-pass'),
    OVPN.replace('client', 'client\nkey /etc/key.pem'),
    OVPN.replace('8.8.4.4', '10.0.0.1'),
    OVPN.replace('</ca>', ''),
  ];
  for (const config of refused) assert.throws(() => parseDonation(config), InvalidConfig, config);
});

test('a tunnel without encryption is refused', () => {
  const refused = [
    VLESS.replace('reality', 'none'), VLESS.replace('security=reality&', ''),
    'trojan://pw@8.8.8.8:80?security=none',
    `ss://${Buffer.from('none:pw').toString('base64url')}@8.8.8.8:8388`, 'ss://plain:pw@8.8.8.8:8388',
    vmess({ add: 'a.hardvpn-test.net', port: 80, id: UUID, scy: 'none' }),
    vmess({ add: 'a.hardvpn-test.net', port: 80, id: UUID, scy: 'zero', tls: '' }),
    OVPN.replace('client', 'client\ncipher none'),
    OVPN.replace('client', 'client\ndata-ciphers AES-256-GCM:none'),
  ];
  for (const config of refused) assert.throws(() => parseDonation(config), /رمزنگاری نشده/, config);
  parseDonation(VLESS.replace('security=reality', 'encryption=mlkem768x25519plus.native.0rtt.key'));
  parseDonation(OVPN.replace('client', 'client\ncipher AES-256-GCM'));
  assert.equal(parseDonation(vmess({ add: 'a.hardvpn-test.net', port: 80, id: UUID, scy: 'auto' })).warnings.length, 1);
});

test('accepted link types keep their settings and lose the donor label', () => {
  assert.equal(parseDonation(`${VLESS}#x`).config, VLESS);
  assert.deepEqual(parseDonation(VLESS).warnings, []);
  for (const link of ['trojan://pw@8.8.8.8:443?sni=a.com', 'ss://YWVzLTI1Ni1nY206cHc@8.8.8.8:8388', 'ss://2022-blake3-aes-128-gcm:cHc%3D@8.8.8.8:8388',
    'hysteria2://pw@8.8.8.8:443?sni=a.com', 'trojan://pw@[2606:4700::1]:443']) {
    assert.equal(parseDonation(link).config, link);
  }
  const parsed = parseDonation(vmess({ add: 'a.hardvpn-test.net', port: 443, id: UUID, ps: 'ad', tls: 'tls', extra: 'x' }));
  const fields = JSON.parse(Buffer.from(parsed.config.slice(8), 'base64'));
  assert.equal(fields.ps, '');
  assert.equal(fields.extra, undefined);
});

test('the review page needs the password and a same-site request', async () => {
  assert.equal((await fetch(`${base}/admin`)).status, 401);
  assert.equal((await post('/admin', { action: 'approve' })).status, 401);
  assert.equal((await fetch(`${base}/admin`, { headers: auth })).status, 200);
  assert.equal((await post('/admin', { action: 'delete' }, { ...auth, Origin: 'https://evil.example' })).status, 403);
  assert.equal((await post('/donate', CONSENT, { Origin: 'null' })).status, 403);
});

test('repeated wrong passwords lock the address out, even with the right one afterwards', async () => {
  const from = { 'X-Forwarded-For': '203.0.113.9' };
  const wrong = { ...from, Authorization: `Basic ${Buffer.from('admin:nope').toString('base64')}` };
  for (let i = 0; i < 10; i++) assert.equal((await fetch(`${base}/admin`, { headers: wrong })).status, 401);
  assert.equal((await fetch(`${base}/admin`, { headers: { ...from, ...auth } })).status, 429);
});

test('one address cannot flood the form by forging the forwarded header', async () => {
  const statuses = [];
  for (let i = 0; i < 11; i++) {
    statuses.push((await post('/donate', {}, { 'X-Forwarded-For': `10.9.9.${i}, 203.0.113.50` })).status);
  }
  assert.equal(statuses.at(-1), 429);
});

test('donated text is escaped, duplicates and oversized bodies are refused', async () => {
  const echoed = await (await donate('"><script>alert(1)</script>')).text();
  assert.ok(!echoed.includes('<script>'));
  assert.equal((await donate(VLESS)).status, 200);
  assert.equal((await donate(VLESS)).status, 400);
  assert.equal((await donate('x'.repeat(300 * 1024))).status, 413);
  store.removeById(store.list('pending')[0].id);
});

test('unchanged feeds answer 304 and unknown pages 404', async () => {
  const first = await fetch(`${base}/feed/openvpn`);
  const second = await fetch(`${base}/feed/openvpn`, { headers: { 'If-None-Match': first.headers.get('etag') } });
  assert.equal(second.status, 304);
  assert.equal((await fetch(`${base}/donations.json`)).status, 404);
});

test('the queue is bounded, private and survives a restart', () => {
  const own = mkdtempSync(join(tmpdir(), 'donations-'));
  const first = new Store(own);
  const details = { country: 'DE', channel: 'web', consentVersion: 1 };
  for (let i = 0; i < 3; i++) first.add([parseDonation(VLESS.replace('443', `${1000 + i}`))], details);
  const [{ id }] = first.list('pending');
  assert.equal(first.approve(id), false, 'not checked yet');
  first.recordCheck(id, { ok: true });
  assert.equal(first.approve(id), true);
  const reopened = new Store(own);
  assert.equal(reopened.list('approved').length, 1);
  assert.deepEqual(reopened.feeds, first.feeds);
  assert.equal(statSync(join(own, 'donations.json')).mode & 0o777, 0o600);
  reopened.state.donations = Array.from({ length: MAX_PENDING }, () => ({ status: 'pending' }));
  assert.equal(reopened.add([parseDonation(VLESS)], details).error, 'full');
  rmSync(own, { recursive: true });
});

test('a weak admin password stops the start', () => {
  assert.throws(() => createApp({ store, intake, adminPassword: 'short' }));
  assert.throws(() => createApp({ store, intake }));
});

test('settings that could lead elsewhere are refused', () => {
  const extra = encodeURIComponent('{"downloadSettings":{"address":"10.0.0.1"}}');
  for (const config of [`${VLESS}&type=xhttp&extra=${extra}`, `${VLESS}&fm=x`, `${VLESS}&type=kcp`,
    vmess({ add: 'a.hardvpn-test.net', port: 443, id: UUID, net: 'quic' }), OVPN.replace('client', 'client\nauth none')]) {
    assert.throws(() => parseDonation(config), InvalidConfig, config);
  }
});

test('a message may hold several links between other text', () => {
  const second = VLESS.replace('443', '8443');
  const { parsed, errors } = parseMessage([`سلام\n${VLESS}#a b\nو (<${second}>) ${VLESS} vless://bad`]);
  assert.deepEqual(parsed.map(({ config }) => config), [VLESS, second]);
  assert.equal(errors.length, 1);
  assert.deepEqual(parseMessage(['hello']), { parsed: [], errors: [] });
  assert.equal(parseMessage([Array.from({ length: 12 }, (_, i) => VLESS.replace('443', `${2000 + i}`)).join('\n')]).parsed.length, 10);
  assert.equal(parseMessage([OVPN]).parsed[0].kind, 'openvpn');
});

test('only a checked server is published, and a failing one is hidden and then deleted', async () => {
  const own = mkdtempSync(join(tmpdir(), 'donations-'));
  const local = new Store(own);
  const { ids: [id], code } = local.add([parseDonation(VLESS)], { country: '', channel: 'telegram', consentVersion: 1 });
  local.recordCheck(id, { ok: false, reason: 'x' });
  assert.equal(local.approve(id), false);
  local.recordCheck(id, { ok: true, country: 'FR' });
  assert.equal(local.approve(id), true);
  const shown = () => Buffer.from(local.feeds.xray.body, 'base64').toString();
  assert.match(shown(), /#France/);
  for (let i = 0; i < 2; i++) local.recordCheck(id, { ok: false });
  assert.match(shown(), /#France/);
  local.recordCheck(id, { ok: false });
  assert.equal(shown(), '');
  local.recordCheck(id, { ok: true });
  assert.match(shown(), /#France/);
  for (let i = 0; i < 120; i++) local.recordCheck(id, { ok: false });
  assert.equal(local.get(id), undefined);
  assert.equal(local.state.receipts.length, 1);
  assert.equal(local.state.receipts[0].channel, 'telegram');
  assert.equal(local.removeByCode(code), false);
  rmSync(own, { recursive: true });
});

test('our own outage is not held against a server, and publishing alone needs autoPublish', async () => {
  const own = mkdtempSync(join(tmpdir(), 'donations-'));
  const local = new Store(own);
  const details = { country: '', channel: 'email', consentVersion: 1 };
  const { ids: [id] } = local.add([parseDonation(VLESS)], details);
  const manual = new Monitor({ store: local, checker });
  Object.assign(checker, { result: { ok: false }, online: false });
  manual.enqueue(id);
  await manual.running;
  assert.equal(local.get(id).check, undefined);
  Object.assign(checker, { result: { ok: true }, online: true });
  manual.enqueue(id);
  await manual.running;
  assert.equal(local.get(id).status, 'pending');
  const automatic = new Monitor({ store: local, checker, autoPublish: true });
  automatic.enqueue(id);
  await automatic.running;
  assert.equal(local.get(id).status, 'approved');
  rmSync(own, { recursive: true });
});
