// Automatic check of a donated server: connect to it the way the app would and see that it works.
// Xray links: a page is loaded through the tunnel. OpenVPN: the handshake and login must complete.
import { execFile, spawn } from 'node:child_process';
import { lookup } from 'node:dns/promises';
import { mkdtemp, rm, writeFile } from 'node:fs/promises';
import { connect, createServer, isIP } from 'node:net';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { setTimeout as sleep } from 'node:timers/promises';
import { promisify } from 'node:util';
import { isPublicAddress, readLink } from './config.mjs';

const run = promisify(execFile);
const PAGE_TIMEOUT_S = 20;
const OPENVPN_TIMEOUT_MS = 30_000;

/** A failure that is about the donated server, with a reason for the reviewer. */
class CheckFailed extends Error {}

/** The tools get no other variable, so that the bot token and passwords stay out of them. */
const toolEnv = () => {
  const { PATH, SSL_CERT_FILE } = process.env;
  return { PATH, ...(SSL_CERT_FILE && { SSL_CERT_FILE }) };
};

/** Resolves once and connects to that address, so a name cannot point elsewhere afterwards. */
export async function publicAddress(host, resolve = lookup) {
  const name = host.replace(/^\[|\]$/g, '');
  let found;
  try {
    found = isIP(name) ? [{ address: name }] : await resolve(name, { all: true });
  } catch {
    throw new CheckFailed('دامنهٔ سرور پیدا نشد');
  }
  if (!found.length) throw new CheckFailed('دامنهٔ سرور پیدا نشد');
  if (!found.every(({ address }) => isPublicAddress(address))) {
    throw new CheckFailed('دامنهٔ سرور به یک آدرس داخلی می‌رسد');
  }
  return (found.find(({ address }) => isIP(address) === 4) ?? found[0]).address;
}

/** Outbound for Xray, with the same choices as CoreOutboundBuilder in the app. */
export function xrayOutbound(link, address) {
  const { protocol, host: server, port, user, method, params } = readLink(link);
  const get = (key) => params[key] || undefined;
  const network = protocol === 'hysteria2' ? 'hysteria' : get('type') ?? 'tcp';
  const host = get('host');
  const path = get('path') ?? '/';
  const security = get('security') ?? (['trojan', 'hysteria2'].includes(protocol) ? 'tls' : undefined);
  const stream = { network };
  if (network === 'tcp' && get('headerType') === 'http') {
    const list = (text) => text?.split(',').map((part) => part.trim()).filter(Boolean);
    stream.tcpSettings = {
      header: { type: 'http', request: { path: list(path), headers: host ? { Host: list(host) } : {} } },
    };
  } else if (network === 'ws') stream.wsSettings = { host, path };
  else if (network === 'httpupgrade') stream.httpupgradeSettings = { host, path };
  else if (network === 'xhttp') stream.xhttpSettings = { host, path, mode: get('mode') };
  else if (network === 'grpc') {
    stream.grpcSettings = {
      serviceName: get('serviceName') ?? '', authority: get('authority'), multiMode: get('mode') === 'multi',
    };
  } else if (network === 'hysteria') {
    stream.hysteriaSettings = { version: 2, auth: user };
    if (get('obfs-password')) {
      stream.finalmask = { udp: [{ type: 'salamander', settings: { password: get('obfs-password') } }] };
    }
  }
  if (security) {
    const isName = (name) => name && !isIP(name.replace(/^\[|\]$/g, ''));
    const fallback = network === 'grpc' ? get('authority') : host;
    const serverName = get('sni') ?? [fallback, server].find(isName);
    stream.security = security;
    stream[`${security}Settings`] = security === 'reality' ? {
      serverName, fingerprint: get('fp') ?? 'chrome', publicKey: get('pbk'), shortId: get('sid'),
      spiderX: get('spx'), mldsa65Verify: get('pqv'),
    } : {
      serverName,
      fingerprint: get('fp'),
      alpn: network === 'hysteria' ? ['h3'] : get('alpn')?.split(','),
      verifyPeerCertByName: get('vcn'),
      pinnedPeerCertSha256: get('pcs') ?? get('pinSHA256'),
    };
  }
  const settings = { address, port };
  if (protocol === 'vless') Object.assign(settings, { id: user, encryption: get('encryption') ?? 'none', flow: get('flow') });
  if (protocol === 'vmess') Object.assign(settings, { id: user, security: method });
  if (protocol === 'trojan') settings.password = user;
  if (protocol === 'ss') Object.assign(settings, { method, password: user });
  if (protocol === 'hysteria2') settings.version = 2;
  const names = { ss: 'shadowsocks', hysteria2: 'hysteria' };
  return { protocol: names[protocol] ?? protocol, settings, streamSettings: stream };
}

async function freePort() {
  const server = createServer();
  await new Promise((resolve, reject) => server.once('error', reject).listen(0, '127.0.0.1', resolve));
  const { port } = server.address();
  await new Promise((resolve) => server.close(resolve));
  return port;
}

async function waitForPort(port, child) {
  for (let i = 0; i < 100 && child.exitCode === null; i++) {
    const open = await new Promise((resolve) => {
      const socket = connect(port, '127.0.0.1');
      socket.once('connect', () => { socket.destroy(); resolve(true); });
      socket.once('error', () => resolve(false));
    });
    if (open) return;
    await sleep(100);
  }
  throw new CheckFailed('هستهٔ Xray این کانفیگ را قبول نکرد');
}

async function stop(child) {
  if (child.exitCode !== null || child.signalCode !== null || !child.pid) return;
  const ended = new Promise((resolve) => child.once('close', resolve));
  child.kill('SIGKILL');
  await ended;
}

export class Checker {
  /** `resolve` is replaced in tests only, where every server runs on this machine. */
  constructor({ xray = 'xray', openvpn = 'openvpn', url = 'https://www.cloudflare.com/cdn-cgi/trace', address = publicAddress } = {}) {
    Object.assign(this, { xray, openvpn, url, address });
  }

  /** Stops the start when a tool is missing; otherwise every server would look broken. */
  async verifyTools() {
    await run(this.xray, ['version'], { env: toolEnv() });
    await run('curl', ['--version'], { env: toolEnv() });
    // This command exits with 1 in OpenVPN 2.x.
    await run(this.openvpn, ['--version'], { env: toolEnv() }).catch((error) => {
      if (error.code !== 1) throw error;
    });
  }

  async load(proxyArguments) {
    // Without -k: a server that replaces the page's certificate fails here.
    const { stdout } = await run('curl', ['-q', '-sS', '--fail', '--max-time', `${PAGE_TIMEOUT_S}`,
      '--max-filesize', '65536', ...proxyArguments, this.url], { env: toolEnv() });
    return stdout;
  }

  /** False when this machine itself is offline, so that no server is blamed for it. */
  async isOnline() {
    return this.load([]).then(() => true, () => false);
  }

  /** Returns { ok, reason, country }; country is where a website sees the visitor, when known. */
  async check({ kind, config }) {
    try {
      return kind === 'openvpn' ? await this.checkOpenVpn(config) : await this.checkXray(config);
    } catch (error) {
      if (error instanceof CheckFailed) return { ok: false, reason: error.message };
      throw error;
    }
  }

  async checkXray(config) {
    const outbound = xrayOutbound(config, await this.address(readLink(config).host));
    const port = await freePort();
    const child = spawn(this.xray, ['run', '-c', 'stdin:'], { env: toolEnv(), stdio: ['pipe', 'ignore', 'ignore'] });
    const failed = new Promise((_, reject) => child.once('error', reject));
    failed.catch(() => {});
    try {
      child.stdin.on('error', () => {});
      child.stdin.end(JSON.stringify({
        log: { loglevel: 'none' },
        inbounds: [{ listen: '127.0.0.1', port, protocol: 'http' }],
        outbounds: [outbound],
      }));
      await Promise.race([waitForPort(port, child), failed]);
      const page = await this.load(['--proxy', `http://127.0.0.1:${port}`, '--noproxy', ''])
        .catch(() => { throw new CheckFailed('از داخل تونل هیچ سایتی باز نشد'); });
      const country = /^loc=([A-Z]{2})$/m.exec(page)?.[1];
      return { ok: true, ...(country && country !== 'XX' && { country }) };
    } finally {
      await stop(child);
    }
  }

  async checkOpenVpn(config) {
    const lines = [];
    for (const line of config.split('\n')) {
      const [option, host, ...rest] = line.split(' ');
      if (option === 'dev-type') continue; // it would turn the null device below into a real one
      lines.push(option === 'remote' ? ['remote', await this.address(host), ...rest].join(' ') : line);
    }
    const cipher = /^cipher (\S+)$/m.exec(config)?.[1];
    const directory = await mkdtemp(join(tmpdir(), 'donation-check-'));
    let child;
    try {
      const file = join(directory, 'client.ovpn');
      await writeFile(file, lines.join('\n'), { mode: 0o600 });
      // No tunnel device, address or route: only the handshake and login run, without root.
      child = spawn(this.openvpn, ['--config', file, '--dev', 'null', '--ifconfig-noexec',
        '--route-noexec', '--script-security', '0', '--connect-retry-max', '1', '--connect-timeout', '10',
        '--auth-nocache', '--verb', '3', '--data-ciphers',
        'AES-256-GCM:AES-128-GCM:CHACHA20-POLY1305:AES-256-CBC:AES-128-CBC',
        ...(cipher ? ['--data-ciphers-fallback', cipher] : [])],
      { cwd: directory, env: toolEnv(), stdio: ['ignore', 'pipe', 'ignore'] });
      const done = await new Promise((resolve, reject) => {
        let output = '';
        const timer = setTimeout(() => resolve(false), OPENVPN_TIMEOUT_MS);
        child.stdout.on('data', (chunk) => {
          output += chunk;
          if (output.includes('Initialization Sequence Completed')) { clearTimeout(timer); resolve(true); }
        });
        child.once('error', (error) => { clearTimeout(timer); reject(error); });
        child.once('close', () => { clearTimeout(timer); resolve(false); });
      });
      if (!done) throw new CheckFailed('اتصال OpenVPN کامل نشد');
      return { ok: true };
    } finally {
      if (child) await stop(child);
      await rm(directory, { recursive: true, force: true });
    }
  }
}
