# Mersal — LAN transfer core (phases 0–2) design

Mersal sends files, text and links between a user's own devices on the same Wi-Fi.
It has no account, no server and no internet use. This document covers the shared
protocol core plus working Desktop (JVM) and Android apps. iOS networking, OS share
entry points, tray/menu-bar polish and clipboard sync come later.

## Scope

- Remove the Web (js/wasm) targets and the `webApp` module. Browsers can't do mDNS or listening sockets.
- Keep the iOS targets compiling `commonMain`. iOS transport is a later phase.
- Put the protocol, pairing, session state machines, trust store and UI in `commonMain`.
- Share JVM + Android networking (JSSE TLS, BouncyCastle identity) in a custom `jvmShared` source set.
- Discovery uses JmDNS on desktop and NsdManager on Android.

## Identity

- Each device has a random `deviceId` (UUID string) and an EC P-256 key pair with a
  self-signed X.509 certificate (CN = deviceId, valid 20 years). Both are generated on
  first launch and persisted.
- **Fingerprint** = SHA-256 of the certificate DER, which is 32 bytes. It is displayed
  and stored as lowercase hex (64 chars).

## Discovery

- Service type: `_mersal._tcp.local.`
- TXT keys: `id` (deviceId), `name` (device name), `platform` (`android` | `desktop` | `ios`), `v` (`1`).
- Peers whose `id` equals our own are ignored.

## Transport

- TLS 1.3 over TCP with mutual auth. Both sides present their self-signed certificate.
- The TLS layer accepts any certificate. Trust is enforced at the application layer
  with the peer fingerprint and the trust store.
- Each send or receive must complete within 60 s, or the connection is dropped
  ("disconnected"). A receive that runs while a user decides (the pairing confirmation,
  an incoming offer, or the sender waiting for ACCEPT/REJECT) may wait up to 10 minutes.
- At most 32 incoming connections are served at once, and at most 4 per remote IP.
  Excess connections are closed right after accept, before the TLS handshake.

## Frame format

Each frame is `type: u8`, `length: u32 big-endian`, then `payload` (`length` bytes).

| Type | Name | Payload |
|------|------|---------|
| 0x01 | HELLO | JSON `Hello` |
| 0x02 | PAIR_CONFIRM | JSON `PairConfirm` |
| 0x03 | PAIR_REVEAL | JSON `PairReveal` |
| 0x10 | OFFER | JSON `Offer` |
| 0x11 | ACCEPT | empty |
| 0x12 | REJECT | JSON `Reject` |
| 0x20 | CHUNK | raw bytes, 1..65536 |
| 0x21 | ITEM_END | JSON `ItemEnd` |
| 0x30 | DONE | empty |
| 0x7F | ERROR | JSON `ErrorMsg` |

- `MAX_PAYLOAD` = 65536 bytes for every frame type.
- If a decoder sees a larger declared length, an unknown type, or a truncated payload,
  it raises `ProtocolException`.
- JSON messages:
  - `Hello{protocolVersion:Int=1, deviceId, deviceName, platform, intent:"pair"|"transfer", nonce:String?, commit:String?}`.
    For intent=pair the client's HELLO carries neither `nonce` nor `commit`; the server's HELLO
    carries `commit` = base64(SHA-256(nonceS)), where nonceS is 32 random bytes, and no nonce.
    A received `deviceName` is cut to 64 chars.
  - `PairReveal{nonce:String}`, base64 of a 32-byte nonce. Both sides send one, in order: the
    client's nonceC first, then the server's nonceS.
  - `PairConfirm{accepted:Boolean}`
  - `Offer{transferId, items:[OfferItem]}` with `OfferItem{name, size:Long, mime, kind:"file"|"text"|"link", text:String?}`. For text/link, the content is in `text` and `size` is its UTF-8 byte length.
  - `Reject{reason:"declined"|"untrusted"|"busy"}`
  - `ItemEnd{index:Int, sha256:String}`, where `sha256` is lowercase hex.
  - `ErrorMsg{code, message}`
- If a peer's `protocolVersion` != 1, the other side answers ERROR{code:"version"} and closes.

## Pairing

The server (the responder) commits first, as in Bluetooth Secure Simple Pairing:

1. The client connects and sends HELLO(intent=pair) with no nonce and no commit. A pair HELLO
   that carries either is answered with ERROR{protocol}.
2. The server picks nonceS (32 random bytes) and replies HELLO(intent=pair, commit=base64(SHA-256(nonceS))).
3. The client checks that the commit decodes to 32 bytes (else ERROR{protocol}) and sends
   PAIR_REVEAL{nonceC}.
4. The server checks that nonceC is 32 bytes (else ERROR{protocol}) and only then sends
   PAIR_REVEAL{nonceS}. It never sends nonceS before it has nonceC.
5. The client checks SHA-256(nonceS) == commit; on a mismatch it sends ERROR{protocol} and fails
   with "protocol". Neither side computes or shows a code before both reveals.
6. Both sides compute `code = u32be(SHA-256(fpC ‖ fpS ‖ nonceC ‖ nonceS)[0..4]) mod 10000`,
   zero-padded to 4 digits. fp is the raw 32 bytes and C is always the connecting side.
7. Each side shows the code and asks the user. Each sends PAIR_CONFIRM{accepted}.
8. Pairing succeeds only if both accepted. Each side then stores
   `TrustedPeer{deviceId, name, fingerprint}` (the fingerprint observed in TLS).
   Re-pairing the same deviceId replaces the old entry. If that deviceId is already trusted
   under a different fingerprint, the pairing dialog warns "This will replace your existing
   pairing with <name>".

Why commit/reveal: the code has only 10^4 values. If one side could choose its nonce after
seeing the other's, a man in the middle could try about 10^4 nonces until both victims see the
same code. With the commitment nonceS is fixed before nonceC is known, and nonceC is fixed
before nonceS is revealed, so a forced match succeeds with probability only 1/10^4 per attempt.

Why the responder commits: with the client committing, a man in the middle posing as a client
could learn the server's nonce, compute the server's code and abort before revealing, without
the server's user ever seeing a prompt; about 10^4 such silent attempts let it match the code
the real client already shows. With the responder committing, every attempt in which an
attacker learns a code is visible to a user: the server reveals nonceS only after receiving
nonceC and then shows its prompt, and the client side is the user-initiated one, so a failed
attempt there needs the user to press Pair again and is reported to them.

Rate limit (defense in depth): every incoming pair attempt counts as a failure unless it
ends paired or the local user actively declined (a peer that drops after the reveal has learned
a code even if the prompt vanished before anyone saw it). Refused attempts are answered
ERROR{code:"busy"} and closed:
- per remote IP: at most 1 attempt in flight; after 3 failures within 60 s, refused for 60 s;
- globally: more than 10 failures within 60 s from any IPs refuse everyone for 60 s. Attempts
  in flight reserve this budget when admitted, so a parallel burst cannot overshoot it.
At most 1024 IPs are tracked (oldest forgotten first). A client that receives ERROR{busy}
fails with "busy" and tells the user "Pairing refused — too many attempts, try again in a minute".

## Transfer

1. The client connects and sends HELLO(intent=transfer). The server replies HELLO(intent=transfer).
2. The client sends OFFER.
3. The receiver decides:
   - If the peer fingerprint is trusted under that deviceId, accept automatically.
   - Else if the policy is `ONLY_MY_DEVICES`, send REJECT{untrusted}.
   - Otherwise ask the user and send ACCEPT or REJECT{declined}. If another offer is
     already waiting for the user, send REJECT{busy} without asking.
4. After ACCEPT, the sender handles each `file` item in order. It sends CHUNK frames
   totalling exactly `size` bytes, then ITEM_END{index, sha256}. Text and link items
   send nothing extra. The sender ends with DONE.
5. The receiver writes each file to a temp name and checks size and sha256. On
   success it renames the file to its final sanitized name. On a mismatch it deletes
   the file, sends ERROR{code:"integrity"} and aborts the transfer.
6. Received text goes to the clipboard. Received links are shown with an Open button
   and are never opened automatically.

## Received file names

- Remove path components (both `/` and `\`). Remove control chars (< 0x20, 0x7F,
  C1 0x80-0x9F), bidi controls (U+202A-U+202E, U+2066-U+2069), U+200E, U+200F
  and the characters `:*?"<>|`. Trim surrounding spaces and dots.
- If the result is empty, use `file`.
- Truncate to 200 chars while keeping the extension.
- If a file with that name exists, use `name (1).ext`, `name (2).ext`, and so on.
- Desktop saves to `~/Downloads/Mersal`. Android saves to the app-specific external
  `Download/Mersal` directory in this phase (MediaStore comes later).

## UI (Compose, shared)

- **Home:** this device's name, plus a list of nearby devices marked Paired or New.
  Each device has a **Pair** action (New) or **Send file** and **Send text** actions (Paired).
- **Pairing dialog:** the 4-digit code with Match and Cancel. It shows on both sides.
- **Incoming offer dialog** (untrusted sender, ASK policy): the sender's claimed name
  marked "Unknown device", the item count and total size, the items, and Accept or Decline.
- **Received list:** recent items. Files show their path. Text shows "Copied". Links
  show an Open button. A received file is never opened on desktop: it has a
  "Show in folder" button; Android opens it with ACTION_VIEW (sandboxed viewers).
- File names are shown truncated in the middle, so the real extension is always visible.
- **Settings:** device name and policy (`ASK` | `ONLY_MY_DEVICES`).
