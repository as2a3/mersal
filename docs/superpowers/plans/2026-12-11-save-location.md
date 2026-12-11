# Received-files Save Location Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Received files go to Downloads by default on Android (public `Download/Mersal`), stay in the app folder on iOS and `~/Downloads/Mersal` on desktop, and Settings lets the user see, change and reset the folder on all three platforms.

**Architecture:** A common `SaveFolderCore` owns the stored choice, the fallback-to-default rule and the UI state; each platform wraps it in a `SaveFolder` (picker + label) and builds the `FileSink` for each receive session from it. `NodePlatform.fileSink()` is already called once per session, so the node and transfer code do not change. Android gets two new sinks (MediaStore, SAF tree), iOS one (file-coordinated, for iCloud/provider folders).

**Tech Stack:** Kotlin Multiplatform, Compose Multiplatform 1.13, Android MediaStore + Storage Access Framework, UIKit `UIDocumentPickerViewController` + security-scoped bookmarks + `NSFileCoordinator`, AWT `FileDialog`.

**Spec:** `docs/superpowers/specs/2026-12-11-save-location-design.md`

## Global Constraints

- Android minSdk 31; no storage permissions of any kind (no `MANAGE_EXTERNAL_STORAGE`, no `WRITE_EXTERNAL_STORAGE`).
- Default Android location: MediaStore Downloads, `RELATIVE_PATH = "Download/Mersal"`.
- Default desktop location: `~/Downloads/Mersal`. Default iOS location: app Documents (as today).
- A folder the user picks is used as-is, no `Mersal` subfolder.
- Never overwrite: final names use `FileNames.unique` ("name (n).ext").
- A chosen folder that is no longer usable → clear the choice, use the default, tell the user once via `MersalViewModel.reportInfo`.
- A change applies to the next receive session; received files are never moved.
- Every user-facing string exists in both `EnStrings` and `ArStrings` in `i18n/Strings.kt`.
- Delete any temporary screenshot test in `desktopApp/src/test` before committing.
- Commits end with `Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>`; branch `development`; do not push.

## Review Focus

1. Android: the user revokes access to the picked folder in system settings, or deletes it → next receive lands in `Download/Mersal`, a notice is shown, Settings shows the default (Task 1 test `droppedChoiceFallsBackAndNotifiesOnce`; manual check in Task 6).
2. Same file name received twice into the MediaStore default or a SAF folder → second becomes "name (1).ext", the first is untouched (manual check in Task 6, unit-tested for the name choice through `FileNames.unique`).
3. Opening a file received before this change (plain path) and after (content URI) from the thread on Android → both open (Task 6 manual check; `revealFile` branches on `content://`).
4. iOS: picking "iCloud Drive › Downloads" and receiving while iCloud is still uploading the previous file → coordinated write succeeds, no partial `.part` left in the folder (Task 7 test `commitMovesIntoFolderWithUniqueName` + manual).
5. A transfer cancelled mid-file on any sink → no visible partial file remains (MediaStore pending row deleted, SAF temp doc deleted, iOS temp removed) (Task 1 covers the core; each sink's `discard` test or manual check).

---

### Task 1: Common `SaveFolder` core

**Files:**
- Create: `shared/src/commonMain/kotlin/com/aslan/mersal/platform/SaveFolder.kt`
- Test: `shared/src/commonTest/kotlin/com/aslan/mersal/platform/SaveFolderCoreTest.kt`

**Interfaces:**
- Consumes: `com.aslan.mersal.ui.theme.TextStore` (`load(): String?`, `save(text: String)`).
- Produces:
  ```kotlin
  data class SaveFolderState(val customName: String?) { val isDefault get() = customName == null }
  interface SaveFolder {
      val state: StateFlow<SaveFolderState>
      /** Localized label of the default folder, e.g. "Download/Mersal". */
      val defaultLabel: String
      fun choose()
      fun reset()
  }
  object NoSaveFolder : SaveFolder   // previews/tests: default state, no-ops, defaultLabel = ""
  class SaveFolderCore<F : Any>(
      store: TextStore,
      open: (stored: String) -> F?,   // null = no longer usable
      name: (F) -> String,
  ) {
      val state: StateFlow<SaveFolderState>
      var onDropped: () -> Unit       // set by the app after the view model exists
      /** The usable chosen folder, or null for the default; drops an unusable choice (store cleared, state default, onDropped() once). */
      fun current(): F?
      fun set(stored: String, folder: F)
      fun reset()
  }
  ```
  An empty or blank stored string means default. `state` is computed at construction by calling `open` on the stored value (dropping it silently if unusable — `onDropped` is not yet wired at startup; the fallback notice matters at receive time).

- [ ] **Step 1: Write the failing tests** — a `FakeStore(var text: String?)` and `open = { if (it in usable) it else null }`, `name = { "N:$it" }`:
  - `defaultWhenNothingStored`: `current() == null`, `state.value == SaveFolderState(null)`.
  - `setPersistsAndShowsName`: `set("a","a")` → store text `"a"`, `current() == "a"`, `state.value.customName == "N:a"`.
  - `resetClears`: after set, `reset()` → store text `""`, `current() == null`, `isDefault`.
  - `droppedChoiceFallsBackAndNotifiesOnce`: stored `"a"`, usable contains `"a"` at construction, then remove it; `current()` twice → both `null`, `onDropped` called exactly 1 time, store `""`, state default.
  - `unusableAtStartupIsDroppedSilently`: stored `"gone"` → state default, store `""`, `onDropped` 0 calls.
- [ ] **Step 2:** Run `./gradlew :shared:testAndroidHostTest --tests '*SaveFolderCoreTest*'` → FAIL (unresolved `SaveFolderCore`).
- [ ] **Step 3:** Implement `SaveFolder.kt` per Interfaces. Guard `current()`/`set`/`reset` with a lock (`kotlinx.atomicfu.locks.SynchronizedObject` + `synchronized`, or the project's existing pattern) — `fileSink()` runs on IO threads, the picker callback on the main thread.
- [ ] **Step 4:** Re-run → PASS.
- [ ] **Step 5:** Commit `feat(storage): save folder core with fallback to default`.

### Task 2: Strings and the Settings section

**Files:**
- Modify: `shared/src/commonMain/kotlin/com/aslan/mersal/i18n/Strings.kt`
- Modify: `shared/src/commonMain/kotlin/com/aslan/mersal/ui/SettingsScreen.kt`
- Modify: `shared/src/commonMain/kotlin/com/aslan/mersal/App.kt` (signature + both `SettingsScreen(...)` calls, lines ~47 and ~109/118)
- Modify callers of `App(...)`: `androidApp/.../MainActivity.kt` (incl. preview), `desktopApp/.../main.kt:143`, `shared/src/iosMain/.../MainViewController.kt:264` — pass `NoSaveFolder` for now.
- Test: `shared/src/commonTest/kotlin/com/aslan/mersal/i18n/` existing strings-parity test if present; else none (UI).

**Interfaces:**
- Consumes: `SaveFolder`, `NoSaveFolder` (Task 1).
- Produces: `App(vm, picker, saveFolder: SaveFolder = NoSaveFolder, backHandler = ...)`; `SettingsScreen(c, saveFolder, onBack)`; strings:

  | key | en | ar |
  |---|---|---|
  | `receivedFiles` | Received files | الملفات المستلمة |
  | `changeFolder` | Change | تغيير |
  | `resetFolder` | Reset to default | استعادة الافتراضي |
  | `downloadsMersal` | Downloads › Mersal | التنزيلات › Mersal |
  | `onMyIphoneMersal` | On My iPhone › Mersal | على الـ iPhone › Mersal |
  | `folderPickFailed(detail)` | Couldn't open the folder picker: $detail | تعذّر فتح منتقي المجلدات: $detail |
  | `saveFolderUnavailable(default)` | The chosen folder is no longer available. Files are saved to $default instead. | المجلد المختار لم يعد متاحاً. ستُحفظ الملفات في $default بدلاً منه. |

- [ ] **Step 1:** Add the strings to the interface, `EnStrings`, `ArStrings`.
- [ ] **Step 2:** In `SettingsScreen`, after the "Who can send" card, add `SectionHeader(s.receivedFiles)` + `MersalCard` showing a folder glyph, `state.customName ?: saveFolder.defaultLabel` (single line, ellipsized in the middle via `displaySafe` if long), a `PrimaryButton(s.changeFolder) { saveFolder.choose() }` and, only when `!state.isDefault`, a `TextButton(s.resetFolder) { saveFolder.reset() }`.
- [ ] **Step 3:** Thread `saveFolder` through `App` and update all three callers with `NoSaveFolder`.
- [ ] **Step 4:** Run `./gradlew :shared:testAndroidHostTest :desktopApp:test :androidApp:assembleDebug :shared:compileKotlinIosSimulatorArm64` → all pass.
- [ ] **Step 5:** Commit `feat(ui): received files section in settings`.

### Task 3: Desktop save folder

**Files:**
- Create: `shared/src/jvmMain/kotlin/com/aslan/mersal/platform/DesktopSaveFolder.kt`
- Modify: `shared/src/jvmSharedMain/kotlin/com/aslan/mersal/node/JvmNodePlatform.kt` (add `fileSinkFactory`), `shared/src/jvmSharedMain/kotlin/com/aslan/mersal/node/JvmMersalNode.kt`
- Modify: `desktopApp/src/main/kotlin/com/aslan/mersal/main.kt`
- Test: `shared/src/jvmTest/kotlin/com/aslan/mersal/platform/DesktopSaveFolderTest.kt`

**Interfaces:**
- Consumes: `SaveFolderCore`, `SaveFolder`, `FileTextStore`, `DirectoryFileSink`.
- Produces:
  ```kotlin
  class DesktopSaveFolder(store: TextStore, val defaultDir: File, private val home: File, private val pickDir: () -> File?) : SaveFolder {
      var onDropped: () -> Unit
      fun sink(): FileSink        // DirectoryFileSink(core.current() ?: defaultDir)
  }
  ```
  `open` = folder exists-or-mkdirs, `isDirectory` and `canWrite()`; stored value = absolute path. `name` = path with `home` prefix shown as `~`. `defaultLabel` = `defaultDir` shown the same way. `choose()` calls `pickDir()` and `set`s a non-null result. `JvmNodePlatform` and the `MersalNode(...)` factory gain `fileSinkFactory: (() -> FileSink)? = null` (null keeps `DirectoryFileSink(saveDir)`).
- [ ] **Step 1: Tests** (temp dirs): `usesDefaultWhenNothingChosen` (sink writes into `defaultDir`), `usesChosenFolder` (`pickDir` returns dir B → after `choose()`, a committed file lands in B, `state.customName == "~/B"` when B is under `home`), `fallsBackWhenChosenFolderDeleted` (delete B, make its parent read-only so mkdirs fails → file lands in default, `onDropped` called once), `resetReturnsToDefault`.
- [ ] **Step 2:** `./gradlew :shared:jvmTest --tests '*DesktopSaveFolderTest*'` → FAIL.
- [ ] **Step 3:** Implement; in `main.kt` build `DesktopSaveFolder(FileTextStore(File(home, ".mersal/save_location")), File(home, "Downloads/Mersal"), File(home)) { pick }`, where `pick` uses `FileDialog` with `System.setProperty("apple.awt.fileDialogForDirectories","true")` around the call on macOS and `JFileChooser(DIRECTORIES_ONLY)` elsewhere; pass `fileSinkFactory = saveFolder::sink` to `MersalNode`, set `saveFolder.onDropped = { vm.reportInfo(strings.saveFolderUnavailable(saveFolder.defaultLabel)) }` after `vm` exists, pass `saveFolder` to `App`.
- [ ] **Step 4:** Tests PASS; `./gradlew :desktopApp:test` PASS.
- [ ] **Step 5:** Commit `feat(desktop): choose where received files are saved`.

### Task 4: Android MediaStore default sink

**Files:**
- Create: `androidApp/src/main/kotlin/com/aslan/mersal/storage/MediaStoreDownloadsSink.kt`

**Interfaces:**
- Produces: `class MediaStoreDownloadsSink(private val resolver: ContentResolver, private val relativePath: String = "Download/Mersal/") : FileSink`
  - `openTemp(name)`: insert into `MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)` with `DISPLAY_NAME = ".mersal-<uuid>.part"`, `RELATIVE_PATH`, `IS_PENDING = 1`; keep `name → uri` in a `ConcurrentHashMap`; return `resolver.openOutputStream(uri, "w")!!.asSink().buffered()`.
  - `exists(name)`: query `DISPLAY_NAME = ? AND RELATIVE_PATH = ?`.
  - `commit(temp, final)`: pick `FileNames.unique(final) { exists(it) }` (try `final` first), `update` `DISPLAY_NAME` + `IS_PENDING = 0`; return `uri.toString()`. If MediaStore still changes the name on conflict, accept it.
  - `discard(temp)`: `resolver.delete(uri)`.
- [ ] **Step 1:** Implement (no unit test: needs a device; verified in Task 6).
- [ ] **Step 2:** `./gradlew :androidApp:assembleDebug` → BUILD SUCCESSFUL.
- [ ] **Step 3:** Commit `feat(android): save received files to Downloads via MediaStore`.

### Task 5: Android SAF tree sink

**Files:**
- Create: `androidApp/src/main/kotlin/com/aslan/mersal/storage/SafTreeSink.kt`

**Interfaces:**
- Produces: `class SafTreeSink(private val context: Context, private val tree: Uri) : FileSink` using `DocumentFile.fromTreeUri` (add `androidx.documentfile:documentfile` to `gradle/libs.versions.toml` + `androidApp/build.gradle.kts`).
  - `openTemp`: `createFile("application/octet-stream", ".mersal-<uuid>.part")` in the tree; stream into it.
  - `exists(name)`: `tree.findFile(name) != null`.
  - `commit`: free name via `FileNames.unique`, `renameTo(name)`; if rename fails, fall back to create the final document and copy the temp into it, then delete the temp. Return the document URI string.
  - `discard`: delete the temp document.
  - `companion fun usable(context, tree): Boolean` = tree URI in `contentResolver.persistedUriPermissions` with read+write, and `DocumentFile.fromTreeUri(...)?.let { it.isDirectory && it.canWrite() } == true`.
- [ ] **Step 1:** Implement.
- [ ] **Step 2:** `./gradlew :androidApp:assembleDebug` → BUILD SUCCESSFUL.
- [ ] **Step 3:** Commit `feat(android): save received files to a chosen folder`.

### Task 6: Android wiring, picker and opening content URIs

**Files:**
- Create: `androidApp/src/main/kotlin/com/aslan/mersal/storage/AndroidSaveFolder.kt`
- Modify: `androidApp/src/main/kotlin/com/aslan/mersal/MersalApp.kt` (node creation line ~64–65, `revealFile` ~45), `androidApp/src/main/kotlin/com/aslan/mersal/MainActivity.kt`

**Interfaces:**
- Consumes: Tasks 1, 2, 4, 5; `fileSinkFactory` from Task 3.
- Produces: `class AndroidSaveFolder(context: Context, store: TextStore) : SaveFolder` with `var launcher: (() -> Unit)?` (set by `MainActivity`), `fun onPicked(uri: Uri?)`, `fun sink(): FileSink` (= `SafTreeSink` for `current()`, else `MediaStoreDownloadsSink`), `defaultLabel = strings.downloadsMersal`, `name` = `DocumentFile.fromTreeUri(...).name`.
  - `onPicked`: `takePersistableUriPermission(uri, READ|WRITE)`, release the previous tree's permission, `core.set(uri.toString(), uri)`.
  - `reset()`: release the permission, `core.reset()`.
  - `choose()` with no launcher (no activity) → `vm.reportError(folderPickFailed(...))`.
- [ ] **Step 1:** In `MersalApp`, store at `File(filesDir, "save_location")`; pass `fileSinkFactory = saveFolder::sink`; keep the old `saveDir` only as the legacy plain-path root for `revealFile`. Set `onDropped` after `vm`.
- [ ] **Step 2:** `revealFile(path)`: `if (path.startsWith("content://")) Uri.parse(path) else FileProvider.getUriForFile(...)`, rest unchanged.
- [ ] **Step 3:** `MainActivity`: `registerForActivityResult(ActivityResultContracts.OpenDocumentTree())` → `saveFolder.onPicked(it)`; set `saveFolder.launcher = { treePicker.launch(null) }` in `onCreate`, clear in `onDestroy`; pass `saveFolder` to `App`.
- [ ] **Step 4:** `./gradlew :androidApp:assembleDebug :shared:testAndroidHostTest` → pass.
- [ ] **Step 5: Manual check on a device/emulator** (record results in the PR/commit body):
  1. Fresh install, receive a file → in Files › Downloads › Mersal; opens from the thread.
  2. Receive the same name again → "name (1).ext".
  3. Settings › Change → pick a folder; receive → file is there; Settings shows its name; Reset button visible.
  4. Delete that folder in Files; receive → lands in Downloads/Mersal, notice shown, Settings shows default.
  5. Cancel a transfer mid-file → no `.part`/partial file visible in Downloads.
  6. Uninstall → files in Downloads/Mersal remain.
- [ ] **Step 6:** Commit `feat(android): pick the received files folder in settings`.

### Task 7: iOS coordinated sink and save folder

**Files:**
- Create: `shared/src/iosMain/kotlin/com/aslan/mersal/platform/IosCoordinatedFileSink.kt`
- Create: `shared/src/iosMain/kotlin/com/aslan/mersal/platform/IosSaveFolder.kt`
- Modify: `shared/src/iosMain/kotlin/com/aslan/mersal/node/IosNodePlatform.kt` (add `fileSinkFactory: (() -> FileSink)? = null`), `shared/src/iosMain/kotlin/com/aslan/mersal/MainViewController.kt`
- Test: `shared/src/iosTest/kotlin/com/aslan/mersal/platform/IosCoordinatedFileSinkTest.kt`

**Interfaces:**
- Produces:
  - `class IosCoordinatedFileSink(folder: NSURL, tempDir: String = NSTemporaryDirectory()) : FileSink` — temps are an `IosDirectoryFileSink(tempDir)`-style unique file in `tempDir`; `commit` runs `NSFileCoordinator().coordinateWritingItemAtURL(folder, NSFileCoordinatorWritingForMerging)` and inside it picks `FileNames.unique(final)` against `NSFileManager.fileExistsAtPath` and `moveItemAtURL` (falls back to copy+remove across volumes); returns the target path. `exists` checks the folder; `discard` removes the temp.
  - `class IosSaveFolder(store: TextStore, private val defaultDir: String) : SaveFolder` with `fun sink(): FileSink` (= `IosCoordinatedFileSink(current)` or `IosDirectoryFileSink(defaultDir)`), `var onDropped`. Stored value = base64 bookmark (`bookmarkDataWithOptions(0)` / `URLByResolvingBookmarkData` with `bookmarkDataIsStale` → re-save). `open` calls `startAccessingSecurityScopedResource()` and keeps every started URL in a set for the run (never stopped, per spec). `choose()` presents `UIDocumentPickerViewController(forOpeningContentTypes = listOf(UTTypeFolder))` via the top view-controller helper in `IosFilePicker.kt`. `defaultLabel = strings.onMyIphoneMersal`; `name` = `lastPathComponent`.
- [ ] **Step 1: Tests** (`IosCoordinatedFileSinkTest`, plain temp folder as target): `commitMovesIntoFolderWithUniqueName` (existing "a.txt" → commit yields ".../a (1).txt", bytes match, temp dir has no `.part` left), `discardRemovesTemp`.
- [ ] **Step 2:** `./gradlew :shared:iosSimulatorArm64Test --tests '*IosCoordinatedFileSinkTest*'` → FAIL.
- [ ] **Step 3:** Implement both classes; wire in `MainViewController` (`UserDefaultsTextStore("mersal.saveLocation")`, `fileSinkFactory = saveFolder::sink`, `onDropped` → `reportInfo`, `App(app.viewModel, app.picker, app.saveFolder)`).
- [ ] **Step 4:** Tests PASS; `:shared:compileKotlinIosSimulatorArm64`, `:shared:compileTestKotlinIosSimulatorArm64` and the xcodebuild simulator build pass.
- [ ] **Step 5: Manual check (simulator):** Change → iCloud Drive › Downloads (or On My iPhone › any folder); receive → file appears there; "Show in Files" opens it; Reset → next file goes to the app folder.
- [ ] **Step 6:** Commit `feat(ios): choose where received files are saved`.

### Task 8: Full verification

- [ ] Run `:shared:testAndroidHostTest`, `:desktopApp:test`, `:androidApp:assembleDebug`, `:shared:compileKotlinIosSimulatorArm64`, `:shared:compileTestKotlinIosSimulatorArm64`, xcodebuild iosApp (simulator, `CODE_SIGNING_ALLOWED=NO`). Only the known environmental `JmDnsDiscoveryTest` failure is acceptable.
- [ ] Check with a temporary screenshot test that the Settings section reads correctly in en and ar, light and dark; delete the test.
