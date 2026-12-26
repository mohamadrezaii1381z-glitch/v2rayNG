// Telegram bot: receives configurations in a private chat, asks for consent and gives the removal
// code. It polls Telegram, so it needs no public address. Chat ids stay in memory only.
import { setTimeout as sleep } from 'node:timers/promises';
import { parseMessage } from './config.mjs';
import { CONSENTS, notices } from './consent.mjs';
import { Limiter } from './intake.mjs';

const POLL_SECONDS = 50;
const DRAFT_MS = 30 * 60 * 1000;
const MAX_FILE = 48 * 1024;
const MESSAGES_PER_WINDOW = 20;
const NUMBERS = ['۱', '۲', '۳', '۴', '۵', '۶'];

const HELP = `سلام! اینجا می‌توانی سرور VPN خودت را به کاربران HardVPN اهدا کنی.

یک یا چند لینک vless، vmess، trojan، ss یا hysteria2، یا یک فایل ovpn بفرست. بعد متن رضایت را می‌بینی و تا قبول نکنی چیزی ذخیره نمی‌شود.

برای پس گرفتن سرور، کد حذف را این‌طور بفرست:
/remove کد`;

const consentText = (count, errors) => [
  `${count} کانفیگ خوانده شد.`,
  ...errors.map((error) => `رد شد: ${error}`),
  '',
  'برای اهدا باید همهٔ این‌ها را قبول داشته باشی:',
  ...Object.values(CONSENTS).map((text, index) => `${NUMBERS[index]}. ${text}`),
  '',
  ...notices('telegram').map((text) => `• ${text}`),
].join('\n');

export class TelegramBot {
  /** `api` is replaced in tests only. */
  constructor({ token, intake, store, api = 'https://api.telegram.org' }) {
    Object.assign(this, { token, intake, store, api });
    this.offset = 0;
    this.messages = new Limiter(MESSAGES_PER_WINDOW);
  }

  /** Errors carry the method and status only, because the address contains the token. */
  async call(method, parameters = {}, seconds = 20) {
    let answer;
    try {
      const response = await fetch(`${this.api}/bot${this.token}/${method}`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify(parameters),
        signal: AbortSignal.timeout(seconds * 1000),
      });
      answer = await response.json();
    } catch {
      throw new Error(`Telegram ${method} did not answer`);
    }
    if (!answer.ok) throw new Error(`Telegram ${method} failed with ${answer.error_code}`);
    return answer.result;
  }

  /** Checks the token, starts polling and returns the bot's user name. */
  async start() {
    const { username } = await this.call('getMe');
    this.polling = this.poll();
    return username;
  }

  stop() {
    this.stopped = true;
  }

  async poll() {
    let pause = 1000;
    while (!this.stopped) {
      try {
        const updates = await this.call('getUpdates', {
          offset: this.offset, timeout: POLL_SECONDS, allowed_updates: ['message', 'callback_query'],
        }, POLL_SECONDS + 10);
        for (const update of updates) {
          this.offset = update.update_id + 1;
          await this.handle(update).catch((error) => console.error(error.message));
        }
        pause = 1000;
      } catch (error) {
        console.error(error.message);
        await sleep(pause, undefined, { ref: false });
        pause = Math.min(pause * 2, 60_000);
      }
    }
  }

  async handle({ message, callback_query: press }) {
    if (press) return this.answer(press);
    if (message?.chat?.type !== 'private') return undefined;
    const chat = message.chat.id;
    if (this.messages.exceeded(chat)) return undefined;
    this.messages.hit(chat);
    const text = message.text ?? message.caption ?? '';
    const command = /^\/([a-z]+)(?:@\w+)?\s*(.*)$/s.exec(text);
    if (command?.[1] === 'remove') return this.remove(chat, command[2].trim());
    if (command) return this.say(chat, HELP);

    const texts = [text];
    if (message.document) {
      const file = await this.download(message.document);
      if (file === null) return this.say(chat, 'فایل باید متنی و کوچک‌تر از ۴۸ کیلوبایت باشد.');
      texts.push(file);
    }
    const { parsed, errors } = parseMessage(texts);
    if (!parsed.length) return this.say(chat, errors.length ? `قبول نشد:\n${errors.join('\n')}` : HELP);
    const token = this.intake.draft(parsed, 'telegram', DRAFT_MS, chat);
    if (!token) return this.say(chat, 'الان درخواست زیاد است. کمی بعد دوباره بفرست.');
    return this.say(chat, consentText(parsed.length, errors), {
      inline_keyboard: [
        [{ text: 'همه را قبول دارم و می‌فرستم', callback_data: `yes:${token}` }],
        [{ text: 'لغو', callback_data: `no:${token}` }],
      ],
    });
  }

  async download({ file_id: id, file_size: size }) {
    if (!size || size > MAX_FILE) return null;
    const { file_path: path } = await this.call('getFile', { file_id: id });
    try {
      const response = await fetch(`${this.api}/file/bot${this.token}/${path}`, { signal: AbortSignal.timeout(20_000) });
      const bytes = Buffer.from(await response.arrayBuffer());
      return response.ok && bytes.length <= MAX_FILE ? bytes.toString('utf8') : null;
    } catch {
      throw new Error('Telegram file download failed');
    }
  }

  async answer({ id, data = '', message, from }) {
    // In a private chat the chat id is the id of the person who pressed.
    const chat = from.id;
    const [choice, token] = data.split(':');
    const draft = this.intake.find(token, chat);
    this.intake.discard(token, chat);
    await this.call('answerCallbackQuery', { callback_query_id: id });
    if (message) {
      // Failing to hide the buttons does no harm: the draft is already gone.
      await this.call('editMessageReplyMarkup', { chat_id: chat, message_id: message.message_id }).catch(() => {});
    }
    if (!draft) return this.say(chat, 'این درخواست دیگر معتبر نیست. کانفیگ را دوباره بفرست.');
    if (choice !== 'yes') return this.say(chat, 'لغو شد و چیزی ذخیره نشد.');
    const result = this.intake.submit(draft.parsed, 'telegram');
    if (result.error === 'full') return this.say(chat, 'فعلاً ظرفیت بررسی پر است. لطفاً چند روز دیگر دوباره بفرست.');
    if (result.error) return this.say(chat, 'این سرورها قبلاً فرستاده شده‌اند.');
    return this.say(chat, `ممنون، رسید! اگر در بررسی قبول شود به برنامه اضافه می‌شود.

این پیام را نگه دار. برای پس گرفتن سرور همین را بفرست:
/remove ${result.code}`);
  }

  remove(chat, code) {
    if (!code) return this.say(chat, 'کد حذف را بعد از /remove بنویس.');
    return this.say(chat, this.store.removeByCode(code)
      ? 'سرور از فهرست ما پاک شد. ممکن است تا حدود یک روز روی بعضی گوشی‌ها بماند، پس همان کاربر را روی سرورت هم حذف کن.'
      : 'سروری با این کد پیدا نشد.');
  }

  say(chat, text, markup) {
    return this.call('sendMessage', {
      chat_id: chat, text, link_preview_options: { is_disabled: true }, ...(markup && { reply_markup: markup }),
    });
  }
}
