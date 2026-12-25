// Donations in one JSON file. One process owns the file; every change is written to a temporary
// file first and renamed, so a crash leaves either the old or the new list.
import { createHash, randomBytes, randomUUID } from 'node:crypto';
import { chmodSync, existsSync, mkdirSync, readFileSync, renameSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';
import { withName } from './config.mjs';

export const MAX_PENDING = 500;
const MAX_XRAY = 500;
// OpenVpnFeedParser keeps at most this many servers.
const MAX_OPENVPN = 300;
// Failed checks in a row; one check every six hours.
const HIDE_AFTER = 3;
const DROP_PENDING_AFTER = 12;
const DROP_APPROVED_AFTER = 120;

const sha256 = (text) => createHash('sha256').update(text).digest('hex');
const countryNames = new Intl.DisplayNames(['en'], { type: 'region' });

export class Store {
  constructor(directory) {
    mkdirSync(directory, { recursive: true, mode: 0o700 });
    this.path = join(directory, 'donations.json');
    this.state = existsSync(this.path)
      ? JSON.parse(readFileSync(this.path, 'utf8'))
      : { nextNumber: 1, donations: [], receipts: [] };
    this.rebuildFeeds();
  }

  commit(state) {
    const temporary = `${this.path}.tmp`;
    writeFileSync(temporary, JSON.stringify(state), { mode: 0o600 });
    chmodSync(temporary, 0o600);
    renameSync(temporary, this.path);
    this.state = state;
    this.rebuildFeeds();
  }

  list(status) {
    return this.state.donations.filter((donation) => donation.status === status);
  }

  get(id) {
    return this.state.donations.find((donation) => donation.id === id);
  }

  /**
   * Stores the configurations of one donor under one removal code.
   * Returns { code, ids, duplicates }, or { error } when nothing was stored.
   */
  add(parsed, { country, channel, consentVersion }) {
    const known = new Set(this.state.donations.map((other) => other.fingerprint));
    const fresh = parsed.filter((item) => !known.has(item.fingerprint));
    if (!fresh.length) return { error: 'duplicate' };
    if (this.list('pending').length + fresh.length > MAX_PENDING) return { error: 'full' };
    const code = randomBytes(18).toString('base64url');
    const submittedAt = new Date().toISOString();
    const donations = fresh.map((item, index) => ({
      id: randomUUID(),
      number: this.state.nextNumber + index,
      status: 'pending',
      kind: item.kind,
      protocol: item.protocol,
      config: item.config,
      warnings: item.warnings,
      fingerprint: item.fingerprint,
      country,
      channel,
      consentVersion,
      submittedAt,
      removalHash: sha256(code),
    }));
    this.commit({
      ...this.state,
      nextNumber: this.state.nextNumber + donations.length,
      donations: [...this.state.donations, ...donations],
    });
    return { code, ids: donations.map(({ id }) => id), duplicates: parsed.length - fresh.length };
  }

  update(id, change) {
    this.commit({
      ...this.state,
      donations: this.state.donations.map((donation) => donation.id === id ? { ...donation, ...change(donation) } : donation),
    });
  }

  /** Publishes a server whose latest automatic check passed. Others stay as they are. */
  approve(id) {
    const donation = this.get(id);
    if (donation?.status !== 'pending' || !donation.check?.ok) return false;
    this.update(id, () => ({ status: 'approved', approvedAt: new Date().toISOString() }));
    return true;
  }

  /** Saves a check result. A server that keeps failing leaves the lists first and is then deleted. */
  recordCheck(id, { ok, reason = '', country }) {
    const donation = this.get(id);
    if (!donation) return;
    const failures = ok ? 0 : (donation.check?.failures ?? 0) + 1;
    if (failures >= (donation.status === 'pending' ? DROP_PENDING_AFTER : DROP_APPROVED_AFTER)) {
      this.removeById(id);
      return;
    }
    this.update(id, () => ({
      check: { ok, reason, failures, at: new Date().toISOString() },
      ...(country && { country }),
    }));
  }

  /**
   * Rejected, removed and withdrawn servers are deleted, not kept with a flag. For one that was
   * public, a receipt without the configuration stays as proof that its donor had agreed.
   */
  remove(matches) {
    const kept = this.state.donations.filter((donation) => !matches(donation));
    if (kept.length === this.state.donations.length) return false;
    const removedAt = new Date().toISOString();
    const receipts = this.state.donations
      .filter((donation) => donation.status === 'approved' && matches(donation))
      .map(({ fingerprint, channel, consentVersion, submittedAt }) => ({
        fingerprint, channel, consentVersion, submittedAt, removedAt,
      }));
    this.commit({ ...this.state, donations: kept, receipts: [...this.state.receipts, ...receipts] });
    return true;
  }

  removeById(id) {
    return this.remove((donation) => donation.id === id);
  }

  removeByCode(code) {
    const hash = sha256(String(code).trim());
    return this.remove((donation) => donation.removalHash === hash);
  }

  rebuildFeeds() {
    const newestFirst = this.list('approved').filter((d) => d.check.failures < HIDE_AFTER)
      .sort((a, b) => b.number - a.number);
    const links = newestFirst.filter((d) => d.kind === 'xray').slice(0, MAX_XRAY)
      .map((d) => withName(d.config, `${publicCountry(d.country)} ${d.number}`));
    // The column names are the ones OpenVpnFeedParser looks for. '*end' tells the app that an
    // empty list is intended, so the last withdrawn server also leaves phones.
    const rows = newestFirst.filter((d) => d.kind === 'openvpn').slice(0, MAX_OPENVPN)
      .map((d) => [
        d.number,
        `${publicCountry(d.country)} ${d.number}`.replaceAll(',', ' '),
        d.country,
        Buffer.from(d.config).toString('base64'),
      ].join(','));
    const make = (body) => ({ body, etag: `"${sha256(body).slice(0, 32)}"` });
    this.feeds = {
      xray: make(Buffer.from(links.join('\n')).toString('base64')),
      openvpn: make(['#Score,CountryLong,CountryShort,OpenVPN_ConfigData_Base64', ...rows, '*end', ''].join('\n')),
    };
  }
}

function publicCountry(code) {
  return code ? countryNames.of(code) : 'Server';
}
