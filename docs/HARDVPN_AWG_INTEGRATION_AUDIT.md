# HardVPN AmneziaWG Integration — Audit & Completion Tracking Document

**Status:** implementation delivered, static-review complete, runtime unverified
**Date:** 2026-11-12
**Tracking:** GitHub milestone **"HardVPN AmneziaWG Integration"** (#1)
**Note on issue tracking:** this repository has GitHub Issues disabled, so the
planned tracking issue could not be created; this document is the tracking
artifact instead.
**Engine pin:** `amnezia-vpn/amneziawg-android` @ `5c16489` (never changed)

---

## Scope and method

Everything below was established by **static source inspection only** — repository
files, the pinned AAR source tree at `5c16489`, and the AOSP `VpnService`
contract. No builds, tests, Gradle/CMake/Go runs, CI triggers or device
execution were performed, and no claim of build/test/runtime success is made
anywhere in this document. Statuses used: **COMPLETE** (source proof), **FIXED**
(source proof in this delivery), **BLOCKED** (needs access we do not have),
**UNVERIFIED** (needs execution/device).

---

## 1. Engine revision and components

| Item | Evidence | Status |
|---|---|---|
| Pinned engine | `amneziawg-android` @ `5c16489`; build chain `buildAwgTunnelAar` + `verifyAwgTunnelAar` (CI `verify-amnezia-awg-*` steps, `windows-verify.yml`) | COMPLETE (statically reviewed) |
| Go library | `amnezia-vpn/amneziawg-go/v3 v3.1.20260814` (go.mod), built for Android by `libwg-go/build.sh`, packaged into `libwg-go.so` inside the AAR | COMPLETE |
| JNI surface | `awgTurnOn(ifName, tunFd, settings)`, `awgTurnOff`, `awgGetConfig`, `awgGetSocketV4/V6`, `awgVersion` | COMPLETE |
| Our wrapper | `WireGuardEngine.kt` — `GoBackend` in-process, `Tunnel` implementation; UAPI `state()`, `getLastHandshake()`, `getStatistics()` (totalRx/totalTx), `stateChanges` bridge | COMPLETE |
| Windows patch PR #24 | `applyAwgWindowsPatch()` (LF temp, reverse-first idempotence, index restore) + `amneziawg-windows.patch` quoting fix | MERGED (`6dba3e3`) |

## 2. Config → native data path (internal)

```
paste text (UI, clipboard-only)
  → WireGuardConfigSupport.summarize      structural pre-check (section/param placement)
  → WireGuardEngine.parse = Config.parse  pinned genuine parser (rejects unknown/missing keys)
  → WireGuardCryptoStore (AES-256/GCM, Keystore non-exportable key, versioned blob)
  → connect: decrypt → Config.parse → backend.setState(UP)
      → GoBackend: DNS pre-resolve (10 × 1 s) → toAwgQuickString/toAwgUserspaceString
      → VpnService.Builder.establish (routes/DNS/MTU)
      → awgTurnOn(name, fd, settings) → protect(awgGetSocketV4/V6)
      → UI: first handshake (getLastHandshake > 0, 30 s bound) → Connected
  → DOWN: awgTurnOff → stopSelf → onStateChange(DOWN)
  → statistics: UAPI `awgGetConfig` rx/tx bytes (real, per-peer; totals via
    getStatistics().totalRx/totalTx — sampled by the UI during WG sessions)
```

Storage crypto, atomic temp+rename writes, and the import gate
(summarize → parse(IO) → save) were audited source-by-source: **COMPLETE**.

## 3. Obfuscation parameters (Jc/Jmin/Jmax/S1/S2/H1–H4 …)

| Question | Evidence | Status |
|---|---|---|
| Where are they parsed? | `Interface.parse` switch at `[Interface]` only: `jc→parseJunkPacketCount`, `jmin→parseJunkPacketMinSize`, `jmax→parseJunkPacketMaxSize`, `s1→parseInitPacketJunkSize`, `s2→parseResponsePacketJunkSize`, `s3`, `s4`, `h1–h4`, `i1–i5`; field list also carries `cookieReplySize`, `headerProtectionKey`, … (`Interface.java` @ `5c16489`) | COMPLETE |
| Are they accepted in `[Peer]`? | `Peer.parse` switch contains only allowedips/endpoint/keepalive/presharedkey/publickey → **unknown attributes are rejected**, including AWG keys placed in a `[Peer]` | COMPLETE (this delivery flags that placement at import, §6 commit 2) |
| Syntax/unknown-key rejection | Parser throws `BadConfigException` on unknown attributes; observed `Builder.parse*` calls per key | COMPLETE |
| Serialization into the engine call | `Interface.toAwgUserspaceString()` emits the exact UAPI keys `private_key=, jc=, jmin=, jmax=, s1=…s4=, h1=…h4=, i1=…i5=, header_protection_key=, content_padding_addition=, rekey_*= …`; `Config.toAwgUserspaceString()` adds `replace_peers=true` + per-peer lines; `GoBackend.setStateInternal` passes that string to `awgTurnOn(name, fd, settings)` | COMPLETE (source-proven end to end) |
| Go parse → runtime application | `amneziawg-go@v3.1.20260814` `device/uapi.go` `handleDeviceLine`: `case "jc"/"jmin"/"jmax"/"s1"–"s4"/"h1"–"h4"/"i1"–"i5"/"header_protection_key"/…` stores into device atomics (merged via `ipcDev.mergeWithDevice`); unknown keys → `invalid UAPI device key` (rejected, never silently dropped); obfuscation executed in `device/obf*.go` on the send/receive paths | COMPLETE (source-traced) |
| Per-key numeric range checks (e.g. `1 ≤ S2 ≤ 16`) | `Builder.parse*` method bodies not individually inspected | UNVERIFIED (static, optional) |
| Actual packet obfuscation behaviour | needs runtime capture | UNVERIFIED (device/server) |
| "Darkness-config" compatibility | no such config artifact exists in this repository or the workspace to run the parser against | BLOCKED (artifact unavailable) — general compatibility follows from the parser path above |

## 4. VPNService ownership vs Xray (both directions)

| Question | Evidence | Status |
|---|---|---|
| Who owns the VPN slot | Product rule: exactly one owner at a time. Enforced in `HardVpnViewModel` both directions: Xray connect stops a confirmed-UP WG tunnel first; WG connect stops Xray via `stopCoreIfRunning` before `startWireGuard` (UNKNOWN never counts as stopped) | COMPLETE |
| OS single-owner contract | AOSP `VpnService`: only one VPN; a new `establish()` deactivates the old; FD close restores the network; revoke → default `onRevoke(){ stopSelf() }` (may not run on main thread) | COMPLETE |
| Process split | Engine's `GoBackend$VpnService` runs in the default process (no `android:process`); Xray `CoreVpnService` runs in `:daemon`. WG session state lives with the tunnel (default process) | COMPLETE |
| WG → Xray direction | `prepareConnection` → `stopWireGuardAndAwait()` (confirm-DOWN loop, 10 s) → ownership released only on confirmation | COMPLETE |
| Xray → WG direction | system revokes the engine's VpnService on the new establish → `onDestroy` → `awgTurnOff` → `onStateChange(DOWN)` — now observed by the UI (§6 commit 1) | FIXED |
| External starts (tile/widget/quick-settings, other apps) | same OS revoke path; the UI adopts Disconnected via the backend event, or on next launch via the backend-state reconcile | FIXED |
| Stale "Connected" after activity/process churn | persisted active-profile id + relaunch reconcile against `state()` | FIXED |
| App process death while tunnel up | session stops with it (engine runs in our process); relaunch reconcile sees DOWN and clears state — no zombie UI | COMPLETE |

## 5. Gap checklist (as delivered)

| # | Gap | Status |
|---|---|---|
| 1 | Backend tunnel teardown never reaches the UI (stale Connected after revoke/kill) | **FIXED** — `stateChanges` + `onTunnelDownFromBackend` + relaunch reconcile |
| 2 | WG session has no app foreground-service notification (process priority parity with Xray) | **FIXED** — `WireGuardSessionService` (generic text, id 11, `specialUse`/`vpn`) |
| 3 | Import pre-check validated only the last `[Peer]` (multi-peer configs) | **FIXED** — per-peer PublicKey, config-wide Endpoint, tests extended |
| 4 | Untrusted remarks on notification title + always-on log; raw config on debug log | **FIXED** — `SafeDisplayText` sanitizer; config log length-only; remarks removed from all logs entirely (§6 commit 4) |
| 5 | Connected could be shown on an accepted start request (state UP = TUN created, pre-handshake) | **FIXED** — first-handshake gate in `startWireGuard` (`awaitFirstHandshake`, 30 s bound, unconfirmed tunnel torn down) + handshake-confirmed relaunch adoption |
| 6 | No traffic display during a WG session (`sampleTraffic` only asked the Xray daemon) | **FIXED** — `WireGuardEngine.statistics()` from UAPI `getStatistics().totalRx/totalTx` fed into the shared totals/speed path |
| 7 | Windows build failure `goruntime-boottime-over-monotonic.diff: No file to patch` | **FIXED** — root cause: CRLF checkout of the diff (`core.autocrlf=true` on GitHub `windows-latest` runners and Git for Windows; no `.gitattributes` in the submodule) made patch resolve `…s\r` targets; the `.prepared` recipe now pipes the diff through `tr -d "\r"` — patch still mandatory, nothing skipped, Go runtime untouched |
| 8 | Raw config/remark/URL/IP/UUID statements in ordinary logs (deep links, hev config contents, subscription URLs, header values, GUIDs, connection tuples, WebDAV URLs) | **FIXED** — removed or reduced to length/count/enum-only across the app (§6 commit 4) |
| 9 | Paste-only import, no storage permission, no config/PII in UI rows | COMPLETE (pre-existing, verified) |
| 10 | Config store crypto/atomicity; `WireGuardCrypto` Keystore key | COMPLETE (audited this session) |
| 11 | Dark-mode/UI redesign, engine replacement, pin change | N/A — explicitly out of scope |

## 6. Changes delivered in this PR (logically ordered commits)

1. **WireGuard session lifecycle** — `WireGuardEngine.stateChanges`
   (`tryEmit` from `onStateChange`, DROP_OLDEST); new
   `service/WireGuardSessionService.kt` + manifest entry (`specialUse`/`vpn`,
   default process, id 11, generic text, `START_NOT_STICKY`);
   `HardVpnViewModel`: relaunch reconcile against `state()`, backend-DOWN
   handler (ownership released, session support stopped, operation id bumped),
   guards so Xray daemon reports cannot clobber or be clobbered by a WG
   session, session support (persisted `hardvpn_wg_active_profile` + FGS) in
   lockstep on every confirmed-up/confirmed-down path;
   `HardVpnRepository`: active-profile persistence (cleared on profile delete).
2. **Import pre-check per-peer validation** — `WireGuardConfigSupport` now
   validates every `[Peer]`'s PublicKey and requires ≥1 Endpoint across all
   peers (engine-faithful: `Peer.parse` rejects unknown keys, the engine allows
   endpoint-less peers but a client with none can never connect);
   `WireGuardConfigSupportTest` +2 tests (multi-peer first/last-peer key loss,
   endpoint-anywhere semantics); existing tests unchanged.
3. **Notification/log privacy (HardVPN + Xray core start)** — new
   `util/SafeDisplayText.kt` (URL, domain, IPv4(+port), UUID stripping,
   48-char cap, JVM-testable); `NotificationManager.showNotification`
   sanitizes the remark title (falls back to app name).
4. **Handshake-verified status + real WG traffic** —
   `WireGuardEngine.awaitFirstHandshake` (500 ms poll of `getLastHandshake`,
   30 s bound, fail-fast on DOWN) and `WireGuardEngine.statistics()`
   (`getStatistics().totalRx/totalTx`); `startWireGuard` reports Connected
   only after a real first handshake and tears down an unconfirmed tunnel with
   a distinct error; relaunch adoption requires `lastHandshakeSeconds() > 0`;
   `sampleTraffic` reads UAPI totals during a WG session instead of asking the
   (absent) Xray daemon.
5. **Windows build fix** — `amneziawg-windows.patch` `.prepared` recipe now
   runs `tr -d "\r" < goruntime-boottime-over-monotonic.diff | patch -p1 …`
   so a `core.autocrlf=true` checkout (GitHub `windows-latest`, Git for
   Windows; the submodule ships no `.gitattributes`) can no longer make patch
   resolve `src/runtime/sys_linux_*.s\r` targets. Hunk counts unchanged
   (context line → `-`/`+` pair); the patch remains mandatory (`&&`), the Go
   runtime and NDK/CMake versions untouched.
6. **App-wide raw-log removal** — deep-link import (`UrlSchemeActivity`),
   hev tunnel config contents (`TProxyService` → length only), subscription
   URLs (`AngConfigManager`), custom-header values (names only), resolved IP
   lists, host:port/URL test logs (`SpeedtestManager`, `HttpUtil`),
   connection tuples (`ProcessFinder`), WebDAV URLs, subscription/profile
   GUIDs and remarks (`SubscriptionUpdater`, `SubscriptionUpdateService`,
   `CoreTestService`, `AngConfigManager`, `MainViewModel`,
   `CoreConfigContextBuilder`, `UserAssetViewModel`, `CoreNativeManager`,
   `CoreServiceManager` start log) — every statement removed or reduced to
   length/count/enum-only; no remark, config, URL, IP, port or UUID is
   interpolated into a log line any more.
7. **Tracking document** — this file.

**Files changed:** see the PR diff (17 code files + this document +
`amneziawg-windows.patch`).

## 7. What remains UNVERIFIED (must not be claimed as done)

- Compilation, unit tests, lint — **not executed** (static-only constraint).
- Runtime on a device: tunnel establish, first-handshake gating, revoke
  handover in both directions, FGS notification behaviour, foreground-service
  type acceptance on API 34+.
- Server connectivity, handshake, throughput/latency — **untested**.
- The Windows fix is source-verified only: the actual `windows-verify.yml`
  run (or a local Windows build) proving `.prepared` now succeeds has not
  been executed — that run is the acceptance evidence for §5 gap 7.
- `Interface.Builder.parse*` numeric range checks; amneziawg-go
  `device/obf*.go` packet-application details — static optional leftovers.
- A real "Darkness" sample config has not been parser-tested (BLOCKED above).
- Residual: exception stack traces logged via `LogUtil.e(msg, e)` can still
  carry hostnames from `UnknownHostException`-style messages; only direct
  interpolation statements were removed.

**Next action:** open this branch in Android Studio → `assembleDebug` + run
`WireGuardConfigSupportTest`, then on a device: connect WG (notification
appears only after a real handshake) → start Xray from the quick-settings
tile → HardVPN shows the tunnel as stopped → relaunch the app → state stays
honest. Then re-run the Windows workflow to confirm the `.prepared` patch
step passes.

## 8. Merge order & handoff

Single focused PR from `arena/9f6c3357-v2rayng` (branch-per-session
constraint), logically ordered commits as listed in §6; merge as one PR in
its normal merge order. Links: milestone
`https://github.com/mohamadrezaii1381z-glitch/v2rayNG/milestone/1`,
PR — see the delivery message for this branch.
### Final corrective pass (same PR, one follow-up commit)
Handshake policy splits on PersistentKeepalive per pinned amnezia-go `device.go` upLocked /
`peer.go` Start: keepalive ⇒ 30 s bound with teardown; none ⇒ Connecting/Waiting unbounded watch,
Connected only on a real handshake, idle tunnels kept. Windows recipe uses a temp LF copy of the
runtime diff + root `.gitattributes` (eol=lf); LogUtil redacts Throwable messages centrally;
non-hardvpn PR files re-checked log-line-only (notification title sanitization = §7 mandate).
