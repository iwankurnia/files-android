# Release notes

Every release carries written notes, in the same style as KiteOS releases. They are not generated from commits.

## How a release gets its notes

1. Write `docs/release-notes/next.md`, then commit it on `main`.
2. Run `tools/release.sh`. It refuses to run without `next.md`, replaces `{{version}}` with the new version, and commits the file as `docs/release-notes/v<version>.md` together with the version bump.
3. The release workflow publishes that file as the GitHub release description.

## Style

- **First line:** `Files {{version}}: …`, one sentence saying what this release is about, for example "Files 1.1.4: zip passwords, and folders open faster."
- **Sections**, in this order. Leave out any that are empty.
  - `## New`
  - `## Changed`
  - `## Improved`
  - `## Fixed`
  - `## Updating`
- **Bullets:** each one starts with a **bold phrase** saying what changed, then a plain sentence or two on what you see and how to use it. Use sub-bullets for steps or details.
- **Write for the person holding the phone.** Name screens, buttons and settings as they appear in the app ("tap the list button", "Settings → System → Languages → Regional preferences"), not class names or commits.
- **Updating** always says how to install (the APK from the release, over the old one) and anything that happens once on first open.
- British English, no emoji.
