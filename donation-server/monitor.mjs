// Runs the automatic check for new donations at once and for all of them every few hours.
const ROUND_MS = 6 * 60 * 60 * 1000;
const WORKERS = 4;

export class Monitor {
  /** With `autoPublish` a server that passes its first check is published without a reviewer. */
  constructor({ store, checker, autoPublish = false }) {
    Object.assign(this, { store, checker, autoPublish });
    this.queue = new Set();
    this.workers = 0;
  }

  start() {
    this.round();
    setInterval(() => this.round(), ROUND_MS).unref();
  }

  round() {
    this.store.state.donations.forEach(({ id }) => this.enqueue(id));
  }

  enqueue(id) {
    this.queue.add(id);
    if (this.workers < WORKERS) this.running = Promise.all([this.running, this.work()]);
  }

  async work() {
    this.workers++;
    try {
      for (const id of this.queue) {
        this.queue.delete(id);
        await this.checkOne(id);
      }
    } finally {
      this.workers--;
    }
  }

  async checkOne(id) {
    const donation = this.store.get(id);
    if (!donation) return;
    try {
      const result = await this.checker.check(donation);
      // Our own outage must not count against the server.
      if (!result.ok && !await this.checker.isOnline()) return;
      this.store.recordCheck(id, result);
      if (result.ok && this.autoPublish) this.store.approve(id);
    } catch (error) {
      // The code only: a message could quote the configuration.
      console.error('check could not run:', error.code ?? error.name);
    }
  }
}
