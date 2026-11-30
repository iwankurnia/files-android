# The shared vault: Files' provider for Gallery

There is one vault on the phone, shared by Files and Gallery (where it is called Hidden). **Files
owns it**: the Keystore key, the encrypted files, the index and the PIN. Gallery is a client
through the content provider described here. Code: `feature/vault/VaultProvider.kt`
(`VaultContract` holds every name below).

## Access

| | |
|---|---|
| Authority | `com.iwankurnia.files.vault` |
| Permission | `com.iwankurnia.files.permission.VAULT`, `protectionLevel="signature"` (declared by Files) |
| Allowed callers | Files itself, and `com.iwankurnia.gallery` signed with the same key |

Gallery's manifest needs:

```xml
<uses-permission android:name="com.iwankurnia.files.permission.VAULT" />
<queries>
    <package android:name="com.iwankurnia.files" />
</queries>
```

Defence in depth: every entry point (including `call()` and `getType()`, which the manifest
permission does not cover) checks that the caller holds the permission, that its uid belongs to
`com.iwankurnia.gallery`, and that `PackageManager.checkSignatures` matches Files. Anything else
gets a `SecurityException`.

## Locked means locked

Everything except `unlock_state`, `has_pin`, `adopt_pin` and `lock` is refused while the vault
is locked:

- `query` throws `IllegalStateException("Unlock the vault in Files first.")`;
- `openFile` throws `FileNotFoundException("Unlock the vault in Files first.")`;
- `call` returns `{ok: false, error: "locked", message: "Unlock the vault in Files first."}`;
- reads on an already open descriptor fail with `EACCES` once the vault locks.

The PIN and the fingerprint are only ever entered in Files' own UI. Nothing about an unlock is
passed over IPC; Gallery only learns "open" or "locked".

### Opening the unlock screen

```kotlin
val unlock = Intent("com.iwankurnia.files.action.UNLOCK_VAULT").setPackage("com.iwankurnia.files")
launcher.launch(unlock) // ActivityResultContracts.StartActivityForResult()
```

Files shows its vault lock screen (PIN, fingerprint; first use sets the PIN) and finishes with
`RESULT_OK` once unlocked, or `RESULT_CANCELED` if the user backs out. It must be started for a
result (so Files can see the caller is Gallery); a plain `startActivity` still unlocks but does
not give Gallery the lease below.

### How long it stays open for Gallery

Files locks again per its Settings → Vault → "Lock again" (on leaving Files, 1 min, 5 min in the
background). While Files is in the background, each provider call from Gallery renews a lease of
1 minute (5 minutes when the setting is "5 min"), so the vault stays open while Gallery is using
it and locks shortly after Gallery stops. **Gallery should call `lock` when its Hidden screen
goes to the background** so the vault never stays open longer than needed.

## Items

`content://com.iwankurnia.files.vault/items` (all, newest first) and
`content://com.iwankurnia.files.vault/items/<id>` (one).

| Column | Type | Meaning |
|---|---|---|
| `id` | String | Stable id of the item |
| `name` | String | Original file name |
| `mime` | String | MIME type |
| `size` | Long | Plaintext size in bytes |
| `modified` | Long | Last modified of the original, epoch ms (0 if unknown) |
| `date_taken` | Long | When a photo or video was taken, epoch ms (0 if unknown) |
| `width`, `height` | Int | Pixels for photos and videos (0 if unknown) |
| `is_video` | Int | 1 for videos |
| `original_path` | String | Absolute path before it went in ("" if Gallery added it without one) |
| `relative_path` | String | Folder relative to its volume, e.g. `DCIM/Camera/` |
| `duration_ms` | Long | Video length |
| `orientation` | Int | Photo rotation in degrees |
| `kind` | String | Files' kind: IMAGE, VIDEO, AUDIO, PDF, DOC, … |
| `added_at` | Long | When it went into the vault, epoch ms |
| `added_by` | String | `files` or `gallery` |

A projection may name any subset; unknown names are ignored. The cursor's notification uri is
`items`; Files calls `notifyChange(items)` whenever the list or the lock state changes, so
`registerContentObserver(items, true, …)` keeps Gallery's grid current.

`getType(items/<id>)` returns the item's MIME type (only for allowed callers, only while open).

## Content

`openFile(items/<id>, "r")` returns a read-only, **seekable** `ParcelFileDescriptor` of the
plaintext (a `StorageManager.openProxyFileDescriptor` over the encrypted file: segments are
decrypted on demand, nothing decrypted touches the disk). Use it for ImageDecoder, ExoPlayer
(`ContentDataSource`), MediaMetadataRetriever. Only mode `"r"` is accepted.

## Thumbnails

`openFile(items/<id>/thumb, "r")` returns the item's thumbnail: a JPEG (quality 85), longest side
512 px (never upscaled), EXIF orientation already applied, aspect kept (each app crops for its
grid). It arrives through a pipe, so read it to the end; it is not seekable.
`getType(items/<id>/thumb)` is `image/jpeg` while the vault is open.

- **Stored encrypted in the vault**, next to the item (`files/vault/<id>.thumb`, the same `GVLT`
  format as items, with its own wrapped data key), so nothing plaintext ever reaches the disk and
  Files and Gallery read the same one. Decrypted in memory for each request.
- **Made once**: in the background straight after every `add` (Files' own and Gallery's), or on
  the first request for an item that has none yet (older items, restored backups). A request that
  has to make it waits for the decode (a few hundred ms for a large photo).
- **Locked means locked**, as for `items/<id>`: `FileNotFoundException("Unlock the vault in Files first.")`.
- **None**: `FileNotFoundException("No thumbnail for that file.")` for items that are not photos or
  videos, photos over 40 MB, or files that can't be decoded. Fall back to your own icon.
- Deleted with the item (`remove`, `take_out`); left out of the locked `.vault` backup (made again
  after a restore); a damaged one is deleted and made again.
- Older Files versions answer `items/<id>/thumb` with an "Unknown uri" error: treat any failure
  as "no thumbnail" and decode `items/<id>` yourself.

## Calls

`contentResolver.call(Uri.parse("content://com.iwankurnia.files.vault"), method, arg, extras)`.
Every result has `ok` (Boolean); failures add `error` (code) and `message` (a sentence to show).

| Error code | Meaning |
|---|---|
| `locked` | The vault is locked: open Files' unlock screen (above) |
| `not_found` | No item with that id |
| `bad_request` | Missing or invalid arguments (also a PIN record that fails the checks) |
| `not_allowed` | The caller may not do this (`adopt_pin` from anyone but Gallery) |
| `has_pin` | `adopt_pin`: Files already has a PIN, which stays |
| `no_space` | Not enough space on the phone; nothing was written, nothing lost |
| `mismatch` | `add`: what arrived differs from the `size`/`sha256` sent; nothing was kept |
| `key_conflict` | `add`: the `client_key` is already used by an item with other content; `id` names it |
| `failed` | Anything else; `message` says what happened |

| Method | arg | extras | Result |
|---|---|---|---|
| `unlock_state` | – | – | `unlocked` (Boolean), `has_pin` (Boolean). Allowed while locked. |
| `has_pin` | – | – | `has_pin` (Boolean). Allowed while locked. |
| `adopt_pin` | – | `salt` (byte[]), `hash` (byte[]), `iterations` (int), `fingerprint` (boolean, optional), `pin_length` (int 4–8, optional) | `has_pin` = true. Allowed while locked; see "Handing over the PIN". |
| `lock` | – | – | Locks the vault now. Allowed while locked. |
| `add` | – | see "Adding items" | `id`, `size` (long), `sha256` (hex), `existing` (boolean) |
| `take_out` | id | – | `path`: where the file now is (its original folder, or Download if that is gone; a clash becomes "name (1).ext"); MediaStore has been told |
| `remove` | id | – | Deletes the item for good |

### Handing over the PIN (`has_pin`, `adopt_pin`)

PIN length: Gallery allows 4–8 digits, Files sets 6. Send `pin_length` so Files' keypad submits by itself at that length. Without it, Files' keypad accepts any 4–8 digit PIN through an "Unlock" button, so the user's PIN always works.

For Gallery's first move into the Files vault, so the user never sees the PIN change:

- **Files has no PIN yet** (`has_pin` is false): Gallery calls `adopt_pin` with its PIN record
  (the parts of its `pbkdf2-sha256$<iterations>$<salt>$<hash>` string, decoded: `salt` 16 to 64
  bytes, `hash` 32 bytes, `iterations` 100 000 to 10 000 000). Files stores it as its own PIN record
  unchanged (same format, no re-hash) with fresh back-off counters. If Gallery passes
  `fingerprint` and Files' "Unlock with fingerprint" has never been set, Gallery's choice is
  adopted too. **The vault stays locked**: the user unlocks in Files as usual.
- **Files already has a PIN**: `adopt_pin` returns `has_pin`; Files' PIN wins. The move then
  needs both PINs once (Gallery's to open its own items, Files' to unlock for `add`); that is
  Gallery's UI.
- Only Gallery may call it (uid → `com.iwankurnia.gallery`, permission and signature checked),
  never another app and not Files' own process (`not_allowed`).

### Adding items (`add`), safe for a bulk move

From Gallery 1.1, Files is the only home for hidden items: Gallery moves everything across once
and wipes its own copies afterwards. `add` is built for that:

| Extra | Type | |
|---|---|---|
| `fd` | ParcelFileDescriptor | Required. The plaintext, read to the end; Files closes it. A real file's descriptor, or a pipe from `ParcelFileDescriptor.createReliablePipe()` (so a writer that fails can `closeWithError` and Files sees it) |
| `name` | String | Required. File name |
| `client_key` | String | Optional, recommended: Gallery's own key for the item, e.g. `gallery:<uuid>` |
| `size` | long | Optional, recommended: plaintext size Gallery expects (taken from the descriptor if it is a real file) |
| `sha256` | String | Optional, recommended: plaintext SHA-256 Gallery expects (lowercase hex) |
| `mime`, `modified`, `date_taken`, `width`, `height`, `is_video`, `duration_ms`, `orientation`, `original_path`, `relative_path` | | Optional metadata, kept in the index |

- **Synchronous and streaming.** The call returns when the item is encrypted, read back and
  recorded. Memory use is one 64 KiB segment whatever the size (multi-GB videos are fine); the
  binder thread is busy only for the copy itself. Call it from a background thread, one item at
  a time.
- **Proof before deleting.** `size` and `sha256` in the result are of the plaintext **as read back
  by decrypting what was written** (every segment authenticated), after the file was synced to
  disk. Gallery compares them with its own values before it deletes its copy.
- **Expected values.** If Gallery sends `size` and/or `sha256` and what arrived differs (a writer
  that stopped early looks like a short file over a plain pipe), the add fails with `mismatch`
  and nothing is kept.
- **Idempotent retries.** With a `client_key` that is already in the vault with the same size and
  SHA-256, the earlier item comes back (`existing` = true) instead of a second copy. When the
  retry also sends `size` and `sha256`, Files answers from its index without reading `fd` (it is
  closed unread). The same key with different content is `key_conflict` (the result's `id` names
  the item that has it). The key is stored in the index.
- **Space.** Free space is checked before anything is written (needs `size`, or the descriptor's
  size, plus a 32 MB margin); running out while writing is caught too. Both answer `no_space`
  with "Not enough space on the phone." and leave nothing behind, so the move can stop safely.
- **Atomic.** An item exists only once it is in the index. Content goes to `<id>.bin.tmp`, is
  synced, read back, renamed to `<id>.bin`, then recorded; a failure removes what was written.
  If Files is killed half-way, the leftover `.tmp` or unlisted `.bin` is removed when Files
  next starts (VaultModule.init).

`add` only stores the content: Gallery deletes its own original (or its old Hidden copy)
afterwards, and only after `ok` is true and `size`/`sha256` match.

## On disk (Files' private storage)

- `files/vault/<id>.bin`: one file each. Same format as Gallery's Hidden vault:
  `"GVLT" | version 1 | segmentSize(4) | wrappedKeyLength(2) | wrappedKey | noncePrefix(7) | segments`,
  a random AES-256 data key per file wrapped with the Keystore master key (StrongBox first, TEE
  fallback), content in 64 KiB AES-256-GCM segments (STREAM construction: nonce = prefix |
  index | last flag, aad = header).
- `files/vault/<id>.thumb`: the item's 512 px JPEG thumbnail, encrypted the same way (see
  Thumbnails); optional, made again whenever it is missing.
- `files/vault/index.bin`: the index JSON, encrypted the same way. Version 2 = Gallery's entry
  fields unchanged plus `originalPath`, `modified`, `kind`, `addedBy`, `sha256`, `clientKey`; a
  Gallery version 1 index reads as is.
- PIN: `shared_prefs/vault_pin.xml` holds only `pbkdf2-sha256$120000$salt$hash`, the back-off
  counters (five free tries, then 30 s doubling to 16 min, on the elapsed clock) and the
  "Unlock with fingerprint" choice (absent = never set). Settings reads and writes that choice
  through `VaultSession.fingerprintEnabled` / `setFingerprintEnabled` (mirrored into
  `AppSettings.vaultFingerprint`).

The Keystore key cannot leave the phone, so Gallery's existing Hidden items move across as
plaintext through `add` (Gallery decrypts, Files encrypts again with its own key) and the old
copies are then deleted by Gallery.

## Locked backup (".vault")

Settings-free export from the vault screen; the format, for anyone writing a reader:

```
header  := "FVBK" | version(1)=1 | kdf(1)=1 (PBKDF2-HMAC-SHA256) | iterations(4) (600 000)
           | saltLength(1)=16 | salt(16) | segmentSize(4) | noncePrefix(7)
body    := payload sealed with the same segmented AES-256-GCM,
           key = PBKDF2(password, salt, iterations, 256 bits), aad = header
payload := "FVBP" | manifestLength(4) | manifest JSON | each entry's content, in manifest order
manifest = {"version":1,"createdAt":<ms>,"entries":[<index entries>]}
```

A wrong password fails on the first segment; a damaged, cut or extended file fails where it
differs. Restoring skips items already in the vault and keeps nothing from a backup that turns
out damaged half-way.
