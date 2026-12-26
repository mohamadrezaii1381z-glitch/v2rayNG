// Donations on their way in. A configuration from a chat or an email waits in memory, not on disk,
// until its sender has agreed to the consent text; after that every channel is handled alike.
import { randomBytes } from 'node:crypto';
import { CONSENT_VERSION } from './consent.mjs';

const MAX_DRAFTS = 1000;

/** Counts per key in memory only, for one window: keys are never written to disk or logged. */
export class Limiter {
  constructor(limit, windowMs = 10 * 60 * 1000) {
    this.limit = limit;
    this.windowMs = windowMs;
    this.counts = new Map();
  }
  hit(key) {
    if (this.counts.size === 0) setTimeout(() => this.counts.clear(), this.windowMs).unref();
    this.counts.set(key, (this.counts.get(key) ?? 0) + 1);
  }
  exceeded(key) {
    return (this.counts.get(key) ?? 0) >= this.limit;
  }
}

export class Intake {
  constructor({ store, monitor }) {
    this.store = store;
    this.monitor = monitor;
    this.drafts = new Map();
  }

  /** Keeps configurations until consent; returns the token that finds them, or null when full. */
  draft(parsed, channel, lifetimeMs, owner = null) {
    if (this.drafts.size >= MAX_DRAFTS) return null;
    const token = randomBytes(18).toString('base64url');
    this.drafts.set(token, { parsed, channel, owner });
    setTimeout(() => this.drafts.delete(token), lifetimeMs).unref();
    return token;
  }

  find(token, owner = null) {
    const draft = this.drafts.get(token);
    return draft && draft.owner === owner ? draft : null;
  }

  discard(token, owner = null) {
    if (this.find(token, owner)) this.drafts.delete(token);
  }

  /** Call only after every consent was given. Returns { code, added, duplicates } or { error }. */
  submit(parsed, channel, country = '') {
    const result = this.store.add(parsed, { country, channel, consentVersion: CONSENT_VERSION });
    result.ids?.forEach((id) => this.monitor.enqueue(id));
    return result;
  }
}
