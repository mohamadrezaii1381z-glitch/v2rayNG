# HardVPN donation server

People donate their own servers here, on the site, through a Telegram bot or by email. Each donor
agrees to the same text first. A program checks every server, and what passes goes into the
subscription lists of the app.

| Address | Purpose |
|---|---|
| `/` | Donation form |
| `/confirm` | Consent page, opened from our reply to an email |
| `/remove` | A donor withdraws a server with the code shown once after donating |
| `/admin` | Review page, user `admin` |
| `/feed/xray` | Subscription for ExploreVPN: vless, vmess, trojan, ss and hysteria2 |
| `/feed/openvpn` | Subscription for the OpenVPN section |

Donated servers never go into Home. Home is for the publisher's own servers and takes its own link,
`home.1.url` in `V2rayNG/hardvpn-servers.properties`. In the app donated servers are labelled as public.

## Path of a server

1. **Site:** configuration and four checkboxes. **Telegram:** the bot shows the consent text with a
   button. **Email:** the service replies with a link to the consent page. Before consent a
   configuration is only in memory: 30 minutes for Telegram, 48 hours for email. A restart forgets it.
2. The configuration is read and refused if it breaks a rule below.
3. The service connects to the server, at once and then every six hours.
4. A person publishes it on `/admin`, which is possible only after a passed check. With
   `AUTO_PUBLISH=1` this step is skipped.
5. After 3 failed checks in a row the server leaves the lists and returns when it answers again. It
   is deleted after about 3 days of failures if it was never published, otherwise about 30 days.

## What is checked

Use only these points when you describe the check on a site or in a store.

From the text of the configuration:

- The tunnel is set to be encrypted: TLS or Reality, or the protocol's own encryption (VLESS
  encryption, VMess, modern Shadowsocks, Hysteria2, OpenVPN). Anything else is refused.
- Certificate checks are not switched off.
- The address is a public one, not one inside a private network.
- An OpenVPN profile needs no outside file, and only known options are kept, so no scripts.
- The donor's free text is removed. The app shows a country and a number.

By connecting:

- vless, vmess, trojan, ss, hysteria2: a page opens through the tunnel, and its certificate is
  valid, so the server did not replace the certificate of that page at that moment. The country is the
  one that page saw.
- OpenVPN: the encrypted handshake and the login succeed. No traffic is sent, and the country is what
  the donor chose.

**Not checked, and not provable from outside:**

- who runs the server, and whether it records or sells what users do;
- whether the donor really owns it; they only confirm it;
- whether it behaves the same later or for other sites;
- malware or other software on the server;
- whether it works from a given country. The check runs from where this service is hosted.

So "checked for encryption and a working connection" is true. "Safe", "secure", "trusted" or "no logs"
is not.

## What is stored

`DATA_DIR/donations.json` (mode 0600) holds the configuration, country, channel (site, Telegram or
email), time, consent version, last check result and a hash of the removal code. It is not encrypted,
so treat backups as secrets. Rejected, removed and withdrawn servers are deleted. For one that was
public, a receipt stays as proof of consent: hash of the configuration, channel, consent version, and
submit and removal times. How long to keep receipts is not decided; nothing deletes them yet.

| Sender data | Where | How long |
|---|---|---|
| IP address on the site | memory | 10 minutes |
| Telegram id | memory | 30 minutes at most; the chat itself stays in Telegram until deleted there |
| Email address | memory, and the mailbox | 1 hour in memory. The email is deleted right after our automatic reply. One that a person must read is deleted 30 days after it arrived |

Some providers save a copy of what is sent, or move deleted mail to a bin. Turn both off: in Gmail,
under Forwarding and POP/IMAP, choose to delete expunged messages forever, and empty Sent regularly,
because Gmail always keeps it.

Change `CONSENT_VERSION` whenever the consent text changes, and add its English copy to
[CONSENT.md](CONSENT.md).

## Install

Needed: a small Linux server used for nothing else, a domain name that points to it, Node.js 22 or
newer, `curl`, `openvpn` and [Xray](https://github.com/XTLS/Xray-core/releases). Use the Xray version
that the app is built with. Do not run this on a server that carries users' VPN traffic: the check
connects to servers of strangers, and they see this machine's IP address.

1. Copy this folder to `/opt/hardvpn-donations` and run `npm ci --omit=dev` there.
2. Copy `deploy/hardvpn-donations.env.example` to `/etc/hardvpn-donations.env`, run `chmod 600` on it
   and fill it in on the server itself. Empty Telegram or mail settings switch that channel off.
3. Telegram: create a bot with @BotFather and put its token in that file. Leave "Allow Groups" off.
4. Email: create a mailbox used only for this and allow IMAP. Read `MAIL_AUTH_ID` from a received
   email. Only senders that the mail provider confirmed with DMARC get an automatic reply; Gmail,
   Outlook, Yahoo and iCloud have it. Other mail stays unanswered in the mailbox for a person.
5. Copy `deploy/hardvpn-donations.service` to `/etc/systemd/system/` and run
   `systemctl enable --now hardvpn-donations`. `journalctl -u hardvpn-donations` shows errors; it never
   shows configurations, addresses or the token. A missing program or wrong token stops the start.
6. Put an HTTPS reverse proxy in front that keeps the `Host` header and appends the client address to
   `X-Forwarded-For`; Caddy does both by default:

   ```
   donate.example.org {
       reverse_proxy 127.0.0.1:8080
   }
   ```

   **Required:** keep the access log of the proxy, and of any CDN or load balancer in front of it,
   off. The form tells donors that their address is not stored, and the consent link must not be
   logged. Caddy writes no access log unless a `log` directive is added.
7. Set `DonatedServers.BASE_URL` in the app to the HTTPS address and make a new build. While it is
   empty the app shows neither donated servers nor the donate button.

## Test

`npm test`. `check.test.mjs` starts real Xray and OpenVPN servers on this machine; `XRAY_PATH` and
`OPENVPN_PATH` name the programs, and it is skipped without them. `GREENMAIL_JAR` names the standalone
jar of [GreenMail](https://greenmail-mail-test.github.io/greenmail/) for the test with real IMAP and SMTP.

## Limits

- Phones refresh about once a day, so a withdrawn configuration can stay on some phones. When the
  Xray list becomes completely empty, phones keep the last list; the OpenVPN list does become empty.
- Links with a transport other than tcp, ws, grpc, httpupgrade or xhttp, or with `extra`, `fm`, `ech`,
  `mport` or a plugin, are refused, because the check cannot follow them.
- Run one process only: the list is kept in memory and written to one file.
