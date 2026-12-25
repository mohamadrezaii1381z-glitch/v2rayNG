// Runs the automatic check against real servers on this machine. Needs openssl, curl, and the
// xray and openvpn programs (XRAY_PATH, OPENVPN_PATH); skipped where one of them is missing.
import assert from 'node:assert/strict';
import { execFileSync, spawn } from 'node:child_process';
import { X509Certificate } from 'node:crypto';
import { mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { createServer } from 'node:https';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { after, before, test } from 'node:test';
import { setTimeout as sleep } from 'node:timers/promises';
import { Checker, publicAddress } from './check.mjs';
import { parseDonation } from './config.mjs';

const { XRAY_PATH: xray = 'xray', OPENVPN_PATH: openvpn = 'openvpn' } = process.env;
const missing = await new Checker({ xray, openvpn }).verifyTools().then(() => false, () => 'xray, openvpn or curl is missing');
const options = { skip: missing };

const ID = '6f1c1e0a-5a3b-4a53-9a53-3b0f6a0d7a11';
const NAME = 'server.hardvpn-test.net';
const HOST = 'a.hardvpn-test.net';
let directory; let page; let checker; const children = [];
const file = (name) => join(directory, name);
const read = (name) => readFileSync(file(name), 'utf8');

function certificate(name, authority) {
  const openssl = (...args) => execFileSync('openssl', args, { cwd: directory, stdio: 'ignore' });
  if (!authority) {
    return openssl('req', '-x509', '-newkey', 'rsa:2048', '-nodes', '-keyout', `${name}.key`, '-out', `${name}.crt`, '-days', '2', '-subj', `/CN=${name}`);
  }
  writeFileSync(file('ext'), `subjectAltName=DNS:${NAME},IP:127.0.0.1`);
  openssl('req', '-newkey', 'rsa:2048', '-nodes', '-keyout', `${name}.key`, '-out', `${name}.csr`, '-subj', `/CN=${NAME}`);
  return openssl('x509', '-req', '-in', `${name}.csr`, '-CA', `${authority}.crt`, '-CAkey', `${authority}.key`, '-CAcreateserial', '-out', `${name}.crt`, '-days', '2', '-extfile', 'ext');
}

before(async () => {
  if (missing) return;
  directory = mkdtempSync(join(tmpdir(), 'check-test-'));
  for (const authority of ['ca', 'stranger']) certificate(authority);
  certificate('server', 'ca');
  certificate('forged', 'stranger');
  writeFileSync(file('server.crt'), read('server.crt') + read('ca.crt'));
  process.env.SSL_CERT_FILE = file('ca.crt');
  page = createServer({ key: read('server.key'), cert: read('server.crt') }, (_, response) => response.end('ip=1\nloc=DE\n'));
  await new Promise((resolve) => page.listen(0, '127.0.0.1', resolve));
  // Everything runs on this machine, so the address filter is replaced here and tested on its own.
  checker = new Checker({ xray, openvpn, url: `https://127.0.0.1:${page.address().port}/`, address: async () => '127.0.0.1' });

  const tls = (name = 'server') => ({
    security: 'tls', tlsSettings: { certificates: [{ certificateFile: file(`${name}.crt`), keyFile: file(`${name}.key`) }] },
  });
  const vless = { clients: [{ id: ID }], decryption: 'none' };
  const inbound = (port, protocol, settings, streamSettings) => ({ listen: '127.0.0.1', port, protocol, settings, streamSettings });
  writeFileSync(file('xray.json'), JSON.stringify({
    log: { loglevel: 'none' },
    inbounds: [
      inbound(21001, 'vless', vless, { network: 'tcp', ...tls() }),
      inbound(21002, 'vless', vless, { network: 'ws', wsSettings: { path: '/w' }, ...tls() }),
      inbound(21003, 'vless', vless, { network: 'grpc', grpcSettings: { serviceName: 'g' }, ...tls() }),
      inbound(21004, 'vless', vless, { network: 'xhttp', xhttpSettings: { path: '/x' }, ...tls() }),
      inbound(21005, 'vless', vless, { network: 'httpupgrade', httpupgradeSettings: { path: '/h' }, ...tls() }),
      inbound(21006, 'vmess', { clients: [{ id: ID }] }, { network: 'ws', wsSettings: { path: '/v' } }),
      inbound(21007, 'trojan', { clients: [{ password: 'p+w:1' }] }, { network: 'tcp', ...tls() }),
      inbound(21008, 'shadowsocks', { method: 'aes-256-gcm', password: 'pw', network: 'tcp' }),
      inbound(21009, 'vless', vless, { network: 'tcp', ...tls('forged') }),
      inbound(21010, 'hysteria', { version: 2, clients: [{ auth: 'pw' }] }, {
        network: 'hysteria', hysteriaSettings: { version: 2, auth: 'pw' }, ...tls(),
      }),
      inbound(21011, 'vless', vless, {
        network: 'tcp', security: 'reality',
        realitySettings: {
          dest: `127.0.0.1:${page.address().port}`, serverNames: [NAME], shortIds: ['ab'],
          privateKey: keys().privateKey,
        },
      }),
    ],
    outbounds: [{ protocol: 'freedom', tag: 'out', settings: { finalRules: [{ action: 'allow' }] } }],
  }));
  children.push(spawn(xray, ['run', '-c', file('xray.json')], { stdio: 'ignore' }));
  writeFileSync(file('ovpn.conf'), `dev null
dev-type tun
proto tcp-server
port 21020
local 127.0.0.1
mode server
tls-server
ca ca.crt
cert server.crt
key server.key
dh none
ifconfig-noexec
topology subnet
push "topology subnet"
verify-client-cert none
username-as-common-name
script-security 2
auth-user-pass-verify ${file('login.sh')} via-file
`);
  writeFileSync(file('login.sh'), '#!/bin/sh\n[ "$(tail -n 1 "$1")" = good ]\n', { mode: 0o755 });
  children.push(spawn(openvpn, ['--config', 'ovpn.conf'], { cwd: directory, stdio: 'ignore' }));
  await sleep(2000);
});
after(() => {
  if (missing) return;
  children.forEach((child) => child.kill('SIGKILL'));
  page.close();
  rmSync(directory, { recursive: true });
});

let realityKeys;
function keys() {
  if (!realityKeys) {
    const text = execFileSync(xray, ['x25519'], { encoding: 'utf8' });
    const [privateKey, publicKey] = [...text.matchAll(/^[^:]+:\s*(\S+)$/gm)].map((match) => match[1]);
    realityKeys = { privateKey, publicKey };
  }
  return realityKeys;
}
const fingerprint = (name) => new X509Certificate(read(name)).fingerprint256.replaceAll(':', '').toLowerCase();
const check = (config) => checker.check(parseDonation(config));
const vless = (port, query) => `vless://${ID}@${HOST}:${port}?${query}`;
const vmess = (fields) => `vmess://${Buffer.from(JSON.stringify({ add: HOST, id: ID, scy: 'auto', ...fields })).toString('base64')}`;

test('every accepted link type and transport loads a page through the tunnel', options, async () => {
  // Xray trusts its own list of authorities, so the one of this test is pinned.
  const pin = `pcs=${fingerprint('ca.crt')}`;
  const tls = `security=tls&sni=${NAME}&${pin}`;
  const links = {
    tcp: vless(21001, tls),
    ws: vless(21002, `${tls}&type=ws&path=%2Fw`),
    grpc: vless(21003, `${tls}&type=grpc&serviceName=g`),
    xhttp: vless(21004, `${tls}&type=xhttp&path=%2Fx`),
    httpupgrade: vless(21005, `${tls}&type=httpupgrade&path=%2Fh`),
    reality: vless(21011, `security=reality&sni=${NAME}&pbk=${keys().publicKey}&sid=ab&fp=chrome`),
    vmess: vmess({ port: 21006, net: 'ws', path: '/v' }),
    trojan: `trojan://p%2Bw%3A1@${HOST}:21007?sni=${NAME}&${pin}`,
    ss: `ss://${Buffer.from('aes-256-gcm:pw').toString('base64url')}@${HOST}:21008`,
    hysteria2: `hysteria2://pw@${HOST}:21010?sni=${NAME}&${pin.replace('pcs', 'pinSHA256')}`,
  };
  for (const [name, link] of Object.entries(links)) {
    assert.deepEqual(await check(link), { ok: true, country: 'DE' }, name);
  }
});

test('a wrong certificate, a wrong id and a closed port fail', options, async () => {
  const tls = `security=tls&sni=${NAME}`;
  for (const link of [
    vless(21001, tls),
    vless(21001, `${tls}&pcs=${fingerprint('ca.crt')}`).replace(ID, ID.replace('6f', '7f')),
    vless(21099, tls),
  ]) assert.equal((await check(link)).ok, false, link);
});

test('a pinned certificate must match', options, async () => {
  const pin = fingerprint('forged.crt');
  assert.equal((await check(vless(21009, `security=tls&sni=${NAME}&pcs=${pin}`))).ok, true);
  assert.equal((await check(vless(21009, `security=tls&sni=${NAME}&pcs=${'0'.repeat(64)}`))).ok, false);
});

test('OpenVPN passes only with a finished handshake and an accepted login', options, async () => {
  const profile = (password, authority = 'ca') => `client\ndev tun\ndev-type tun\nproto tcp\nremote ${HOST} 21020\nauth-user-pass
<ca>\n${read(`${authority}.crt`)}</ca>\n<auth-user-pass>\nuser\n${password}\n</auth-user-pass>`;
  assert.deepEqual(await check(profile('good')), { ok: true });
  assert.equal((await check(profile('bad'))).ok, false);
  assert.equal((await check(profile('good', 'stranger'))).ok, false);
});

test('a name that leads to a private address is refused', async () => {
  const to = (...addresses) => async () => addresses.map((address) => ({ address }));
  await assert.rejects(publicAddress(HOST, to('10.0.0.1')));
  await assert.rejects(publicAddress(HOST, to('8.8.8.8', '127.0.0.1')));
  await assert.rejects(publicAddress(HOST, to()));
  await assert.rejects(publicAddress(HOST, async () => { throw new Error('ENOTFOUND'); }));
  assert.equal(await publicAddress(HOST, to('2606:4700::1', '8.8.8.8')), '8.8.8.8');
  assert.equal(await publicAddress('[2606:4700::1]'), '2606:4700::1');
});
