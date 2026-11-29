# How features are built here

Rules every feature follows. Read this before writing code.

## Layout of the code

- `core/model`: `Loc` (`LocalLoc`, `NetLoc`) and `FileEntry`, `FileKind`. Locations travel through
  routes as JSON strings (`Loc.encode()`, `decodeLoc()`, `encodeLocs()`, `decodeLocs()`).
- `core/data`: `FileSource` (one per storage backend), `Sources.of(loc)`, `LocalFileSource`,
  `RandomReader`, `SettingsStore` / `AppSettings`.
- `core/ui`: `FilesTheme`, `LocalKindColors`, `RoundIconButton`, `BackButton`, `CloseButton`,
  `PillButton`, `ChoicePill`, `Segmented`, `FloatingPill`, `ToolbarAction`, `ScreenTitle`,
  `SectionCap`, `SectionTitle`, `Group`/`ListRow`/`SwitchRow`, `NoteCard`, `RoundCheck`,
  `BottomScrim`, `ThinBar`, `EmptyState`, `FileIcon`, `MainNavBar`, formatting in `Format.kt`.
- `nav`: `Routes.kt`, `AppNavHost.kt`, `Opener` (tap a file, share, open with another app, Edit in
  Gallery, to the vault).
- `feature/<name>`: everything else. Each feature owns its package and its `*Module.init()`.

Add to `core` only when two features need the same thing, keep it additive, and say so in the
report. Do not edit another feature's package.

## UI rules

- Every button is a full pill or a circle, 44 dp minimum (56 dp for big bottom actions).
- A pill that groups tabs or buttons is centred on the screen. Round buttons beside it hang on the
  edges: a full-width `Box` with `Alignment.Center` for the pill and `CenterStart`/`CenterEnd` for
  the buttons, never a `Row` with spacing.
- Colours only from `MaterialTheme.colorScheme` (and `LocalKindColors`), always as container + its
  own "on" colour. Must look right in dark and light and with any wallpaper colour.
- Edge to edge: pad for system bars (`statusBarsPadding()`, `navigationBarsPadding()`), floating
  bars sit over a `BottomScrim`, lists get bottom padding so the last row clears the bar.
- Screens follow `docs/design/<Screen>.dc.html`: titles, wording, grouping, order.
- Copy in British English, sentence case, no exclamation marks, no emoji. Errors say what happened
  and what to do.
- Accessibility: `contentDescription` on icon-only buttons, roles on toggles, readable contrast.

## Code rules

- Kotlin, Compose, coroutines. Disk and network work on `Dispatchers.IO`, never the main thread.
- State in a `ViewModel` (or a small state holder) per screen; survive rotation.
- Libraries are already in `gradle/libs.versions.toml` and `app/build.gradle.kts`. If one is truly
  missing, add it and say why in the report.
- Unit tests for logic (`app/src/test/...`): parsers, crypto, rules, sorting, formats.

## Building

- Foreground only, never in a background shell, never piped (the Gradle daemon keeps a pipe open
  and the command never returns):
  `./gradlew :app:testDebugUnitTest :app:assembleDebug --console=plain > build.log 2>&1`, then read
  `build.log`.
- Batch: write the tests and the code, then build once; fix, build again. Not a build per change.
- `./gradlew --stop` when you finish.
