# Launcher icons, November 2026

One set for the apps in the family (Files, Gallery, Weather, Music, and Video since 2026-11-30), drawn to sit with the phone's own
icons: a white circle with one bold, saturated glyph (gradient from the top left), a faint tinted
shadow 1.6 units below, glyphs at 107 % of the first draft. Iwan approved this set on 2026-11-30
("little bit more pop", then "Yes, roll out").

- `icons.py` is the source. It draws each glyph once and writes the preview SVGs and the three
  Android drawables per app: `python3 icons.py <out-dir> android`.
- `<app>/ic_launcher_foreground.xml`, `ic_launcher_background.xml` (plain white) and
  `ic_launcher_monochrome.xml` (themed icons) go into each app's `app/src/main/res/drawable/`.
- `closeup.png` shows the first draft; `<app>/preview.svg` and `monochrome-preview.svg` show the
  final ones. Checked on an Android 15 emulator's app drawer next to Google's icons.

Colours: Files amber #FFA90A → #E86A00 with a #FFD62E → #FF9F00 front; Gallery #FF7A2E → #F5226E;
Weather sun #FFD91A → #FF8500 (the family's 12-lobe cookie) and cloud #6EC6FF → #1663EE;
Music #8B3DFF → #FF2E86;
Video a teal film frame #19D3C5 → #0A8F6A with white sprocket holes and a play triangle
(Iwan's pick over a play disc and a clapperboard; a bare triangle read as the Play Store icon). `family.png` shows all five.
