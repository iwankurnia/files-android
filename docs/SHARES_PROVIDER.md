# Network shares: Files' provider for Music and Video

Files keeps the list of network locations (SMB, SFTP, WebDAV on your own machines). Music and
Video read that list, sign-ins included, so a share is added only once, in Files. They stream with
their own clients (so seeking works); Files only hands over the connection details. Everything
below says "Music"; Video (`com.iwankurnia.video`, from Files 1.0.13) uses exactly the same
contract, behind its own switch. Code:
`feature/network/SharesProvider.kt` (`SharesContract` holds every name below).

This is separate from the vault: holding the shares permission gives no access to the vault, and
the other way round.

## Access

| | |
|---|---|
| Authority | `com.iwankurnia.files.shares` |
| Permission | `com.iwankurnia.files.permission.SHARES`, `protectionLevel="signature"` (declared by Files) |
| Allowed callers | Files itself, `com.iwankurnia.music` and `com.iwankurnia.video`, signed with the same key |

Music's (and Video's) manifest needs:

```xml
<uses-permission android:name="com.iwankurnia.files.permission.SHARES" />
<queries>
    <package android:name="com.iwankurnia.files" />
</queries>
```

Defence in depth: every entry point (including `call()` and `getType()`, which the manifest
permission does not cover) checks that the caller holds the permission, that its uid belongs to an
allowed package, and that `PackageManager.checkSignatures` matches Files. Anything else gets a
`SecurityException`. The provider is read-only: `insert`, `update` and `delete` throw.

## The switches

Each app has its own switch in Files' Settings → Network and PC, both on by default (Iwan's
choices, 2026-11-30): **Let Music use your network shares** and **Let Video use your network
shares**. Turning one off never affects the other app. When a caller's switch is off:

- `info` answers that caller `enabled = false` and `count = 0`;
- `query` throws `IllegalStateException` with "Music's access to your network shares is turned
  off in Files: Settings → Network and PC." (for Video: "Video's access …");
- a `notifyChange` on `locations` fires when either switch changes.

## Telling the cases apart: `info`

`contentResolver.call(Uri.parse("content://com.iwankurnia.files.shares"), "info", null, null)`

| Result | Type | |
|---|---|---|
| `ok` | Boolean | true |
| `version` | Int | Contract version, now 1. Raised only for changes a client must know about |
| `enabled` | Boolean | The switch above |
| `count` | Int | Saved locations (0 while the switch is off) |
| `files_version_code` | Int | Files' versionCode |

- **Files missing**: `PackageManager.getPackageInfo("com.iwankurnia.files", 0)` throws, or the
  `call` throws `IllegalArgumentException("Unknown authority …")`.
- **Files too old** (before the release with this provider): Files is installed but the authority
  is unknown, so the `call` throws. Ask the user to update Files.
- **Switched off**: `enabled` is false.
- **No shares yet**: `enabled` is true and `count` is 0. Offer "Add a share in Files" (below).

An unknown method answers `{ok: false, error: "bad_request", message}`.

## Locations

`content://com.iwankurnia.files.shares/locations` (all, in the order saved in Files) and
`content://com.iwankurnia.files.shares/locations/<id>` (one; an empty cursor when it is gone).

| Column | Type | Meaning |
|---|---|---|
| `id` | String | Stable id of the location (survives edits) |
| `name` | String | Name shown in Files, e.g. "Home NAS" |
| `protocol` | String | `SMB`, `SFTP` or `WEBDAV` |
| `host` | String | Host name or IP address (IPv6 without brackets) |
| `port` | Int | Port |
| `share` | String | SMB: the share name ("media"); blank otherwise |
| `path` | String | As typed in Files. SMB: folder inside the share ("/Music", blank = top of the share); SFTP: absolute folder on the server; WebDAV: the server's WebDAV path ("/remote.php/dav/files/iwan") |
| `root_path` | String | Where browsing starts in Files: SMB and SFTP the normalised `path` ("/" when blank); WebDAV always "/", relative to the WebDAV path |
| `user` | String | User name (blank = guest or anonymous) |
| `auth` | String | `none`, `password` or `key` |
| `password` | String | Password (`auth = password`; may be blank otherwise) |
| `private_key` | String | SFTP: the private key file's text (OpenSSH, PEM or PuTTY) when `auth = key` |
| `key_name` | String | SFTP: the key file's name, for display ("id_ed25519") |
| `passphrase` | String | SFTP: the key's passphrase, blank if none |
| `https` | Int | WebDAV: 1 for HTTPS, 0 for plain HTTP |
| `pinned_cert_sha256` | String | WebDAV: SHA-256 (lowercase hex) of a certificate the user trusted for this location only; blank = normal system trust |
| `host_key_fingerprint` | String | SFTP: `SHA256:…` of the server's host key, pinned in Files on first use; blank if never connected yet |

A projection may name any subset; unknown names are ignored. The cursor's notification uri is
`locations`; Files calls `notifyChange(locations)` when a location is added, edited or removed and
when the switch changes, so `registerContentObserver(locations, true, …)` keeps Music current.

**Trust:** Music should check the same pins Files does. WebDAV with a `pinned_cert_sha256` trusts
that certificate (and nothing else) for this location; SFTP with a `host_key_fingerprint` must
refuse a server whose key differs. When Music learns a host key that Files has not pinned yet, it
keeps its own pin; it cannot write Files' list.

**Secrets:** they arrive in plain text over Binder. Keep them in memory or in Music's own
Keystore-sealed storage, never in logs.

## Opening Files to add or edit a share

```kotlin
val add = Intent("com.iwankurnia.files.action.ADD_LOCATION").setPackage("com.iwankurnia.files")
startActivity(add)                                    // Add a location
startActivity(add.putExtra("location_id", id))        // Edit that location
```

Files opens its Add a location screen (or the edit screen for a saved `location_id`; an unknown id
opens Add). After saving, the user comes back with Back; Music sees the change through the
content observer.

## Versions

| Contract | Files | Change |
|---|---|---|
| 1 | 1.0.10 | First version |
| 1 | 1.0.13 | Video (`com.iwankurnia.video`) allowed, with its own switch; nothing changes for Music |
