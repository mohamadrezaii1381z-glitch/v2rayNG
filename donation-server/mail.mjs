// Mailbox: answers an email that holds configurations with a link to the consent page, then deletes
// the email. Nothing is stored or published from an email alone.
import { ImapFlow } from 'imapflow';
import { simpleParser } from 'mailparser';
import { createTransport } from 'nodemailer';
import { parseMessage } from './config.mjs';
import { PUBLISHER } from './consent.mjs';
import { Limiter } from './intake.mjs';

const POLL_MS = 60_000;
const DRAFT_MS = 48 * 60 * 60 * 1000;
const KEEP_MS = 30 * 24 * 60 * 60 * 1000;
const MAX_MESSAGE = 1024 * 1024;
const MAX_ATTACHMENT = 48 * 1024;
const REPLIES_PER_SENDER = 3;
const REPLIES_PER_WINDOW = 60;

/**
 * True when our own mail provider confirmed (DMARC) that the visible sender is real. Without this,
 * strangers could make us send mail to any address. The provider adds its header at the top.
 */
export function isAuthenticated(headerLines, authId) {
  const line = headerLines.find(({ key }) => key === 'authentication-results')?.line ?? '';
  const [server, ...results] = line.replace(/^[^:]*:/, '').replace(/"[^"]*"|\([^()]*\)/g, '').split(';');
  return server.trim().split(/\s/)[0].toLowerCase() === authId.toLowerCase() &&
    results.some((result) => /^\s*dmarc\s*=\s*pass(?:\s|$)/i.test(result));
}

function isAutomatic({ headers }) {
  const submitted = headers.get('auto-submitted');
  return (submitted && submitted !== 'no') || headers.has('list-id') || headers.has('list') ||
    /^(?:bulk|list|junk)$/i.test(headers.get('precedence') ?? '');
}

export class MailIntake {
  constructor({ mailbox, intake, address, authId, publicUrl }) {
    Object.assign(this, { mailbox, intake, address: address.toLowerCase(), authId, publicUrl: publicUrl.replace(/\/+$/, '') });
    this.perSender = new Limiter(REPLIES_PER_SENDER, 60 * 60 * 1000);
    this.total = new Limiter(REPLIES_PER_WINDOW, 60 * 60 * 1000);
  }

  start() {
    const next = async () => {
      await this.poll();
      setTimeout(next, POLL_MS).unref();
    };
    next();
  }

  async poll() {
    try {
      await this.mailbox.visit((mail) => this.handle(mail), new Date(Date.now() - KEEP_MS));
    } catch (error) {
      // The code only: messages of the mail libraries can quote addresses.
      console.error('mailbox failed:', error.code ?? error.name);
    }
  }

  /** Returns true when the email is dealt with and must be deleted; others wait for a person. */
  async handle(mail) {
    const senders = mail.from?.value ?? [];
    const sender = senders.length === 1 ? senders[0].address?.toLowerCase() : null;
    if (!sender || sender === this.address || isAutomatic(mail)) return false;
    if (!isAuthenticated(mail.headerLines, this.authId)) return false;
    const attached = mail.attachments
      .filter(({ filename, size }) => /\.(?:ovpn|conf|txt)$/i.test(filename ?? '') && size <= MAX_ATTACHMENT)
      .map(({ content }) => content.toString('utf8'));
    const { parsed, errors } = parseMessage([mail.text ?? '', ...attached]);
    if (!parsed.length && !errors.length) return false;
    if (this.perSender.exceeded(sender) || this.total.exceeded('all')) return false;

    const token = parsed.length ? this.intake.draft(parsed, 'email', DRAFT_MS) : null;
    if (parsed.length && !token) return false;
    this.perSender.hit(sender);
    this.total.hit('all');
    await this.mailbox.send({
      from: { name: 'HardVPN', address: this.address },
      to: sender,
      subject: 'سرور اهدایی شما به HardVPN',
      text: this.reply(parsed.length, errors, token),
      inReplyTo: mail.messageId,
      references: mail.messageId,
      headers: { 'Auto-Submitted': 'auto-replied' },
    });
    return true;
  }

  reply(count, errors, token) {
    return [
      'سلام، ایمیلت رسید.',
      ...errors.map((error) => `رد شد: ${error}`),
      ...(token ? [
        '',
        `${count} کانفیگ خوانده شد. هنوز چیزی ذخیره یا منتشر نشده است.`,
        'برای اهدا، این صفحه را باز کن، متن رضایت را بخوان و تأیید کن. لینک ۴۸ ساعت کار می‌کند:',
        `${this.publicUrl}/confirm?t=${token}`,
        'بعد از تأیید یک کد حذف می‌گیری که با آن هر وقت بخواهی سرورت را پس می‌گیری.',
        '',
        'اگر تو این ایمیل را نفرستاده‌ای، کاری لازم نیست.',
      ] : []),
      '',
      'ایمیل تو از صندوق ما حذف می‌شود و آدرست ذخیره نمی‌شود.',
      `HardVPN · ${PUBLISHER} · hardvpn.net`,
    ].join('\n');
  }
}

/** Real mailbox over IMAP and SMTP, both encrypted. `options` changes the ports in tests only. */
export function connectMailbox({ address, password, imapHost, smtpHost, options = {} }) {
  const auth = { user: address, pass: password };
  const smtp = createTransport({ host: smtpHost, port: 465, secure: true, auth, ...options.smtp });
  return {
    send: (mail) => smtp.sendMail(mail),

    /** Shows every unread email to `handle` once, and deletes what is older than `oldest`. */
    async visit(handle, oldest) {
      const imap = new ImapFlow({ host: imapHost, port: 993, secure: true, auth, logger: false, ...options.imap });
      imap.on('error', () => {}); // the running command rejects as well
      await imap.connect();
      try {
        const lock = await imap.getMailboxLock('INBOX');
        try {
          const uid = { uid: true };
          const old = await imap.search({ before: oldest }, uid);
          if (old.length) await imap.messageDelete(old, uid);
          for (const id of await imap.search({ seen: false }, uid)) {
            const { size } = await imap.fetchOne(id, { size: true }, uid);
            const done = size <= MAX_MESSAGE &&
              await handle(await simpleParser((await imap.fetchOne(id, { source: true }, uid)).source));
            if (done) await imap.messageDelete(id, uid);
            else await imap.messageFlagsAdd(id, ['\\Seen'], uid);
          }
        } finally {
          lock.release();
        }
      } finally {
        await imap.logout().catch(() => imap.close());
      }
    },
  };
}
