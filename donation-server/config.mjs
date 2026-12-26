// Validation of donated configurations. Everything here handles text from strangers: a
// configuration is either rebuilt into a known shape or refused with a reason for the donor.
import { createHash } from 'node:crypto';
import { BlockList, isIP } from 'node:net';

const MAX_LINK = 4096;
const MAX_OVPN = 48 * 1024;

const LINK_SCHEMES = new Set(['vless:', 'trojan:', 'ss:', 'hysteria2:', 'hy2:']);
const INSECURE_KEYS = ['insecure', 'allowInsecure', 'allow_insecure'];
const VMESS_KEYS = [
  'v', 'ps', 'add', 'port', 'id', 'aid', 'scy', 'net', 'type',
  'host', 'path', 'tls', 'sni', 'alpn', 'fp', 'vcn', 'pcs',
];

const privateRanges = new BlockList();
for (const [address, prefix] of [
  ['0.0.0.0', 8], ['10.0.0.0', 8], ['100.64.0.0', 10], ['127.0.0.0', 8], ['169.254.0.0', 16],
  ['172.16.0.0', 12], ['192.0.0.0', 24], ['192.0.2.0', 24], ['192.168.0.0', 16],
  ['198.18.0.0', 15], ['198.51.100.0', 24], ['203.0.113.0', 24], ['224.0.0.0', 3],
]) privateRanges.addSubnet(address, prefix, 'ipv4');
for (const [address, prefix] of [['fc00::', 7], ['fe80::', 10], ['ff00::', 8], ['2001:db8::', 32]]) {
  privateRanges.addSubnet(address, prefix, 'ipv6');
}

export class InvalidConfig extends Error {}

const refuse = (message) => { throw new InvalidConfig(message); };

export function isPublicAddress(address) {
  const family = isIP(address);
  if (family === 4) return !privateRanges.check(address, 'ipv4');
  // Global unicast only: this also drops ::1, :: and IPv4-mapped addresses.
  return family === 6 && /^[23]/.test(address) && !privateRanges.check(address, 'ipv6');
}

function checkHost(raw) {
  const host = String(raw ?? '').replace(/^\[|\]$/g, '').toLowerCase();
  const family = isIP(host);
  if (isPublicAddress(host)) return host;
  const isDomain = host.length <= 253 &&
    /^(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\.)+(?:[a-z]{2,63}|xn--[a-z0-9-]{2,59})$/.test(host);
  const isLocalName = /\.(?:local|localhost|internal|lan|home|test|invalid|example)$/.test(host);
  if (family === 0 && isDomain && !isLocalName) return host;
  return refuse('آدرس سرور باید یک آی‌پی یا دامنهٔ عمومی باشد.');
}

function checkPort(raw) {
  const port = /^\d{1,5}$/.test(String(raw ?? '')) ? Number(raw) : 0;
  return port >= 1 && port <= 65535 ? port : refuse('پورت سرور درست نیست.');
}

const refuseInsecure = () =>
  refuse('در این کانفیگ بررسی گواهی TLS خاموش است (insecure). لطفاً گواهی معتبر بگذارید.');

// Google Play requires the traffic between the phone and the VPN server to be encrypted.
const refuseUnencrypted = () =>
  refuse('اتصال این سرور رمزنگاری نشده است. سروری با رمزنگاری (مثلاً TLS یا Reality) بفرستید.');

const TRANSPORTS = new Set(['tcp', 'ws', 'grpc', 'httpupgrade', 'xhttp']);
// Settings that can lead to another server or that the automatic check cannot follow.
const UNSUPPORTED_KEYS = ['extra', 'fm', 'ech', 'plugin', 'mport'];

function checkTransport(transport) {
  if (transport && !TRANSPORTS.has(transport)) refuse(`نوع اتصال ${transport.slice(0, 20)} پشتیبانی نمی‌شود.`);
}

const SS_CIPHERS = /^(?:aes-(?:128|256)-gcm|x?chacha20(?:-ietf)?-poly1305|2022-blake3-[a-z0-9-]+)$/;

function isEncrypted(url) {
  const security = url.searchParams.get('security') ?? '';
  if (url.protocol === 'vless:') {
    return ['tls', 'reality'].includes(security) || !['', 'none'].includes(url.searchParams.get('encryption') ?? '');
  }
  // The app uses TLS for a trojan link that does not name a security layer.
  if (url.protocol === 'trojan:') return ['', 'tls', 'reality'].includes(security);
  if (url.protocol !== 'ss:') return ['', 'tls'].includes(security); // hysteria2 runs over QUIC
  return SS_CIPHERS.test(shadowsocksUser(url).method.toLowerCase());
}

function decodePercent(text) {
  try {
    return decodeURIComponent(text);
  } catch {
    return text;
  }
}

const userInfo = (url) => decodePercent(url.password ? `${url.username}:${url.password}` : url.username);

function shadowsocksUser(url) {
  const user = userInfo(url);
  const text = url.password ? user : (decodeBase64(user) ?? user);
  const colon = text.indexOf(':');
  return { method: text.slice(0, Math.max(colon, 0)), password: text.slice(colon + 1) };
}

function decodeBase64(text) {
  const compact = text.replace(/\s+/g, '');
  if (!/^[A-Za-z0-9+/_-]+={0,2}$/.test(compact)) return null;
  return Buffer.from(compact, 'base64').toString('utf8');
}

function parseVmess(text) {
  let fields;
  try {
    fields = JSON.parse(decodeBase64(text.slice('vmess://'.length)) ?? '');
  } catch {
    return refuse('لینک vmess خوانده نشد.');
  }
  if (fields === null || typeof fields !== 'object' || Array.isArray(fields)) {
    return refuse('لینک vmess خوانده نشد.');
  }
  if (['1', 'true'].includes(String(fields.insecure ?? fields.allowInsecure ?? ''))) refuseInsecure();
  if (!fields.id) refuse('شناسهٔ کاربر (id) در لینک vmess نیست.');
  if (!fields.tls && ['none', 'zero'].includes(String(fields.scy ?? '').toLowerCase())) refuseUnencrypted();
  checkTransport(fields.net);
  const clean = {};
  for (const key of VMESS_KEYS) {
    if (fields[key] !== undefined && fields[key] !== null) clean[key] = String(fields[key]);
  }
  clean.add = checkHost(fields.add);
  clean.port = String(checkPort(fields.port));
  clean.ps = '';
  return {
    kind: 'xray',
    protocol: 'vmess',
    config: `vmess://${Buffer.from(JSON.stringify(clean)).toString('base64')}`,
    warnings: clean.tls ? [] : ['لایهٔ TLS ندارد'],
  };
}

function parseLink(text) {
  if (text.length > MAX_LINK || /[\s\u0000-\u001f\u007f]/.test(text)) {
    return refuse('فقط یک لینک، بدون فاصله و خط اضافه، وارد کنید.');
  }
  if (/^vmess:\/\//i.test(text)) return parseVmess(text);
  let url;
  try {
    url = new URL(text);
  } catch {
    return refuse('لینک خوانده نشد.');
  }
  if (!LINK_SCHEMES.has(url.protocol)) {
    return refuse('این نوع کانفیگ پشتیبانی نمی‌شود. vless، vmess، trojan، ss، hysteria2 یا متن ovpn بفرستید.');
  }
  checkHost(url.hostname);
  checkPort(url.port);
  if (!url.username) refuse('شناسه یا رمز سرور در لینک نیست.');
  if (INSECURE_KEYS.some((key) => ['1', 'true'].includes(url.searchParams.get(key) ?? ''))) refuseInsecure();
  checkTransport(url.searchParams.get('type'));
  const unsupported = UNSUPPORTED_KEYS.find((key) => url.searchParams.get(key));
  if (unsupported) refuse(`گزینهٔ ${unsupported} در لینک پشتیبانی نمی‌شود.`);
  if (!isEncrypted(url)) refuseUnencrypted();
  // The donor's own label is dropped: it is free text that would otherwise reach every user.
  const hashAt = text.indexOf('#');
  const link = hashAt < 0 ? text : text.slice(0, hashAt);
  if (/[^\x21-\x7e]/.test(link)) refuse('لینک نویسهٔ نامعتبر دارد. آن را دوباره کامل کپی کنید.');
  return {
    kind: 'xray',
    protocol: url.protocol.slice(0, -1),
    config: link,
    warnings: [],
  };
}

const OVPN_BLOCKS = ['ca', 'cert', 'key', 'tls-auth', 'tls-crypt', 'tls-crypt-v2', 'extra-certs', 'auth-user-pass'];
const OVPN_FILE_OPTIONS = new Set([...OVPN_BLOCKS, 'pkcs12']);
const OVPN_REFUSED = new Set([
  'secret', 'fragment', 'http-proxy', 'socks-proxy', 'pkcs11-id', 'static-challenge', 'server',
  'mode', 'tls-server',
]);
const OVPN_CIPHER_OPTIONS = new Set(['cipher', 'data-ciphers', 'data-ciphers-fallback', 'ncp-ciphers', 'tls-cipher']);
const OVPN_KEPT = new Set([
  'client', 'tls-client', 'pull', 'dev', 'dev-type', 'nobind', 'float', 'cipher', 'data-ciphers',
  'data-ciphers-fallback', 'ncp-ciphers', 'auth', 'remote-cert-tls', 'verify-x509-name',
  'tls-version-min', 'tls-cipher', 'tls-ciphersuites', 'key-direction', 'reneg-sec', 'keepalive',
  'ping', 'ping-restart', 'comp-lzo', 'compress', 'tun-mtu', 'mssfix', 'explicit-exit-notify',
  'remote-random', 'persist-key', 'persist-tun', 'resolv-retry', 'topology', 'proto', 'port', 'rport',
]);

/** Mirrors OpenVpnConfigSanitizer in the app, so a donor hears about a problem before review. */
function parseOvpn(text) {
  if (text.length > MAX_OVPN) refuse('فایل ovpn بیش از حد بزرگ است.');
  const options = [];
  const blocks = new Map();
  let remotes = 0;
  let needsPassword = false;
  const lines = text.split(/\r\n|\r|\n/).map((line) => line.trim());
  for (let i = 0; i < lines.length; i++) {
    const line = lines[i];
    if (!line || line.startsWith('#') || line.startsWith(';')) continue;
    const open = /^<([a-z0-9-]+)>$/i.exec(line);
    if (open) {
      const name = open[1].toLowerCase();
      const end = lines.findIndex((other, at) => at > i && other.toLowerCase() === `</${name}>`);
      if (end < 0) refuse('فایل ovpn ناقص است.');
      if (name === 'connection') refuse('بخش <connection> پشتیبانی نمی‌شود.');
      if (OVPN_BLOCKS.includes(name)) blocks.set(name, lines.slice(i + 1, end).filter(Boolean));
      i = end;
      continue;
    }
    const [option, ...args] = line.split(/\s+/);
    const name = option.toLowerCase().replace(/^--/, '');
    if (name === 'remote') {
      checkHost(args[0]);
      if (args[1] !== undefined) checkPort(args[1]);
      options.push(['remote', ...args.slice(0, 3)].join(' '));
      remotes++;
    } else if (name === 'auth-user-pass' && args.length === 0) {
      needsPassword = true;
      options.push(name);
    } else if (OVPN_FILE_OPTIONS.has(name)) {
      if (args[0] !== '[inline]') refuse('گواهی‌ها و کلیدها باید داخل خود فایل ovpn باشند، نه در فایل جدا.');
    } else if (OVPN_REFUSED.has(name)) {
      refuse(`گزینهٔ ${name} پشتیبانی نمی‌شود.`);
    } else if (OVPN_KEPT.has(name)) {
      if ((name === 'dev' || name === 'dev-type') && !/^tun/i.test(args[0] ?? '')) refuse('فقط حالت tun پشتیبانی می‌شود.');
      if (name === 'auth' && /^none$/i.test(args[0] ?? '')) refuseUnencrypted();
      if (OVPN_CIPHER_OPTIONS.has(name) && /(?:^|[:-])(?:none|e?null)(?:$|[:-])/i.test(args[0] ?? '')) refuseUnencrypted();
      options.push([name, ...args].join(' '));
    }
  }
  if (remotes === 0) refuse('آدرس سرور (remote) در فایل ovpn نیست.');
  if (!blocks.get('ca')?.length) refuse('گواهی CA داخل فایل ovpn نیست.');
  if (needsPassword && (blocks.get('auth-user-pass')?.length ?? 0) < 2) {
    refuse('این فایل رمز جدا می‌خواهد. نام کاربری و رمز را داخل بخش <auth-user-pass> بگذارید.');
  }
  const body = [...blocks].flatMap(([name, content]) => [`<${name}>`, ...content, `</${name}>`]);
  return { kind: 'openvpn', protocol: 'openvpn', config: [...options, ...body, ''].join('\n'), warnings: [] };
}

/** Returns { kind, protocol, config, warnings, fingerprint } or throws InvalidConfig. */
export function parseDonation(raw) {
  const text = String(raw ?? '').replace(/^\uFEFF/, '').trim();
  if (!text) refuse('کانفیگ سرور را وارد کنید.');
  const parsed = /^\s*remote\s/m.test(text) ? parseOvpn(text) : parseLink(text);
  return { ...parsed, fingerprint: createHash('sha256').update(parsed.config).digest('hex') };
}

const LINKS = /(?<![a-z0-9])(?:vless|vmess|trojan|ss|hysteria2|hy2):\/\/[^\s<>"'`]+/gi;
export const MAX_PER_MESSAGE = 10;

/** Finds the configurations in a chat message, an email or a file. Never throws for bad ones. */
export function parseMessage(texts) {
  const parsed = new Map();
  const errors = new Set();
  const candidates = texts.flatMap((text) => /^\s*remote\s/m.test(text) ? [text] : text.match(LINKS) ?? []);
  for (const candidate of candidates.slice(0, MAX_PER_MESSAGE)) {
    try {
      const donation = parseDonation(candidate);
      parsed.set(donation.fingerprint, donation);
    } catch (error) {
      if (!(error instanceof InvalidConfig)) throw error;
      errors.add(error.message);
    }
  }
  if (candidates.length > MAX_PER_MESSAGE) errors.add(`در هر پیام حداکثر ${MAX_PER_MESSAGE} کانفیگ بررسی می‌شود.`);
  return { parsed: [...parsed.values()], errors: [...errors] };
}

/** Parts of a stored link, in the names that vless links use. */
export function readLink(config) {
  if (config.startsWith('vmess://')) {
    const { add, port, id, scy, net, type, host, path, tls, sni, alpn, fp, vcn, pcs } =
      JSON.parse(Buffer.from(config.slice('vmess://'.length), 'base64').toString('utf8'));
    const grpc = net === 'grpc';
    return {
      protocol: 'vmess', host: add, port: Number(port), user: id, method: scy || 'auto',
      params: {
        type: net, headerType: type, host, path, security: tls, sni, alpn, fp, vcn, pcs, mode: type,
        ...(grpc && { serviceName: path, authority: host }),
      },
    };
  }
  const url = new URL(config);
  const protocol = url.protocol === 'hy2:' ? 'hysteria2' : url.protocol.slice(0, -1);
  const { method, password } = protocol === 'ss' ? shadowsocksUser(url) : { password: userInfo(url) };
  // A plus sign is itself here, as in the app, not a space.
  const params = Object.fromEntries(new URLSearchParams(url.search.replaceAll('+', '%2B')));
  if (params.security === 'none') delete params.security;
  return { protocol, host: url.hostname, port: Number(url.port), user: password, method, params };
}

/** Adds the neutral public name to a stored Xray link. */
export function withName(config, name) {
  if (!config.startsWith('vmess://')) return `${config}#${encodeURIComponent(name)}`;
  const fields = JSON.parse(Buffer.from(config.slice('vmess://'.length), 'base64').toString('utf8'));
  return `vmess://${Buffer.from(JSON.stringify({ ...fields, ps: name })).toString('base64')}`;
}
