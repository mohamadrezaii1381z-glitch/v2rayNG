# HardVPN donation server

People donate their own servers here with explicit consent. Nothing reaches the app until a
reviewer approves it.

| Address | Purpose |
|---|---|
| `/` | Donation form |
| `/remove` | A donor withdraws a server with the code shown once after donating |
| `/admin` | Review page, user `admin` |
| `/feed/xray` | Approved vless, vmess, trojan, ss and hysteria2 links for ExploreVPN |
| `/feed/openvpn` | Approved `.ovpn` profiles for the OpenVPN section |

## Run

Node.js 22 or newer, no packages to install.

```sh
ADMIN_PASSWORD='at least 16 characters' DATA_DIR=/var/lib/hardvpn-donations TRUST_PROXY=1 node server.mjs
```

It listens on `127.0.0.1:8080` (`HOST`, `PORT`). Put an HTTPS reverse proxy in front of it that keeps
the `Host` header and appends the client address to `X-Forwarded-For`; Caddy does both by default:

```
donate.example.com {
    reverse_proxy 127.0.0.1:8080
}
```

Set `TRUST_PROXY=1` only behind such a proxy. Turn off, or shorten, the proxy's access log: the form
tells donors that their address is not stored.

Then set `DonatedServers.BASE_URL` in the app to the HTTPS address and make a new build. While it is
empty the app shows neither donated servers nor the donate button.

## Data

`DATA_DIR/donations.json` (mode 0600) holds the configuration, country, time, consent version and a
hash of the removal code. It is not encrypted, so treat backups as secrets. Rejected, removed and
withdrawn servers are deleted. Change `CONSENT_VERSION` whenever the consent text changes.

## Limits

- Approval does not test a server. Try each one on a test phone before approving it.
- Phones refresh about once a day, so a withdrawn configuration can stay on some phones. When the
  Xray list becomes completely empty, phones keep the last list; the OpenVPN list does become empty.
- A domain that resolves to a private address is not detected.
- Run one process only: the list is kept in memory and written to one file.
