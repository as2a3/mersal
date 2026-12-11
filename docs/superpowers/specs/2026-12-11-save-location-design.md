# Received-files save location — design

Date: 2026-12-11. Status: draft for approval (builder check done).

## Intent

Today received files land somewhere users cannot easily find, and on Android in a folder that is
**deleted with the app** (`Android/data/<pkg>/files/Download/Mersal`). The user wants received files
to go to the device's normal **Downloads** folder by default on phones, and wants a setting to see
and change that location.

## Goals

- Phones default to Downloads where the OS allows it:
  - Android: public `Download/Mersal`, no permission prompt, files survive uninstall.
  - iOS: the OS gives no app write access to Downloads without the user picking it once, so the
    default stays the app's own folder (visible in Files as "On My iPhone › Mersal"). The user can
    pick Downloads (or any folder) once with the change button.
- Desktop default stays `~/Downloads/Mersal`.
- Settings shows the current location, with **Change** (system folder picker) and **Reset to
  default** (only shown when not on the default).
- A new location applies to the next transfer; files already received stay where they are and
  stay openable from their thread.

## Non-goals

- Moving already-received files when the location changes.
- The settings screen redesign (separate, next task). This adds one section in the current style.
- The iOS share extension (send-only; never receives).

## Anti-goals

- No `MANAGE_EXTERNAL_STORAGE` or legacy storage permissions on Android (Play rejects / unnecessary).
- Never lose a file silently: if a chosen folder is no longer writable (permission revoked, folder
  deleted, bookmark stale), the transfer falls back to the default location and the settings state
  shows the default again; it does not fail the transfer.
- Never overwrite an existing file (keep today's "name (n).ext" behaviour).

## Approaches (decided with the user)

Android:
- **(A) chosen** — MediaStore `Downloads` (`RELATIVE_PATH = Download/Mersal`) as default, no
  permission needed on minSdk 31; Storage Access Framework tree picker
  (`ACTION_OPEN_DOCUMENT_TREE` + persisted URI permission) for a custom folder.
- (B) SAF only, ask on first receive — rejected: extra step, no real default.
- (C) all-files access — rejected: Play policy.

iOS:
- **(1) chosen** — default app Documents folder; Change opens `UIDocumentPickerViewController` for a
  folder, stored as a security-scoped bookmark.
- (2) fixed folder with only "Show in Files" — rejected: user wants it changeable.

Subfolder: files go into a `Mersal` subfolder of Downloads (user agreed). A folder the user picks
explicitly is used as-is (no extra subfolder).

## Design

### Common (shared/commonMain)

- `interface SaveFolder` (new, in `platform/`):
  - `val state: StateFlow<SaveFolderState>` with `SaveFolderState(displayName: String, isDefault: Boolean, canChange: Boolean)`.
    `displayName` is human readable, e.g. "Download/Mersal", "~/Downloads/Mersal", a picked folder's name.
  - `fun choose()` — launches the platform picker; the state updates when the user picks.
  - `fun reset()` — back to default.
- `NodePlatform.fileSink()` is already called once per receive session; each platform's
  implementation reads the current location there, so a change applies to the next transfer with no
  change to `TransferSession`/`MersalNode`.
- `FileSink.commit` keeps returning a `String`, which may now be a `content://` URI on Android.
  `FileRef.path` / `ReceivedItem.File.path` keep that string; `PlatformActions.revealFile` handles it.
- UI: new "Received files / الملفات المستلمة" section in `SettingsScreen`, placed after "Who can send":
  a card with a folder icon, `displayName`, and buttons Change / Reset to default. `SaveFolder` reaches
  the UI the same way `PlatformActions` does (passed into `App`), with a no-op for previews/tests.
- Strings (en + ar): section title, change, reset to default, "Downloads" default label, and an error
  line if the picker fails.

### Android

- Location store: `FileTextStore(File(filesDir, "save_location"))` holding the tree URI or empty for default.
- Default sink `MediaStoreDownloadsSink`: `openTemp` inserts a pending row
  (`IS_PENDING=1`, temporary display name) under `Download/Mersal` and streams into it; `commit`
  picks a free final name (query existing `DISPLAY_NAME`s in that relative path, same
  "name (n).ext" rule via `FileNames.unique`), updates `DISPLAY_NAME` and clears `IS_PENDING`;
  `discard` deletes the row. Returns the item URI string.
- Custom sink `SafTreeSink(treeUri)`: temp document `.mersal-<uuid>.part` created in the tree,
  renamed on commit to a free name (check existence via the tree's children; if the provider still
  alters the name, accept and return its URI), deleted on discard. Returns the document URI string.
- `fileSink()` checks the persisted permission (`contentResolver.persistedUriPermissions`) and that
  the tree is still a writable directory; otherwise clears the store and uses the default.
- Picker: `MainActivity` registers `ActivityResultContracts.OpenDocumentTree`; on a result it calls
  `takePersistableUriPermission(read|write)`, releases the previous tree's permission, saves.
- `revealFile`: `content://` → `ACTION_VIEW` with that URI directly; a plain path (files received
  before this change) → today's `FileProvider` route.
- `displayName`: default "Download/Mersal"; custom from `DocumentFile.fromTreeUri(...).name`.

### iOS

- Location store: `UserDefaults` key `mersal.saveLocation` with the bookmark data (base64), absent = default.
- `fileSink()` resolves the bookmark; if stale, refreshes it; if it fails, falls back to default and
  clears it. The app calls `startAccessingSecurityScopedResource` once when the folder is resolved
  and keeps access for the rest of the run (see Decisions). A picked folder may be in iCloud Drive
  (where Downloads lives by default) or a third-party provider (Dropbox, Google Drive...): **these
  must work** (user's decision). So a custom folder uses a new coordinated sink: temp file written in
  the app's own temp dir, then on commit an `NSFileCoordinator` write-coordinated copy/move into the
  folder under a free name (same "name (n).ext" rule; existence checked inside the coordinated
  block), temp removed. The default (app Documents) keeps the existing `IosDirectoryFileSink`.
- Picker: `UIDocumentPickerViewController(forOpeningContentTypes: [UTTypeFolder])`, presented from
  the root view controller.
- `displayName`: default "On My iPhone › Mersal" (localized); custom: the folder's last path component.

### Desktop

- Location store: `~/.mersal/save_location` holding an absolute path, empty = default.
- Picker: AWT `FileDialog` with `apple.awt.fileDialogForDirectories` on macOS, `JFileChooser`
  (`DIRECTORIES_ONLY`) elsewhere.
- `fileSink()` uses the stored folder if it exists or can be created and is writable, else default.
- `displayName`: the path with the home directory shown as `~`.

### Decisions after review (builder's calls, marked as such)

- **iOS access to old folders (my call):** security-scoped access is never stopped while the app
  runs: every folder resolved during the run stays accessible, so files received into a folder the
  user later changed away from keep "Show in Files" / "Save to Photos" until the app quits. Threads
  live only in memory, so nothing beyond the run needs it.
- **Folder breaking mid-transfer (my call):** the check happens once per receive session in
  `fileSink()`. If the folder breaks during a session, that item fails through the existing
  `NodeError.SaveReceivedFailed` path (the user sees the error); the next transfer falls back to the
  default. No retrying wrapper sink.
- **Telling the user about a fallback (my call):** yes. When `fileSink()` drops a chosen folder it
  reports it, and the app shows a one-line notice ("The chosen folder is no longer available; files
  are saved to <default> instead.") through the view model's existing info/error channel. New en/ar
  string.

## Testing

- Common: `SaveFolderState` logic and fallback-to-default rule tested with a fake store.
- JVM: desktop `SaveFolder` (store, fallback when folder vanished, reset) with temp dirs; existing
  `DirectoryFileSink` tests unchanged.
- Android: the MediaStore/SAF sinks need a device; verify by hand on a device/emulator (receive a
  file, see it in Files › Downloads › Mersal, change folder, receive again, revoke/delete folder and
  receive again, reinstall and confirm files remain).
- iOS: simulator build plus a manual check of picker → receive → Show in Files.
- All existing builds/tests from the project's usual checklist must still pass.

## Left to the builder

- Exact composable layout of the new section within the current style.
- Whether the Android SAF temp file is a sibling document or written via a cache file then copied,
  if a provider turns out not to support rename.
