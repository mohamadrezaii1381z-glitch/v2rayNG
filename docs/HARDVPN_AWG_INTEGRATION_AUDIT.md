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
| Our wrapper | `WireGuardEngine.kt` — `GoBackend` in-process, `Tunnel` implementation, UAPI `state()`/`config()`/`statistics()` | COMPLETE |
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
      → status job: first handshake → Connected (1 s poll)
  → DOWN: awgTurnOff → stopSelf → onStateChange(DOWN)
  → statistics: UAPI `awgGetConfig` rx/tx bytes (real, per-peer)
```

Storage crypto, atomic temp+rename writes, and the import gate
(summarize → parse(IO) → save) were audited source-by-source: **COMPLETE**.

## 3. Obfuscation parameters (Jc/Jmin/Jmax/S1/S2/H1–H4 …)

| Question | Evidence | Status |
|---|---|---|
| Where are they parsed? | `Interface.parse` switch at `[Interface]` only: `jc→parseJunkPacketCount`, `jmin→parseJunkPacketMinSize`, `jmax→…MaxSize`, `s1→parseInitPacketSmallest`, `s2→parseInitPacketLargest`; field list also carries `H1–H4`, `cookieReplySize`, `specialJunkPacketI1–I5`, `headerProtectionKey`, … (`Interface.java` @ `5c16489`) | COMPLETE |
| Are they accepted in `[Peer]`? | `Peer.parse` switch contains only allowedips/endpoint/keepalive/presharedkey/publickey → **unknown attributes are rejected**, including AWG keys placed in a `[Peer]` | COMPLETE (this delivery flags that placement at import, §6 commit 2) |
| Syntax/unknown-key rejection | Parser throws `BadConfigException` on unknown attributes; observed `Builder.parse*` calls per key | COMPLETE |
| Per-key numeric range checks (e.g. `1 ≤ S2 ≤ 16`) | `Builder.parse*` method bodies not individually inspected | UNVERIFIED (static, optional) |
| How values reach the Go device & zero/omitted defaults | applied inside `amneziawg-go` `settings` handling — not inspected this session | UNVERIFIED (static) |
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
| 4 | Untrusted remarks on notification title + always-on log; raw config on debug log | **FIXED** — `SafeDisplayText` sanitizer; config log now length-only |
| 5 | Paste-only import, no storage permission, no config/PII in UI rows | COMPLETE (pre-existing, verified) |
| 6 | Config store crypto/atomicity; `WireGuardCrypto` Keystore key | COMPLETE (audited this session) |
| 7 | Dark-mode/UI redesign, engine replacement, pin change | N/A — explicitly out of scope |

## 6. Changes delivered in this PR (three focused commits)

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
3. **Notification/log privacy** — new `util/SafeDisplayText.kt` (URL, domain,
   IPv4(+port), UUID stripping, 48-char cap, JVM-testable);
   `NotificationManager.showNotification` sanitizes the remark title (falls back
   to app name); `CoreServiceManager.launchCore` sanitizes the start-log remark
   and no longer logs config contents (logs length only). The pre-existing
   HardVPN list sanitizer keeps its own identical copy (left untouched to keep
   this change surface minimal).

**Files changed (10):** `AndroidManifest.xml`, `service/WireGuardSessionService.kt`
(new), `util/SafeDisplayText.kt` (new), `ui/hardvpn/HardVpnViewModel.kt`,
`ui/hardvpn/data/{WireGuardEngine, HardVpnRepository, WireGuardConfigSupport}.kt`,
`handler/NotificationManager.kt`, `core/CoreServiceManager.kt`,
`test/.../WireGuardConfigSupportTest.kt`.

## 7. What remains UNVERIFIED (must not be claimed as done)

- Compilation, unit tests, lint — **not executed** (static-only constraint).
- Runtime on a device: tunnel establish, revoke handover in both directions,
  FGS notification behaviour, foreground-service type acceptance on API 34+.
- Server connectivity, handshake, throughput/latency — **untested**.
- `Interface.Builder.parse*` numeric range checks and amneziawg-go internals —
  static inspection optional leftovers.
- A real "Darkness" sample config has not been parser-tested (BLOCKED above).

**Next action:** open this branch in Android Studio → assembleDebug + run
`WireGuardConfigSupportTest`, then verify on a device: connect WG →
notification appears → start Xray from the quick-settings tile → HardVPN shows
the tunnel as stopped → relaunch the app → state stays honest.

## 8. Merge order & handoff

Single focused PR from `arena/9f6c3357-v2rayng` (branch-per-session
constraint), three logically ordered commits as listed in §6; merge as one PR
in its normal merge order. Links: milestone
`https://github.com/mohamadrezaii1381z-glitch/v2rayNG/milestone/1`,
PR — see the delivery message for this branch.
