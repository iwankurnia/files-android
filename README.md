# Files

A personal file manager for Android, in the same family as Gallery and Weather 2: Material 3 Expressive, system colours, dark and light.

- **Find:** Home with recent files and categories, Browse with list/grid and sorting, Search with filters and search inside files.
- **Act on files:** select, copy, move (with name-clash handling), details with SHA-256, Android's own Trash.
- **Vault:** encrypted on the phone, shared with Gallery (Files owns it; Gallery is a client).
- **Clean up:** plain rules, nothing guessed: duplicates by bytes, large files, old downloads, used APKs, old screenshots, empty folders.
- **Open anything:** zip, 7z, rar, tar archives; PDF, text, audio, photo, video and APK viewers.
- **Beyond the phone:** your own SMB, SFTP and WebDAV shares, and Send to PC over HTTPS on the same Wi-Fi. No cloud, no accounts.

Design canvas: https://claude.ai/artifact/2JwkgtfanoibeDfX4PuA81

## Build

- Local APK: `tools/build-apk.sh` (bumps the build number, tests, builds, copies to `dist/`).
- Release: write `docs/release-notes/next.md`, then `tools/release.sh`; GitHub Actions builds and publishes.
- Tests: GitHub runs the unit tests on every push (`.github/workflows/test.yml`).
- Windows: run the scripts from Git Bash, or from PowerShell with
  `& "$env:ProgramFiles\Git\bin\bash.exe" tools/build-apk.sh`. They find Android Studio's JDK
  and the SDK on their own. The local test step is skipped on Windows: the tests assume Android's
  `/` paths, so GitHub runs them instead. Local APKs install over the phone's copy only when this
  laptop has the Mac's `~/.android/debug.keystore`.
