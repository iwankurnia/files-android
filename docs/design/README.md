# Design reference

These `.dc.html` files are the screens from the Files design canvas
(https://claude.ai/artifact/2JwkgtfanoibeDfX4PuA81), one per screen, dark versions. Each light
twin is the same file with `theme="Light"`, so the app gets light mode from the system scheme, not
from separate designs. Read the markup for layout, copy (wording) and behaviour; read the
`<script>` block for the sample data and the interactions (sorting, filters, toggles).

The CSS variables map to Material 3 roles:

| Canvas | Compose |
|---|---|
| `--bg` | `colorScheme.surface` |
| `--card` | `surfaceContainer` |
| `--chip` | `surfaceContainerHigh` |
| `--tx` / `--mu` | `onSurface` / `onSurfaceVariant` |
| `--ol` | `outline` |
| `--ac` / `--on` | `primary` / `onPrimary` |
| `--co` / `--onco` | `primaryContainer` / `onPrimaryContainer` |
| `--k-*` | `LocalKindColors.current.of(kind, colorScheme)` |
| `--warnbg` / `--onwarn` | `errorContainer` / `onErrorContainer` |

The sample data (file names, sizes, "Home NAS") is only illustration: the app shows real files.

## Decisions (Iwan, 2026-11-30)

- Same family as Gallery and Weather 2: system dynamic colour, dark and light, every button a pill
  or a circle, cookie shapes, Expressive headlines.
- A pill that groups tabs or buttons sits in the true centre of the screen; a lone round button
  that goes with it hangs on the edge and never pushes the pill sideways.
- Sources: phone, SD card, USB; his own SMB, SFTP and WebDAV shares; Send to PC. No cloud drives, no
  accounts, no AI.
- Clean up uses plain rules only (duplicates are byte-identical files).
- Vault: one vault shared with Gallery. **Files owns it** (key, files, index); Gallery is a client
  through a signature-protected provider. Format follows Gallery's existing vault so items can move
  across.
- Send to PC: HTTPS with a certificate the phone makes itself, the fingerprint shown on screen to
  compare with the browser's one-time warning, plus a 4-digit pairing code.
- Not in 1.0: two panes, tabs, cloud drives.
