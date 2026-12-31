# Notices and licensing

## Voimathor

Voimathor's own code is free software under the GNU General Public License, version 2. The full text is in
[LICENSE](LICENSE). Earlier versions up to 1.5.2 stay under the GNU General Public License, version 3.

The bottom panel uses code from Better Dual Screen Assistant with [stormpanda](https://github.com/stormpanda)'s permission.
It is shared here under the GPL with stormpanda's permission too, so please keep the credit when you reuse it.

## Third-party material

| What | Source | License | Used for | Location |
|---|---|---|---|---|
| Nunito, JetBrains Mono and Fredoka fonts | [Nori-Oppi/brand](https://github.com/Nori-Oppi/brand) | SIL Open Font License 1.1 | The app's text; Nunito and Fredoka (cut to Latin characters at normal width) are also bottom-panel fonts | `app/src/main/res/font/`; licenses in `third_party/fonts/` |
| Atkinson Hyperlegible Next font, cut to Latin characters | [googlefonts/atkinson-hyperlegible-next](https://github.com/googlefonts/atkinson-hyperlegible-next) | SIL Open Font License 1.1 | A bottom-panel font | `app/src/main/res/font/atkinson_hyperlegible.ttf`; license in `third_party/fonts/OFL-AtkinsonHyperlegibleNext.txt` |
| Pixelify Sans font, changed: the figures 0-9 and the Russian capital К were taken out of its character table | [eifetx/Pixelify-Sans](https://github.com/eifetx/Pixelify-Sans) | SIL Open Font License 1.1 | A bottom-panel font | `app/src/main/res/font/pixelify_sans.ttf`; license in `third_party/fonts/OFL-PixelifySans.txt` |
| AYN Thor panel icons | The Thor's stock Dual Screen Assistant | Property of AYN; not covered by the GPL | The bottom-screen panel's icons that match the system's own, so the panel looks native | `app/src/main/res/drawable/panel_ic_*` |
| Setup preview cover: "Do It" by underscores | underscores | Used with permission; not covered by the GPL | The album cover on the sample track the media island shows in setup | `app/src/main/res/drawable-nodpi/setup_preview_cover.png` |
| Song under Better speakers: 27 seconds of "Do It" by underscores | underscores | Used with permission; not covered by the GPL | The small player under the Better speakers switch | `app/src/main/res/raw/speaker_song.ogg` |
| The music and sounds in setup and the app, Voima's voice included | Generated for Voimathor | No third-party recordings are included | Setup, and the buttons and switches in the app | `app/src/main/res/raw/setup_*` |
| Sound of a saved screenshot | Generated for Voimathor | No third-party recordings are included | A saved screenshot | `app/src/main/res/raw/screenshot.wav` |
| English word list, almost 20,000 words | [English Speller Database](https://wordlist.aspell.net), ordered by how many English sentences of [Tatoeba](https://tatoeba.org) have the word | The database's own license, which has to go along; Tatoeba is CC BY 2.0 | Swipe typing | `app/src/main/assets/words/en.txt`; license in `app/src/main/assets/words/en-LICENCE.txt` |
| AndroidX, Jetpack Compose and Kotlin libraries | Google, JetBrains | Apache License 2.0 | Build dependencies | Gradle |

The AYN Thor icons are AYN's work and are credited to them. They are kept so the panel looks like the rest of the
Thor's system.

The setup preview cover and the song under Better speakers are from "Do It" by underscores, used with permission. They are not covered by the GPL.

## Website

The interactive Thor, its still image and the site’s sharing artwork use NZVengeance’s
[open AYN Thor](https://www.printables.com/model/1964696-ayn-thor-open-cad-model-and-stl-at-120deg-150deg-a).
We combined the Fusion model’s base and controls with the lid from the 120° print file, packed the mesh for
the browser and added materials and screen artwork. The
[closed Thor](https://www.printables.com/model/1964693-ayn-thor-closed-cad-model-stl-and-3d-scan) provided
a reference. Both models are available under [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/).

The gameplay clips are captures of Hollow Knight: Silksong, Skate 3, The Legend of Zelda: Breath of the Wild
and The Witcher 3: Wild Hunt.
The games and their artwork belong to their respective owners and are outside the app’s license.

## Where Voimathor comes from

Voimathor started as a personal app that combined the code of
[Better Dual Screen Assistant](https://github.com/stormpanda/better-dual-screen-assistant) by [stormpanda](https://github.com/stormpanda),
[PULSE](https://github.com/keiretrogaming/pulse) by [keiretrogaming](https://github.com/keiretrogaming) and
[SleepManager](https://github.com/Baggio94/SleepManager) by [Baggio94](https://github.com/Baggio94).
PULSE is a fork of [ClusterTune](https://github.com/AurelioB/ClusterTune) by [AurelioB](https://github.com/AurelioB),
whose `PServer` root-command approach comes from [O2P Tweaks](https://github.com/FeralAI/o2ptweaks.app) by
[FeralAI](https://github.com/FeralAI) (originally from [jdsp4rp5](https://github.com/kokoko3k/jdsp4rp5.app) by
[kokoko3k](https://github.com/kokoko3k)), so Voimathor builds on their work too.

Voimathor still uses code from Better Dual Screen Assistant and PULSE. Much of it has been rewritten since, but the
rewrite was based on their code. stormpanda has given permission to use the code from Better Dual Screen Assistant.
Sleep was rewritten without SleepManager's code; SleepManager by Baggio94 was the origin of sleep in earlier versions
up to 1.5.2, which stay under GPL 3.0. An earlier version of this file said Voimathor contained none of their code.
That was wrong.
