// The bot against a small copy of the Telegram Bot API on this machine.
import assert from 'node:assert/strict';
import { mkdtempSync, readFileSync, rmSync } from 'node:fs';
import { createServer } from 'node:http';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { after, before, test } from 'node:test';
import { Intake } from './intake.mjs';
import { Store } from './store.mjs';
import { TelegramBot } from './telegram.mjs';

const TOKEN = '1:secret-token';
const CHAT = 700700700;
const UUID = '6f1c1e0a-5a3b-4a53-9a53-3b0f6a0d7a11';
const link = (port) => `vless://${UUID}@de.hardvpn-test.net:${port}?security=reality&pbk=k&sni=a.com`;
const OVPN = 'client\ndev tun\nremote 8.8.4.4 1194\n<ca>\nAAAA\n</ca>\n';

let directory; let store; let bot; let api; let updateId = 1;
const updates = []; const sent = []; let wake = () => {};

before(async () => {
  directory = mkdtempSync(join(tmpdir(), 'bot-'));
  store = new Store(directory);
  api = createServer(async (request, response) => {
    const reply = (result, ok = true) => response.end(JSON.stringify(ok ? { ok, result } : { ok, error_code: 401 }));
    if (request.url === `/file/bot${TOKEN}/a.ovpn`) return response.end(OVPN);
    const [, token, method] = /^\/bot([^/]+)\/(\w+)$/.exec(request.url);
    let body = '';
    for await (const chunk of request) body += chunk;
    const parameters = JSON.parse(body);
    if (token !== TOKEN) return reply(null, false);
    if (method === 'getMe') return reply({ username: 'HardTestBot' });
    if (method === 'getFile') return reply({ file_path: 'a.ovpn' });
    if (method === 'getUpdates') {
      const pending = () => updates.filter((update) => update.update_id >= parameters.offset);
      if (!pending().length) await new Promise((resolve) => { wake = resolve; });
      return reply(pending());
    }
    sent.push({ method, ...parameters });
    return reply(true);
  });
  await new Promise((resolve) => api.listen(0, '127.0.0.1', resolve));
  const intake = new Intake({ store, monitor: { enqueue() {} } });
  bot = new TelegramBot({ token: TOKEN, intake, store, api: `http://127.0.0.1:${api.address().port}` });
  assert.equal(await bot.start(), 'HardTestBot');
});
after(async () => {
  bot.stop();
  api.closeAllConnections();
  api.close();
  rmSync(directory, { recursive: true });
});

/** Delivers one update and waits for the bot's next message in that chat. */
async function deliver(update) {
  const before = sent.length;
  updates.push({ update_id: updateId++, ...update });
  wake();
  for (let i = 0; i < 200; i++) {
    const message = sent.slice(before).find(({ method }) => method === 'sendMessage');
    if (message) return message;
    await new Promise((resolve) => setTimeout(resolve, 10));
  }
  return null;
}
const say = (text, chat = CHAT, more = {}) => deliver({ message: { chat: { id: chat, type: 'private' }, text, ...more } });
const press = (data, from = CHAT) =>
  deliver({ callback_query: { id: 'q', data, from: { id: from }, message: { message_id: 5 } } });
const buttons = (message) => message.reply_markup.inline_keyboard.flat().map((button) => button.callback_data);

test('nothing is stored before consent, and the code withdraws every server of the message', async () => {
  const question = await say(`${link(443)}\n${link(8443)}`);
  assert.match(question.text, /^2 کانفیگ/);
  assert.match(question.text, /قوانین شرکت میزبان/);
  assert.ok(question.text.length < 4096);
  assert.equal(store.list('pending').length, 0);
  const [yes] = buttons(question);
  assert.ok(Buffer.byteLength(yes) <= 64);

  const thanks = await press(yes);
  assert.equal(store.list('pending').length, 2);
  assert.ok(!readFileSync(join(directory, 'donations.json'), 'utf8').includes(String(CHAT)));
  assert.match((await press(yes)).text, /معتبر نیست/);

  const [command] = /\/remove \S+/.exec(thanks.text);
  assert.match((await say('/remove wrong')).text, /پیدا نشد/);
  assert.match((await say(command)).text, /پاک شد/);
  assert.equal(store.list('pending').length, 0);
});

test('cancelling, or a press by somebody else, stores nothing', async () => {
  const [yes, no] = buttons(await say(link(443)));
  assert.match((await press(yes, 42)).text, /معتبر نیست/);
  assert.match((await press(no)).text, /لغو شد/);
  assert.match((await press(yes)).text, /معتبر نیست/);
  assert.equal(store.list('pending').length, 0);
});

test('an ovpn file is read, a large one and unencrypted links are refused', async () => {
  const file = (size) => say(undefined, CHAT, { document: { file_id: 'f', file_size: size } });
  assert.match((await file(OVPN.length)).text, /^1 کانفیگ/);
  assert.match((await file(10_000_000)).text, /۴۸ کیلوبایت/);
  assert.match((await say(link(443).replace('reality', 'none'))).text, /رمزنگاری نشده/);
  assert.match((await say('/start')).text, /سلام/);
});

test('groups are ignored and one chat cannot flood the bot', async () => {
  const other = 800;
  updates.push({ update_id: updateId++, message: { chat: { id: -5, type: 'group' }, text: link(443) } });
  for (let i = 0; i < 20; i++) assert.ok(await say('hello', other));
  assert.equal(await say('hello', other), null);
  assert.ok(!sent.some(({ chat_id: id }) => id === -5));
});

test('errors do not show the token', async () => {
  const broken = new TelegramBot({ token: 'bad-token', api: bot.api });
  await assert.rejects(broken.start(), (error) => !error.message.includes('bad-token'));
  const offline = new TelegramBot({ token: 'bad-token', api: 'http://127.0.0.1:1' });
  await assert.rejects(offline.start(), (error) => !String(error.stack).includes('bad-token'));
});
