# Notices and licensing

## Voimathor

Voimathor's own code is free software under the GNU General Public License, version 3. The full text is in
[LICENSE](LICENSE).

## Third-party material

| What | Source | License | Used for | Location |
|---|---|---|---|---|
| Nunito, JetBrains Mono and Fredoka fonts | [Nori-Oppi/brand](https://github.com/Nori-Oppi/brand) | SIL Open Font License 1.1 | The app's text; Nunito and Fredoka (cut to Latin characters at normal width) are also bottom-panel fonts | `app/src/main/res/font/`; licenses in `third_party/fonts/` |
| Atkinson Hyperlegible Next font, cut to Latin characters | [googlefonts/atkinson-hyperlegible-next](https://github.com/googlefonts/atkinson-hyperlegible-next) | SIL Open Font License 1.1 | A bottom-panel font | `app/src/main/res/font/atkinson_hyperlegible.ttf`; license in `third_party/fonts/OFL-AtkinsonHyperlegibleNext.txt` |
| AYN Thor panel icons | The Thor's stock Dual Screen Assistant | Property of AYN; not covered by the GPL | The bottom-screen panel's icons that match the system's own, so the panel looks native | `app/src/main/res/drawable/panel_ic_*` |
| Setup preview cover: "Do It" by underscores | underscores | Used with permission; not covered by the GPL | The album cover on the sample track the media island shows in setup (no audio is included) | `app/src/main/res/drawable-nodpi/setup_preview_cover.png` |
| AndroidX, Jetpack Compose and Kotlin libraries | Google, JetBrains | Apache License 2.0 | Build dependencies | Gradle |

The AYN Thor icons are AYN's work and are credited to them. They are kept so the panel looks like the rest of the
Thor's system.

Setup preview cover: "Do It" by underscores, used with permission. It is not covered by the GPL.

## Inspiration

Better Dual Screen Assistant, PULSE and SleepManager inspired Voimathor. It contains none of their code.
