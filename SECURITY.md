# Security Policy

## Supported Versions

| Version | Supported |
| --- | --- |
| `v2.39` (latest `main`) | Yes |
| `< v2.39` | No |

## Security Boundaries & Trust Model

Astralshore is a Root + LSPosed module targeting `com.android.systemui` and `com.tencent.mobileqq`. Because its privilege level is significantly higher than a regular app, the codebase enforces the following hard security invariants:

- **Zero network permissions**: `android.permission.INTERNET` is never requested; all IPC, notification processing, and reply routing remain strictly local on-device.
- **Consent-gated Root access**: No Root command or disk write executes prior to explicit user acceptance of the in-app risk disclosure (`risk_ack_v2`). All Root commands flow through `RootShell` via `su` `stdin` + heredoc (never `su -c` arguments).
- **Strict QQ-only notification scope**: Notification listening, patching, and reply dispatch strictly allowlist `com.tencent.mobileqq` only, and never silently grant `RECEIVE_SENSITIVE_NOTIFICATIONS`.
- **Isolated face-payment animation engine**: Runs strictly inside `com.android.systemui`, never injects into any payment application, never reads or stores payment credentials, and loads zero animation classes inside QQ processes.
- **Authenticated local IPC**:
  - Loopback channel (`127.0.0.1:47721`) requires a per-install 32-byte random token, enforces a 64 KiB single-line ceiling, and silently closes unauthenticated connections with 0 bytes.
  - Notification `PendingIntent` carries only a short-lived 15-minute `reply_nonce` (revoked on notification removal); the channel `auth_token` never enters notifications.
  - Exported components (`XposedProvider`, `IslandBridgeProvider`, `ReplyResultReceiver`) enforce caller UID / token verification at runtime.
- **Backup & log isolation**: `channel_auth.xml` is excluded from Android cloud backup and device transfer; release builds strip all `android.util.Log` calls and debug-only source sets (`app/src/debug/`).

## Verifying Official Release APKs

Official prebuilt APKs published under [GitHub Releases](https://github.com/OnceILovedYouDear/StarSea/releases) are signed with the project release certificate (4096-bit RSA, APK Signature Scheme v2 + v3):

- **SHA-256 Certificate Fingerprint**:
  `87:E3:FD:4E:4C:A5:F6:C3:2A:0D:E2:4D:9C:C2:C5:2D:6A:C0:C1:7A:B6:86:A1:D6:0A:18:97:D3:BC:75:DA:24`

Community-built APKs compiled from source will carry their own signing certificate fingerprint and will be labeled accordingly in the in-app About section.

## Reporting a Vulnerability

If you discover a security vulnerability (such as privilege escalation, exported component auth bypass, token leakage, or unintended hook scope expansion):

1. **Please avoid disclosing exploitable PoCs in public issues before a fix is available.**
2. Prefer reporting privately via GitHub **Security Advisories** (Repository → *Security* → *Report a vulnerability*).
3. If private advisories are unavailable, open a minimal issue requesting a private contact channel without posting exploit payloads.
4. Include affected version, Android / LSPosed / ROM version, reproduction steps, and impact assessment.
