// The mail intake with made-up emails. The last test uses real IMAP and SMTP against GreenMail, a
// test mail server, when GREENMAIL_JAR names its standalone jar.
import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import { mkdtempSync, readFileSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { after, before, test } from 'node:test';
import { setTimeout as sleep } from 'node:timers/promises';
import { simpleParser } from 'mailparser';
import { CONSENTS } from './consent.mjs';
import { Intake } from './intake.mjs';
import { MailIntake, connectMailbox } from './mail.mjs';
import { createApp } from './server.mjs';
import { Store } from './store.mjs';

const ADDRESS = 'servers@hardvpn-test.net';
const DONOR = 'donor@example.org';
const LINK = 'vless://6f1c1e0a-5a3b-4a53-9a53-3b0f6a0d7a11@de.hardvpn-test.net:443?security=reality&pbk=k&sni=a.com';
const PASSED = `mx.provider.test; spf=pass; dkim=pass; dmarc=pass (p=REJECT) header.from=example.org`;

let directory; let store; let intake; let server; let base;
before(async () => {
  directory = mkdtempSync(join(tmpdir(), 'mail-'));
  store = new Store(directory);
  intake = new Intake({ store, monitor: { enqueue() {} } });
  server = createApp({ store, intake, adminPassword: 'correct-horse-battery', contacts: { email: ADDRESS, bot: 'HardTestBot' } });
  await new Promise((resolve) => server.listen(0, '127.0.0.1', resolve));
  base = `http://127.0.0.1:${server.address().port}`;
});
after(() => {
  server.close();
  rmSync(directory, { recursive: true });
});

const service = (mailbox) => new MailIntake({ mailbox, intake, address: ADDRESS, authId: 'mx.provider.test', publicUrl: 'https://donate.test/' });
const source = (body, { results = PASSED, from = DONOR, extra = '' } = {}) =>
  `${results ? `Authentication-Results: ${results}\r\n` : ''}${extra}From: ${from}\r\nTo: ${ADDRESS}\r\nMessage-ID: <1@example.org>\r\nSubject: s\r\nContent-Type: text/plain; charset=utf-8\r\n\r\n${body}`;
const tokenIn = (text) => /https:\/\/donate\.test\/confirm\?t=(\S+)/.exec(text)[1];
const confirm = (token, fields) => fetch(`${base}/confirm`, { method: 'POST', headers: { Origin: base }, body: new URLSearchParams({ t: token, ...fields }) });
const agreed = Object.fromEntries(Object.keys(CONSENTS).map((key) => [key, 'yes']));

test('an email is only stored after consent on the page, without the address', async () => {
  const sent = [];
  const mail = service({ send: async (message) => sent.push(message) });
  assert.equal(await mail.handle(await simpleParser(source(`hello\r\n${LINK}\r\n`))), true);
  assert.equal(sent[0].to, DONOR);
  assert.equal(sent[0].headers['Auto-Submitted'], 'auto-replied');
  assert.equal(store.list('pending').length, 0);

  const token = tokenIn(sent[0].text);
  const page = await (await fetch(`${base}/confirm?t=${token}`)).text();
  assert.match(page, /<li>vless<\/li>/);
  assert.equal(store.list('pending').length, 0, 'opening the link is not consent');
  assert.equal((await confirm(token, { ...agreed, risk: '' })).status, 400);
  assert.equal(store.list('pending').length, 0);

  const done = await confirm(token, { ...agreed, country: 'DE' });
  assert.equal(done.status, 200);
  const [donation] = store.list('pending');
  assert.deepEqual([donation.channel, donation.country], ['email', 'DE']);
  assert.ok(!readFileSync(join(directory, 'donations.json'), 'utf8').includes(DONOR));
  assert.equal((await confirm(token, agreed)).status, 404);
  const code = /<code>([^<]+)<\/code>/.exec(await done.text())[1];
  assert.equal(store.removeByCode(code), true);
});

test('unconfirmed senders, automatic mail and our own address get no answer', async () => {
  const mail = service({ send: () => assert.fail('must not answer') });
  for (const options of [
    { results: '' },
    { results: 'mx.provider.test; spf=pass; dmarc=fail' },
    { results: 'evil.test; dmarc=pass' },
    { results: 'mx.provider.test; spf=fail smtp.mailfrom="; dmarc=pass ;"@evil.test; dmarc=none' },
    { results: `mx.provider.test; dmarc=fail\r\nAuthentication-Results: ${PASSED}` },
    { extra: 'Auto-Submitted: auto-generated\r\n' }, { extra: 'Precedence: bulk\r\n' }, { extra: 'List-Id: <a.b>\r\n' },
    { from: ADDRESS }, { from: `${DONOR}, other@example.org` },
  ]) assert.equal(await mail.handle(await simpleParser(source(LINK, options))), false, JSON.stringify(options));
  assert.equal(await mail.handle(await simpleParser(source('a question for a person'))), false);
});

test('a refused configuration is explained, and one sender gets few answers', async () => {
  const sent = [];
  const mail = service({ send: async (message) => sent.push(message) });
  const bad = await simpleParser(source(LINK.replace('reality', 'none')));
  assert.equal(await mail.handle(bad), true);
  assert.match(sent[0].text, /رمزنگاری نشده/);
  assert.doesNotMatch(sent[0].text, /confirm/);
  for (let i = 0; i < 5; i++) await mail.handle(bad);
  assert.equal(sent.length, 3);
});

test('the form names the address and the bot', async () => {
  const page = await (await fetch(base)).text();
  assert.match(page, /mailto:servers@hardvpn-test\.net/);
  assert.match(page, /t\.me\/HardTestBot/);
});

const { GREENMAIL_JAR: jar } = process.env;
test('real IMAP and SMTP: the email is answered and deleted, others stay', { skip: !jar && 'GREENMAIL_JAR is not set' }, async () => {
  const mailServer = spawn('java', ['-Dgreenmail.setup.test.smtps', '-Dgreenmail.setup.test.imaps',
    `-Dgreenmail.users=servers:pw@hardvpn-test.net,donor:pw@example.org`, '-Dgreenmail.users.login=email', '-jar', jar], { stdio: 'ignore' });
  try {
    const tls = { rejectUnauthorized: false }; // GreenMail has a certificate of its own
    const options = { smtp: { port: 3465, tls }, imap: { port: 3993, tls } };
    const connect = (address) => connectMailbox({ address, password: 'pw', imapHost: '127.0.0.1', smtpHost: '127.0.0.1', options });
    const [ours, donor] = [connect(ADDRESS), connect(DONOR)];
    for (let i = 0; ; i++) {
      try {
        await donor.send({ envelope: { from: DONOR, to: ADDRESS }, raw: source(`${LINK.replace('443', '9443')}\r\n`) });
        break;
      } catch (error) {
        if (i === 40) throw error;
        await sleep(500);
      }
    }
    await donor.send({ envelope: { from: DONOR, to: ADDRESS }, raw: source('a question') });
    const mail = service(ours);
    const longAgo = new Date(0);
    await mail.mailbox.visit((message) => mail.handle(message), longAgo);

    const answers = [];
    await donor.visit(async (message) => { answers.push(message); return false; }, longAgo);
    assert.equal(answers.length, 1);
    assert.ok(intake.find(tokenIn(answers[0].text)));

    let unread = 0;
    await ours.visit(async () => { unread++; return false; }, longAgo);
    assert.equal(unread, 0);
    const count = async () => {
      const { ImapFlow } = await import('imapflow');
      const imap = new ImapFlow({ host: '127.0.0.1', port: 3993, secure: true, tls, logger: false, auth: { user: ADDRESS, pass: 'pw' } });
      await imap.connect();
      const { messages } = await imap.status('INBOX', { messages: true });
      await imap.logout();
      return messages;
    };
    assert.equal(await count(), 1, 'the answered email is gone, the question stays');
    await ours.visit(async () => false, new Date(Date.now() + 2 * 24 * 60 * 60 * 1000));
    assert.equal(await count(), 0, 'old email is deleted');
  } finally {
    mailServer.kill('SIGKILL');
  }
});
