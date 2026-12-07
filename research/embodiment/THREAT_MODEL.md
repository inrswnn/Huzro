# Threat model: embodiment intent and safety layer

Scope: `server/embodiment` (decisions), `server/embodiment_api.go` (HTTP, storage) and the reference body adapter.
Out of scope: the decoder's own software, the body's motor controller, the hardware emergency stop, and the operating
system of the server. Written 7 December 2026; method: assets, entry points and STRIDE per entry point.

## What must hold
1. **S1.** No high-consequence action runs without a confirmation from one of the user's own confirmation channels.
2. **S2.** Stopping and putting the body in standby always work, from any channel, with no key.
3. **S3.** A movement stops when input telemetry stops (server watchdog and the adapter's local watchdog).
4. **S4.** The audit log shows every decision and reveals tampering.
5. **S5.** Neural-derived data (decoded intents, confidences, profile) is not readable from a copy of the database.

## Assets and actors
- Assets: the body (physical harm), the audit log, the profile, device keys, the account token, the sealing key.
- Actors: the user; a caregiver; a person in the room; a network attacker; someone holding the account token
  (a stolen phone or leaked configuration); a compromised input device (for example malware on the decoder's PC);
  someone with a copy of the database or a backup; the server operator.

## Entry points and threats

| Entry point | Threat (STRIDE) | Mitigation in the code | Residual risk |
|---|---|---|---|
| `POST /intent`, `/confirm`, `/arm`, `/resume` | Spoofing a channel: the decoder or a script claims to be the gaze tracker | The channel is taken from the device key, never from the request; a key for one channel cannot act as another (403) | A compromised device acts as its own channel |
| same | Decoder confirms its own output | The neural channel is never a confirmation channel (profile validation) | none in the layer |
| `POST /channels` (issue key) | Account-token holder adds a confirmation key | Once a gaze, switch, voice or EMG key exists, new keys need one of those keys | The token holder can revoke the user's keys and re-enrol; this stops the body, breaks the user's devices and is audited, so it is visible but not prevented |
| `DELETE /channels/{c}` | Denial of service by revoking keys | Revocation stops the body (safe, not harmful) | The user loses control until re-enrolment |
| `POST /stop`, `/standby` | Abuse of keyless stop | Stop and standby only make the body safer | Nuisance stops |
| `POST /telemetry`, `GET /next`, `POST /done` | Fake telemetry keeps a movement running after the real input died | Body key required; the adapter enforces the watchdog from the command locally | A compromised body adapter can ignore its own watchdog; the hardware e-stop is the backstop |
| any | Replay of a captured request | TLS in deployment; confirmations name the pending id and expire after 5 s | Without TLS, a key can be sniffed (keys are bearer secrets) |
| database copy / backup | Reading profiles and audit | AES-256-GCM sealing with a key outside the database (DATA_KEY or a 0600 key file) | Whoever has the key file and the database can read both; keep them on different storage |
| database write access | Editing or deleting audit entries | Hash chain over plaintext; retention keeps an anchor hash; verification fails on edits | Truncating the newest entries is not detected without an external copy of the latest hash |
| server operator | Reads keys or data in memory | Key hashes only are stored | The operator is trusted; self-hosting is recommended |
| profile `PUT` | Weakening safety settings (e.g. removing confirmation) | Only user channels may change the profile; validation demands a confirmation channel; the body stops on change | A user can choose looser thresholds; that is their decision and is audited |

## Recommendations not yet implemented
1. Hardware-backed device keys (secure element or TPM) and signed requests instead of bearer keys.
2. Key rotation with expiry, and a second factor (for example a physical switch press) to approve enrolment after a
   full revocation.
3. Export the latest audit hash to a place the server cannot rewrite (the user's phone, or a transparency log), so that
   truncation is detected.
4. Mandatory TLS with certificate pinning in the adapters.
5. An independent security review before any use with a physical body.
