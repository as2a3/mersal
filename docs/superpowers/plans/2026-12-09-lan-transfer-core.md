# Mersal LAN Transfer Core Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Desktop (JVM) and Android Mersal apps that discover each other on Wi-Fi, pair with a 4-digit code, and send files, text and links over mutually authenticated TLS.

**Architecture:** The protocol, frame codec, pairing and transfer state machines, trust store and Compose UI live in `shared/commonMain` and are tested with in-memory channels. JSSE/BouncyCastle TLS and identity live in a custom `jvmShared` source set used by both `jvmMain` and `androidMain`. Discovery is platform-specific: JmDNS in `jvmMain` and NsdManager in `androidMain`. `MersalNode` (jvmShared) wires everything together behind the common `NodeController` interface, which the UI consumes.

**Tech Stack:** Kotlin 2.5 Multiplatform, Compose Multiplatform 1.13, kotlinx-coroutines, kotlinx-serialization-json, kotlinx-io, org.kotlincrypto.hash:sha2, BouncyCastle (bcpkix-jdk18on), JmDNS, Android NsdManager.

**Spec:** `docs/superpowers/specs/2026-12-09-lan-transfer-core-design.md`

## Global Constraints

- Package root: `com.aslan.mersal`. Subpackages: `protocol`, `pairing`, `transfer`, `trust`, `discovery`, `node`, `ui`, `platform`.
- Targets after Task 1: `jvm`, `android`, `iosArm64`, `iosSimulatorArm64`. No js/wasm.
- `commonMain` must compile for iOS: no `java.*` imports there. Check with `./gradlew :shared:compileKotlinIosSimulatorArm64`.
- Every new dependency goes in `gradle/libs.versions.toml`. Use the latest stable version that resolves from Maven Central or Google.
- Service type `_mersal._tcp.local.`. TXT keys `id`, `name`, `platform`, `v`=`1`.
- Frame header: `u8 type` + `u32 BE length`. `MAX_PAYLOAD = 65536`. Type codes exactly as in the spec table: HELLO 0x01, PAIR_CONFIRM 0x02, PAIR_REVEAL 0x03, OFFER 0x10, ACCEPT 0x11, REJECT 0x12, CHUNK 0x20, ITEM_END 0x21, DONE 0x30, ERROR 0x7F.
- Pairing is commit/reveal with the responder committing (Bluetooth SSP order): the client's HELLO(pair) carries no nonce or commit; the server's HELLO carries `commit` = base64(SHA-256(nonceS)); the client then sends PAIR_REVEAL(nonceC), and only after that does the server send PAIR_REVEAL(nonceS), which the client checks against the commit. Incoming pair attempts are rate-limited per IP and globally; refusals are ERROR{busy}, surfaced to the client as Failed("busy") (see the spec's Pairing section).
- Pairing code: `u32be(SHA-256(fpC ‖ fpS ‖ nonceC ‖ nonceS)[0..4]) mod 10000`, zero-padded to 4 digits. C is the connecting side.
- Fingerprint = SHA-256(cert DER), shown as lowercase hex.
- Identity key: EC P-256, self-signed, CN = deviceId, validity 20 years. TLS protocol `TLSv1.3`, client auth required.
- JSON uses `Json { ignoreUnknownKeys = true; encodeDefaults = true }`.
- Commits end with the line `Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>`.

## Review Focus

1. **Hostile file names** in an OFFER (`../../.bashrc`, `C:\x`, `con:`, an empty name, a 300-char name). The file must land inside the save dir with a sanitized name. Pinned in Task 4 and Task 7.
2. **Peer sends more or fewer bytes than declared, or a wrong hash.** No file is left behind, ERROR{integrity} is sent, and the receiver doesn't hang. Pinned in Task 7.
3. **Known deviceId but a different certificate** (an impersonator). Treat the sender as untrusted, not auto-accepted. Pinned in Task 7 and Task 9.
4. **Peer disconnects mid-pairing or mid-transfer.** The session ends with a failure state, and no coroutine or socket leaks. Pinned in Task 6, Task 7 and Task 9.
5. **Oversized or garbage frame header** (length 0xFFFFFFFF, unknown type). Raise `ProtocolException` without allocating the declared size. Pinned in Task 2.

---

### Task 1: Build setup — drop web, add dependencies, jvmShared source set

**Files:**
- Modify: `settings.gradle.kts`, `shared/build.gradle.kts`, `gradle/libs.versions.toml`, `build.gradle.kts`, `README.md`
- Delete: `webApp/`, `shared/src/jsMain`, `shared/src/wasmJsMain`, `shared/src/webTest`, `shared/src/commonMain/kotlin/com/aslan/mersal/Greeting.kt`, `GreetingUtil.kt`
- Create: `shared/src/jvmSharedMain/kotlin/com/aslan/mersal/platform/JvmShared.kt` (marker `internal object JvmShared`)
- Test: `shared/src/jvmTest/kotlin/com/aslan/mersal/platform/JvmSharedSmokeTest.kt`

**Interfaces:**
- Produces: the source set `jvmSharedMain` (dependsOn commonMain; jvmMain and androidMain dependOn it). Its dependencies are bcpkix-jdk18on and bcprov-jdk18on. commonMain dependencies: kotlinx-coroutines-core, kotlinx-serialization-json, kotlinx-io-core, kotlincrypto sha2. commonTest dependencies: kotlinx-coroutines-test. jvmMain dependency: jmdns. Apply the plugin `org.jetbrains.kotlin.plugin.serialization`.

- [ ] **Step 1:** Remove `include(":webApp")` and delete the web files and source sets listed above. Remove `js {}`, `wasmJs {}`, `jsMain` dependencies and `wrappers-browser` from the catalog. Delete Greeting/GreetingUtil and update `App.kt` so it no longer references them (a placeholder `Text("Mersal")` is fine). Update the template tests (`SharedCommonTest` etc.) that reference removed code, and delete them if they only tested Greeting.
- [ ] **Step 2:** Add the dependencies and serialization plugin. Create `jvmSharedMain` with `applyDefaultHierarchyTemplate()` and then:
  ```kotlin
  val jvmSharedMain by creating { dependsOn(commonMain.get()) }
  jvmMain.get().dependsOn(jvmSharedMain); androidMain.get().dependsOn(jvmSharedMain)
  ```
- [ ] **Step 3:** Write `JvmSharedSmokeTest`, which asserts `org.bouncycastle.jce.provider.BouncyCastleProvider().name == "BC"` and `JvmShared` is reachable.
- [ ] **Step 4:** Run `./gradlew :shared:jvmTest :shared:compileKotlinIosSimulatorArm64 :androidApp:assembleDebug :desktopApp:compileKotlin`. Expected: BUILD SUCCESSFUL.
- [ ] **Step 5:** Commit `build: drop web target, add jvmShared source set and core deps`.

### Task 2: Frame codec and protocol messages

**Files:**
- Create: `shared/src/commonMain/kotlin/com/aslan/mersal/protocol/Frame.kt`, `Messages.kt`, `FrameCodec.kt`, `FrameChannel.kt`
- Test: `shared/src/commonTest/kotlin/com/aslan/mersal/protocol/FrameCodecTest.kt`

**Interfaces:**
- Produces:
  - `enum class FrameType(val code: Int) { HELLO(0x01), PAIR_CONFIRM(0x02), OFFER(0x10), ACCEPT(0x11), REJECT(0x12), CHUNK(0x20), ITEM_END(0x21), DONE(0x30), ERROR(0x7F) }`
  - `class Frame(val type: FrameType, val payload: ByteArray)` with equals/hashCode on content
  - `const val MAX_PAYLOAD = 65536`
  - `class ProtocolException(message: String) : Exception(message)`
  - `object FrameCodec { fun write(sink: kotlinx.io.Sink, frame: Frame); fun read(source: kotlinx.io.Source): Frame? }` where `read` returns null on clean EOF before any header byte
  - `@Serializable` `Hello`, `PairConfirm`, `Offer`, `OfferItem`, `Reject`, `ItemEnd`, `ErrorMsg`, with field names exactly as in the spec. `enum class Intent { pair, transfer }` and `enum class ItemKind { file, text, link }` serialize to lowercase names.
  - `val ProtocolJson: Json`, plus `inline fun <reified T> Frame.decode(): T` and `fun <reified T> jsonFrame(type: FrameType, msg: T): Frame`
  - `interface FrameChannel : AutoCloseable { suspend fun send(frame: Frame); suspend fun receive(): Frame? }`
  - `fun inMemoryChannelPair(): Pair<FrameChannel, FrameChannel>` (in commonMain, backed by coroutine Channels, for tests and later tasks). Closing one end makes the other's `receive()` return null.

- [ ] **Step 1:** Write tests:
  - `roundTripsEveryType`: write then read each FrameType with a sample payload, and the result is equal.
  - `headerIsTypeThenBigEndianLength`: writing `Frame(ACCEPT, byteArrayOf(9,8))` produces exactly `[0x11,0,0,0,2,9,8]`.
  - `rejectsOversizedLengthWithoutAllocating`: bytes `[0x20,0xFF,0xFF,0xFF,0xFF]` throw ProtocolException.
  - `rejectsUnknownType`: `[0x55,0,0,0,0]` throws.
  - `truncatedPayloadThrows`: `[0x01,0,0,0,5,1,2]` throws.
  - `cleanEofReturnsNull`: an empty source returns null.
  - `helloJsonUsesLowercaseIntent`: the encoded Hello contains `"intent":"pair"`.
  - `inMemoryPairDeliversAndClosePropagates`.
- [ ] **Step 2:** Run `./gradlew :shared:jvmTest --tests '*FrameCodecTest*'`. Expected: FAIL (unresolved).
- [ ] **Step 3:** Implement.
- [ ] **Step 4:** Run the same command plus `:shared:compileKotlinIosSimulatorArm64`. Expected: PASS.
- [ ] **Step 5:** Commit `feat(protocol): frame codec and message types`.

### Task 3: Fingerprint and pairing code

**Files:**
- Create: `shared/src/commonMain/kotlin/com/aslan/mersal/pairing/PairingCode.kt`, `shared/src/commonMain/kotlin/com/aslan/mersal/protocol/Fingerprint.kt`
- Test: `shared/src/commonTest/kotlin/com/aslan/mersal/pairing/PairingCodeTest.kt`

**Interfaces:**
- Produces:
  - `class Fingerprint(val bytes: ByteArray)`, which requires 32 bytes. It has `val hex: String` (lowercase), `companion fun ofHex(hex: String): Fingerprint`, `companion fun ofDer(der: ByteArray): Fingerprint` (SHA-256), and content equality.
  - `fun sha256(bytes: ByteArray): ByteArray` and `fun ByteArray.toHex(): String`, both common, using kotlincrypto.
  - `object PairingCode { fun derive(fpClient: Fingerprint, fpServer: Fingerprint, nonceClient: ByteArray, nonceServer: ByteArray): String }`

- [ ] **Step 1:** Write tests:
  - `knownVector`: `derive(fp(0x01×32), fp(0x02×32), 0x03×32, 0x04×32) == "1920"`.
  - `orderMatters`: swapping both pairs gives `"8764"`.
  - `alwaysFourDigits`: over 200 random inputs, it matches `^\d{4}$`.
  - `sha256Vector`: `sha256("hello mersal".encodeToByteArray()).toHex() == "71272390663ee046def6efe8eec53ccc73636a237c733329a7a3cdf3435d6600"`.
  - `fingerprintHexRoundTrip`.
  - `fingerprintRejectsWrongLength`.
- [ ] **Step 2:** Run `./gradlew :shared:jvmTest --tests '*PairingCodeTest*'`. Expected: FAIL.
- [ ] **Step 3:** Implement.
- [ ] **Step 4:** Rerun the tests. Expected: PASS.
- [ ] **Step 5:** Commit `feat(pairing): fingerprint and 4-digit pairing code`.

### Task 4: Received file naming

**Files:**
- Create: `shared/src/commonMain/kotlin/com/aslan/mersal/transfer/FileNames.kt`
- Test: `shared/src/commonTest/kotlin/com/aslan/mersal/transfer/FileNamesTest.kt`

**Interfaces:**
- Produces: `object FileNames { fun sanitize(raw: String): String; fun unique(name: String, exists: (String) -> Boolean): String }`

- [ ] **Step 1:** Write tests:
  - `sanitize("../../.bashrc") == "bashrc"` (the path is stripped and leading dots trimmed).
  - `sanitize("C:\\Users\\x\\a.txt") == "a.txt"`.
  - `sanitize("con:") == "con"`.
  - `sanitize("a\u0000b\u007f.txt") == "ab.txt"`.
  - `sanitize("") == "file"` and `sanitize(" .. ") == "file"`.
  - `sanitize("x".repeat(300) + ".pdf")` has length 200 and ends with `.pdf`.
  - `sanitize("re:port?.pdf") == "report.pdf"`.
  - `unique("a.txt") { it in setOf("a.txt","a (1).txt") } == "a (2).txt"`.
  - `unique("README") { it == "README" } == "README (1)"`.
- [ ] **Step 2:** Run `./gradlew :shared:jvmTest --tests '*FileNamesTest*'`. Expected: FAIL.
- [ ] **Step 3:** Implement following the spec's "Received file names" rules. The extension is the text after the last `.` when that dot is not at index 0.
- [ ] **Step 4:** Rerun the tests. Expected: PASS.
- [ ] **Step 5:** Commit `feat(transfer): safe received file names`.

### Task 5: Device identity and TLS transport (jvmShared)

**Files:**
- Create: `shared/src/commonMain/kotlin/com/aslan/mersal/platform/Transport.kt` (common interfaces)
- Create: `shared/src/jvmSharedMain/kotlin/com/aslan/mersal/platform/DeviceIdentity.kt`, `TlsTransport.kt`, `SocketFrameChannel.kt`
- Test: `shared/src/jvmTest/kotlin/com/aslan/mersal/platform/TlsTransportTest.kt`

**Interfaces:**
- Consumes: `FrameChannel`, `FrameCodec`, `Fingerprint.ofDer` (Tasks 2–3).
- Produces (common):
  - `interface SecureConnection : FrameChannel { val peerFingerprint: Fingerprint }`
  - `interface SecureTransport { val localFingerprint: Fingerprint; suspend fun listen(port: Int = 0, onConnection: suspend (SecureConnection) -> Unit): Listener; suspend fun connect(host: String, port: Int): SecureConnection }`
  - `interface Listener : AutoCloseable { val port: Int }`
- Produces (jvmShared):
  - `class DeviceIdentity(val deviceId: String, val keyStore: java.security.KeyStore, val certificate: X509Certificate) { val fingerprint: Fingerprint; companion fun loadOrCreate(file: java.io.File, password: CharArray): DeviceIdentity }`. It stores PKCS12 with alias `mersal` and generates the deviceId with `UUID.randomUUID()`.
  - `class TlsTransport(identity: DeviceIdentity, dispatcher: CoroutineDispatcher = Dispatchers.IO) : SecureTransport`. It accepts any certificate at the TLS layer, sets `needClientAuth = true`, and enables only `TLSv1.3`. Each accepted socket runs `onConnection` in its own coroutine and is closed when the callback returns. `SocketFrameChannel` serializes concurrent `send` calls with a Mutex.

- [ ] **Step 1:** Write tests (JUnit via kotlin.test, using `runBlocking` with a timeout):
  - `identityPersistsAcrossLoads`: two `loadOrCreate` calls on the same temp file give the same deviceId and fingerprint.
  - `identityCertHasCnDeviceIdAndEcKey`.
  - `mutualTlsExposesPeerFingerprints`: two identities, A listens on port 0 and B connects to `127.0.0.1`. B's `peerFingerprint == A.fingerprint` and the server-side connection's `peerFingerprint == B.fingerprint`. A HELLO frame round-trips.
  - `serverSeesEofWhenClientCloses`: `receive()` returns null.
  - `negotiatesTls13`.
- [ ] **Step 2:** Run `./gradlew :shared:jvmTest --tests '*TlsTransportTest*'`. Expected: FAIL.
- [ ] **Step 3:** Implement. Use BouncyCastle `JcaX509v3CertificateBuilder` plus `JcaContentSignerBuilder("SHA256withECDSA")`.
- [ ] **Step 4:** Rerun the tests plus `:androidApp:assembleDebug`. Expected: PASS and BUILD SUCCESSFUL.
- [ ] **Step 5:** Commit `feat(platform): device identity and mutual TLS transport`.

### Task 6: Trust store and pairing session

**Files:**
- Create: `shared/src/commonMain/kotlin/com/aslan/mersal/trust/TrustStore.kt`, `shared/src/commonMain/kotlin/com/aslan/mersal/pairing/PairingSession.kt`
- Test: `shared/src/commonTest/kotlin/com/aslan/mersal/trust/TrustStoreTest.kt`, `shared/src/commonTest/kotlin/com/aslan/mersal/pairing/PairingSessionTest.kt`

**Interfaces:**
- Consumes: `FrameChannel`, `inMemoryChannelPair`, `Hello`, `PairConfirm`, `PairingCode`, `Fingerprint`.
- Produces:
  - `interface TextStorage { fun read(): String?; fun write(text: String) }` and `class MemoryTextStorage : TextStorage`
  - `@Serializable data class TrustedPeer(val deviceId: String, val name: String, val fingerprintHex: String)`
  - `class TrustStore(storage: TextStorage) { val peers: StateFlow<List<TrustedPeer>>; fun isTrusted(deviceId: String, fp: Fingerprint): Boolean; fun add(peer: TrustedPeer); fun remove(deviceId: String) }`. `add` replaces an entry with the same deviceId and persists the JSON list.
  - `data class LocalInfo(val deviceId: String, val deviceName: String, val platform: String)`
  - `sealed interface PairingResult { data class Paired(val peer: TrustedPeer) : PairingResult; data class Failed(val reason: String) : PairingResult }`
  - `object PairingSession { suspend fun runClient(ch: FrameChannel, local: LocalInfo, localFp: Fingerprint, peerFp: Fingerprint, nonce: ByteArray = randomNonce(), confirm: suspend (code: String) -> Boolean): PairingResult; suspend fun runServer(ch: FrameChannel, firstHello: Hello, local: LocalInfo, localFp: Fingerprint, peerFp: Fingerprint, nonce: ByteArray = randomNonce(), confirm: suspend (peerName: String, code: String) -> Boolean): PairingResult }`. The server is handed the already-read first HELLO, because the node dispatches on intent. Failure reasons are `"rejected"`, `"peer_rejected"`, `"disconnected"`, `"version"` and `"protocol"`.
  - `fun randomNonce(): ByteArray` (32 bytes, `kotlin.random.Random` for now; jvmShared callers pass a SecureRandom nonce). This is recorded as a ruling.

- [ ] **Step 1:** Write tests:
  - TrustStore: `addPersistsAndReloads`, `addSameDeviceReplaces`, `isTrustedRequiresMatchingFingerprint` (same id with a different fp is false), `remove`.
  - PairingSession over `inMemoryChannelPair`:
    - `bothAcceptYieldsSameCodeAndPaired`: the codes captured on both sides are equal, and with fixed nonces 0x03/0x04 and fps 0x01/0x02 the code is `"1920"`. Each side's `Paired.peer` has the other's id and fp hex.
    - `serverRejects`: client gets `Failed("peer_rejected")` and server gets `Failed("rejected")`.
    - `clientDisconnectsBeforeConfirm`: server gets `Failed("disconnected")` within 1 s.
    - `wrongVersionFails`: a server handed a Hello with protocolVersion=2 sends ERROR{version} and returns `Failed("version")`.
- [ ] **Step 2:** Run `./gradlew :shared:jvmTest --tests '*TrustStoreTest*' --tests '*PairingSessionTest*'`. Expected: FAIL.
- [ ] **Step 3:** Implement. The client sends HELLO(pair, nonce), reads the server HELLO and computes the code. Both sides then send their PAIR_CONFIRM and read the peer's PAIR_CONFIRM concurrently, so neither blocks on the other's user.
- [ ] **Step 4:** Rerun the tests. Expected: PASS.
- [ ] **Step 5:** Commit `feat(pairing): trust store and pairing session`.

### Task 7: Transfer session (sender and receiver)

**Files:**
- Create: `shared/src/commonMain/kotlin/com/aslan/mersal/transfer/TransferSession.kt`, `TransferModels.kt`
- Test: `shared/src/commonTest/kotlin/com/aslan/mersal/transfer/TransferSessionTest.kt`

**Interfaces:**
- Consumes: Tasks 2, 3, 4 and 6 (`TrustStore.isTrusted`, `FileNames`, `LocalInfo`).
- Produces:
  - `sealed interface OutgoingItem { data class File(val name: String, val size: Long, val mime: String, val open: () -> kotlinx.io.Source) ; data class Text(val text: String); data class Link(val url: String) }`
  - `interface FileSink { fun exists(name: String): Boolean; fun openTemp(name: String): kotlinx.io.Sink; fun commit(tempName: String, finalName: String): String /* returns saved path */; fun discard(tempName: String) }` and `class MemoryFileSink : FileSink` (commonMain, for tests: a `files: Map<String, ByteArray>`)
  - `sealed interface ReceivedItem { data class File(val path: String, val name: String, val size: Long); data class Text(val text: String); data class Link(val url: String) }`
  - `enum class ReceivePolicy { ASK, ONLY_MY_DEVICES }`
  - `sealed interface TransferResult { data class Sent(val count: Int); data class Received(val from: Hello, val items: List<ReceivedItem>); data class Rejected(val reason: String); data class Failed(val reason: String) }`
  - `object TransferSession { suspend fun send(ch: FrameChannel, local: LocalInfo, items: List<OutgoingItem>, transferId: String, onProgress: (sentBytes: Long, totalBytes: Long) -> Unit = { _, _ -> }): TransferResult; suspend fun receive(ch: FrameChannel, firstHello: Hello, local: LocalInfo, peerFp: Fingerprint, trust: TrustStore, policy: ReceivePolicy, sink: FileSink, ask: suspend (Hello, Offer) -> Boolean): TransferResult }`
  - Failure reasons are `"integrity"`, `"disconnected"`, `"protocol"` and `"version"`. The final names follow `FileNames.unique(FileNames.sanitize(item.name), sink::exists)`, and the temp name is `".<transferId>-<index>.part"`.

- [ ] **Step 1:** Write tests over `inMemoryChannelPair` + `MemoryFileSink`:
  - `trustedPeerAutoAcceptsFileTextLink`: a 200 000-byte file (crosses the 65536 chunk boundary), "hi" and a link `https://x.y`. Sender gets `Sent(3)`. Receiver gets those 3 items with identical bytes, and `ask` is never called.
  - `untrustedAskDeclined`: Rejected("declined") on both sides, and nothing is written.
  - `onlyMyDevicesRejectsUntrustedWithoutAsking`: Rejected("untrusted").
  - `knownIdWrongFingerprintIsUntrusted`: trust holds the sender id with a different fp, under ONLY_MY_DEVICES, gives Rejected("untrusted").
  - `hostileNameLandsSanitized`: name `"../../evil.sh"` is saved as `"evil.sh"`.
  - `nameCollisionGetsSuffix`.
  - `hashMismatchDiscardsAndReportsIntegrity`: a hand-rolled malicious sender (writing frames directly) sends a wrong sha256. Receiver gets Failed("integrity"), the sink has no files and no temp, and the sender side sees an ERROR frame.
  - `extraBytesBeyondSizeIsIntegrityFailure`.
  - `senderDisconnectsMidFile`: Failed("disconnected"), temp discarded, and it completes within 1 s.
  - `progressReachesTotal`.
- [ ] **Step 2:** Run `./gradlew :shared:jvmTest --tests '*TransferSessionTest*'`. Expected: FAIL.
- [ ] **Step 3:** Implement. Hash incrementally with kotlincrypto `SHA256` while streaming, and never buffer a whole file.
- [ ] **Step 4:** Rerun the tests plus `:shared:compileKotlinIosSimulatorArm64`. Expected: PASS.
- [ ] **Step 5:** Commit `feat(transfer): offer/accept transfer session with integrity checks`.

### Task 8: Discovery (common interface, JmDNS, NsdManager)

**Files:**
- Create: `shared/src/commonMain/kotlin/com/aslan/mersal/discovery/Discovery.kt`
- Create: `shared/src/jvmMain/kotlin/com/aslan/mersal/discovery/JmDnsDiscovery.kt`
- Create: `shared/src/androidMain/kotlin/com/aslan/mersal/discovery/NsdDiscovery.kt`
- Test: `shared/src/commonTest/kotlin/com/aslan/mersal/discovery/AdvertTest.kt`, `shared/src/jvmTest/kotlin/com/aslan/mersal/discovery/JmDnsDiscoveryTest.kt`

**Interfaces:**
- Produces:
  - `const val SERVICE_TYPE = "_mersal._tcp.local."`
  - `data class Advert(val deviceId: String, val name: String, val platform: String, val port: Int) { fun toTxt(): Map<String,String>; companion fun fromTxt(txt: Map<String,String>, port: Int): Advert? }`. `fromTxt` returns null if `id` is missing or `v != "1"`.
  - `data class PeerEndpoint(val advert: Advert, val host: String)`
  - `interface Discovery { val peers: StateFlow<List<PeerEndpoint>>; suspend fun start(self: Advert); suspend fun stop() }`. Implementations drop peers whose `deviceId == self.deviceId`, de-duplicate by deviceId, and remove peers whose service is lost.
  - `class JmDnsDiscovery(bindAddress: java.net.InetAddress? = null) : Discovery`. The service instance name is `"${name} (${deviceId.take(8)})"`.
  - `class NsdDiscovery(context: android.content.Context) : Discovery`. It holds a `WifiManager.MulticastLock` while started, and uses `NsdManager.registerServiceInfoCallback` (API 34+) with a `resolveService` fallback. It reads TXT from `NsdServiceInfo.attributes`. Note that the NsdManager service type has no `.local.` suffix: use `"_mersal._tcp"`.

- [ ] **Step 1:** Write tests:
  - `AdvertTest`: `txtRoundTrip`, `missingIdIsNull`, `wrongVersionIsNull`.
  - `JmDnsDiscoveryTest.twoInstancesSeeEachOther`: two JmDnsDiscovery instances bound to the first non-loopback, up, multicast-capable IPv4 address each advertise. Within 10 s each sees the other and not itself. Use `assumeTrue` (JUnit `Assumptions`) to skip if no such interface exists.
- [ ] **Step 2:** Run `./gradlew :shared:jvmTest --tests '*AdvertTest*' --tests '*JmDnsDiscoveryTest*'`. Expected: FAIL.
- [ ] **Step 3:** Implement both platforms. Add `CHANGE_WIFI_MULTICAST_STATE`, `ACCESS_WIFI_STATE`, `ACCESS_NETWORK_STATE` and `INTERNET` to `androidApp/src/main/AndroidManifest.xml`.
- [ ] **Step 4:** Rerun the tests plus `:androidApp:assembleDebug`. Expected: PASS and BUILD SUCCESSFUL.
- [ ] **Step 5:** Commit `feat(discovery): mDNS discovery for desktop and Android`.

### Task 9: MersalNode — wiring everything behind NodeController

**Files:**
- Create: `shared/src/commonMain/kotlin/com/aslan/mersal/node/NodeController.kt`
- Create: `shared/src/jvmSharedMain/kotlin/com/aslan/mersal/node/MersalNode.kt`, `shared/src/jvmSharedMain/kotlin/com/aslan/mersal/platform/FileStorage.kt` (`FileTextStorage(file)`, `DirectoryFileSink(dir)`, and `OutgoingItem.File` from `java.io.File`)
- Test: `shared/src/jvmTest/kotlin/com/aslan/mersal/node/MersalNodeTest.kt`

**Interfaces:**
- Consumes: everything from Tasks 2–8.
- Produces (common):
  ```kotlin
  data class NearbyDevice(val deviceId: String, val name: String, val platform: String, val paired: Boolean)
  data class PairingPrompt(val peerName: String, val code: String, val respond: (Boolean) -> Unit)
  data class IncomingPrompt(val peerName: String, val items: List<OfferItem>, val respond: (Boolean) -> Unit)
  sealed interface NodeEvent { data class Received(val from: String, val item: ReceivedItem) : NodeEvent; data class Sent(val to: String, val count: Int) : NodeEvent; data class Paired(val name: String) : NodeEvent; data class Error(val message: String) : NodeEvent }
  interface NodeController {
      val localName: StateFlow<String>
      val nearby: StateFlow<List<NearbyDevice>>
      val pairingPrompt: StateFlow<PairingPrompt?>
      val incomingPrompt: StateFlow<IncomingPrompt?>
      val events: SharedFlow<NodeEvent>
      val policy: StateFlow<ReceivePolicy>
      fun pair(deviceId: String)
      fun send(deviceId: String, items: List<OutgoingItem>)
      fun setPolicy(p: ReceivePolicy)
      fun setName(name: String)
      fun unpair(deviceId: String)
  }
  ```
- Produces (jvmShared):
  `class MersalNode(dataDir: java.io.File, saveDir: java.io.File, platform: String, defaultName: String, discovery: Discovery, scope: CoroutineScope) : NodeController { suspend fun start(); suspend fun stop(); val port: Int; fun addManualPeer(endpoint: PeerEndpoint) }`
  - It persists identity (`identity.p12`), trust (`trust.json`) and settings (`settings.json`: name and policy) under dataDir. The PKCS12 password is a fixed app constant for now, recorded as a ruling. Hardening with Keychain/Keystore is a later phase.
  - The incoming dispatcher reads the first frame. It must be a HELLO, and it routes on intent to `PairingSession.runServer` or `TransferSession.receive`. Anything else gets ERROR{protocol}.
  - `nearby` = discovery peers plus manual peers. `paired` is true when the trust store has that deviceId.
  - `send` refuses unpaired devices with `NodeEvent.Error("not paired")`.
  - Pairing on the server side always prompts. Only one prompt is active at a time; a second concurrent request is answered with `PairConfirm(false)`.

- [ ] **Step 1:** Write tests with two nodes in temp dirs, a no-op `Discovery` stub and `addManualPeer` with `127.0.0.1` + the other's port:
  - `pairThenSendFileAndText`: A pairs B and both prompts are auto-answered true by collecting `pairingPrompt`. Both show `paired=true`. A sends a 100 KB file and "hello". B emits Received events and the file bytes in B's saveDir match. Settings and trust survive a restart of B (a new MersalNode on the same dataDir is still paired with A).
  - `sendToUnpairedIsRefused`.
  - `impersonatorWithSameIdIsNotTrusted`: craft a third identity whose Hello claims A's deviceId. With B's policy ONLY_MY_DEVICES the transfer is rejected.
  - `garbageFirstFrameGetsErrorAndClose`.
- [ ] **Step 2:** Run `./gradlew :shared:jvmTest --tests '*MersalNodeTest*'`. Expected: FAIL.
- [ ] **Step 3:** Implement.
- [ ] **Step 4:** Rerun the tests plus the full `:shared:jvmTest` and `:androidApp:assembleDebug`. Expected: PASS.
- [ ] **Step 5:** Commit `feat(node): MersalNode orchestrating discovery, pairing and transfer`.

### Task 10: Compose UI and app wiring (desktop + Android)

**Files:**
- Create: `shared/src/commonMain/kotlin/com/aslan/mersal/ui/MersalViewModel.kt`, `HomeScreen.kt`, `Dialogs.kt`, `SettingsScreen.kt`
- Create: `shared/src/commonMain/kotlin/com/aslan/mersal/platform/PlatformActions.kt` (`interface PlatformActions { fun pickFiles(onPicked: (List<OutgoingItem>) -> Unit); fun copyToClipboard(text: String); fun openLink(url: String); fun openFile(path: String) }`)
- Modify: `shared/src/commonMain/kotlin/com/aslan/mersal/App.kt` → `@Composable fun App(controller: NodeController, actions: PlatformActions)`
- Modify: `desktopApp/src/main/kotlin/com/aslan/mersal/main.kt`, `androidApp/src/main/kotlin/com/aslan/mersal/MainActivity.kt`, `shared/src/iosMain/kotlin/com/aslan/mersal/MainViewController.kt` (iOS: show a "Coming soon" placeholder Composable so it still compiles)
- Create: `androidApp/src/main/kotlin/com/aslan/mersal/MersalApp.kt` (an Application class holding the single MersalNode)
- Test: `shared/src/commonTest/kotlin/com/aslan/mersal/ui/MersalViewModelTest.kt`

**Interfaces:**
- Consumes: `NodeController`, `NodeEvent`, `ReceivedItem`, `OutgoingItem` (Tasks 7 and 9).
- Produces: `class MersalViewModel(controller: NodeController, actions: PlatformActions, scope: CoroutineScope) { val received: StateFlow<List<ReceivedItem>> /* newest first, max 50 */ ; fun sendText(deviceId: String, text: String) /* sends Link if text parses as http(s) URL, else Text */ }`. On `NodeEvent.Received` with Text it calls `actions.copyToClipboard`. It never calls `openLink` automatically.

- [ ] **Step 1:** Write tests with a fake NodeController and a recording PlatformActions:
  - `receivedTextIsCopiedNotOpened`.
  - `receivedLinkIsNotOpenedAutomatically`.
  - `sendTextDetectsLinks`: `"https://a.b/c"` becomes Link and `"hello"` becomes Text.
  - `receivedListCapsAt50NewestFirst`.
- [ ] **Step 2:** Run `./gradlew :shared:jvmTest --tests '*MersalViewModelTest*'`. Expected: FAIL.
- [ ] **Step 3:** Implement the ViewModel and the screens described in the spec's UI section, using Material 3.
  - **Desktop:** `MersalNode(dataDir = ~/.mersal, saveDir = ~/Downloads/Mersal, platform = "desktop", defaultName = InetAddress.getLocalHost().hostName, JmDnsDiscovery())`. It uses `java.awt.FileDialog` (multiple) and `Toolkit` clipboard / `Desktop.browse`.
  - **Android:** `MersalNode(filesDir, getExternalFilesDir(DIRECTORY_DOWNLOADS)/Mersal, "android", Build.MODEL, NsdDiscovery(app))`. It uses `ActivityResultContracts.OpenMultipleDocuments` read through ContentResolver into `OutgoingItem.File`, plus `ClipboardManager` and `ACTION_VIEW`.
  - Start the node on launch and stop it on exit or `onDestroy` of the Application's last activity.
- [ ] **Step 4:** Run `./gradlew :shared:jvmTest :shared:compileKotlinIosSimulatorArm64 :androidApp:assembleDebug :desktopApp:compileKotlin`. Expected: all PASS / BUILD SUCCESSFUL.
- [ ] **Step 5:** Commit `feat(ui): Compose UI with desktop and Android wiring`.
