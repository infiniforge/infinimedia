# InfiniMedia
InfiniMedia is InfiniForge's independent audio/video player and media-presentation app. It owns
playback, playlists, and visual presentation while consuming shared decoding and resource APIs. See
the [application scope and implementation status](docs/APPLICATION.md).

Independent Android audio/video player, playlists, visualizations, casting and
Winamp skins. Application ID: `com.infinimedia`; Android 8.0 (API 26) or newer.
Audio/video UI lives in `modules/viewer-audio` and `modules/viewer-video`.
Reusable decoding, synthesis and timing belong to libinfinisound/libinfinivideo.

## Visualization pipeline

The audio visualizer is an ordered generator/filter graph. Its first preset and
fresh default, **Audio Line Art**, follows the screenshot's order:
`generator:parametric-curve → generator:oscilloscope →
generator:lightning-spectrum → distort:rotozoom → distort:kaleidoscope`.
Manual audio input gain starts at 1.0×, with an optional Auto gain checkbox.
The editor can save named presets, including stage parameters and gain settings,
to InfiniMedia's private app storage. The graph has no implicit album-art layer;
album art appears only when an explicit image generator is present.

Each image generator's Properties button exposes shared `widthScale`: `1.0`
makes the image as wide as the output, `0.5` makes it half as wide, and height
follows the image aspect ratio. The image is centered and drawn once; if the
result is taller than the output, the host center-crops the vertical overflow.
The player uses an opaque window. Fullscreen media uses a black backdrop and
the normal player uses the active app theme.

The preset picker lists Audio Line Art and Rainbow Lightning, followed by saved
presets and the current chain. Rainbow Lightning layers Fire, Beat lightning,
Kaleidoscope, and Hue shift cycling at 120°/s. A second Beat lightning
stage draws natural-colored bolts over the cycling background.
**Random preset every song** chooses from the built-in and saved presets when a
new audio track starts. Save current chain stores a named copy. Delete removes a
selected user preset. Every chain row has a dropdown, ⚙️ Properties, ⬆️, ⬇️, and 🗑️ controls.
The insert controls let you choose any available generator or filter and place it at
the start, between stages, or at the end; row dropdowns can replace any slot.
There is no legacy 12-stage app cap, and generators or filters can be repeated.
The chain list is capped at 64 items, and the host validates that its expanded
graph stays within libinfinifx's 64-node and 128-connection limits. Repeated image generators share
the source image's widthScale. Generator outputs are alpha-composited at their
position; filters consume the preceding chain output. A filter placed before the
first generator currently remains in the editor but is omitted from Media's
render graph. The host does not capture the wallpaper/current screen to supply
as an initial image. The player metadata label remains a separate UI element
above the graph.

The FX editor offers **Lightning spectrum**, **Beat lightning**, and **Lightning bolt**.
The spectrum maps 16 frequency bands to staggered bolt heights and takes its
colors from the artwork palette. Set `idleHeight` to zero to let silent bands
fade out completely. Beat lightning follows attacks detected in decoded PCM.
Each layer’s **Properties** includes sensitivity, cooldown, and strength
response. Stronger attacks can produce brighter and longer strikes.
The FX editor’s **Onset diagnostics overlay** shows flux, coverage, band
thresholds, and the accepted or rejected strikes.
Lightning bolt repeatedly strikes between two configurable points. Both
single-bolt generators offer RGB afterglow controls in Properties.
**Hue shift** recolors the preceding image or generated layers while preserving
transparency. In Properties, set **Degrees** for a fixed offset or enable **Auto
rotate** to cycle continuously from that offset. **Rotation speed** defaults to
60°/s, with negative values cycling in reverse.
The library also offers an audio oscilloscope from up to 128 signed waveform samples, an audio-reactive parametric curve, and a procedural plasma generator. Media forwards waveform samples from its existing PCM analysis snapshot; the FX library does no audio capture or analysis.
Rotozoom keeps its configured rotation speed steady; an estimated tempo phase
pulses its zoom smoothly. If tempo phase is unavailable, an attack/release-smoothed
bass envelope modulates zoom. Kaleidoscope rotates autonomously with its own
phase and optional tempo/audio modulation. Media derives the phase from the
existing BPM estimate and playback-position deltas; it follows tempo but does not
claim to identify the track's exact downbeat.
The MTV-style lower third places a square album-art thumbnail before the
five-row label. The thumbnail matches the rendered text block's height and
shares its fade. Its background is about 15% opaque black. On audio tracks
longer than 22 seconds it holds for 10 seconds, fades out over 1 second, then
fades back in over 1 second starting 11 seconds before the end. Short tracks keep it visible
throughout; tracks without a known duration fade it out after 10 seconds and
cannot schedule the end fade-in. Seeking uses playback position to restore the
matching opacity.

The FX editor lists the available effects and active chain. Each item has a
dropdown, ⚙️ Properties, move-up, move-down, and delete controls. Properties
shows that item's parameters; Insert lets you choose a position anywhere in
the chain, without the former 12-item cap; the chain still obeys the graph limits above. The image generator exposes the output-width
fraction described above. Fire and lightning are optional generators that can
be placed at any chain position.
The audio artwork pane has no always-visible album-art layer or separate spectrum
overlay; artwork appears only through an explicit image generator. The legacy
`VisualizerView` remains in the player console. If the configured graph fails
while lightning remains in the chain, the renderer can retry that generator alone.
Tap the visual pane to reveal the FX editor beside the full-screen button.

The picker also exposes the library text-scroller generator, but Media currently
does not supply its required `FxTextInput`; that item cannot render until the
host adapter provides text data. Static images, animated images, video, ANSI,
and ANSI Music continue on their existing presentation paths. The GLES 3 backend
accepts 2D textures; video currently uses an external OES texture and has not
been adapted. GPU appearance,
orientation, timing and performance still need device verification in this
checkout. See [visualization integration status](docs/visualization-prototypes.md)
and [architecture](docs/architecture.md).

## Cast to a screen

Choose **Cast** in the player or standalone video viewer. Android opens its
output switcher when available, with the Cast SDK's route chooser and controller
as the fallback. Use the Android volume buttons or the route controller for
receiver volume. Disconnect stops the receiver and leaves the handset paused
at the last reported position.

Screen receivers play compatible MP4 and WebM video with its original audio, or
the player's FX visualization as a 384×216 HLS stream at 10 fps, dropping to 5 fps under load. The handset shows
a TV indicator during remote video. InfiniMedia prepares upcoming receiver queue
items and keeps up to four upcoming visualization segments ready per stream.
Audio-only receivers can play compatible adjacent songs in one continuous PCM
stream. Other audio and video use the receiver queue with preloading. Joins
between separate queue items depend on the receiver and codec.

If a visualization fails, InfiniMedia tries the audio stream. The phone must
remain reachable over the local network. See the
[Cast playback architecture and receiver checks](docs/architecture.md#cast-playback).

## Storage identities and playlists

Use **Clear** above the docked playlist, **Player → Clear playlist…**, or
**Playlist → Remove… → Clear playlist…** to stop playback and empty the
working queue.

InfiniMedia keeps each resource's authoritative URI separate from its current
Android content URI. The authoritative URI is used in queue snapshots and saved
playlists; the content URI is resolved lazily through libinfiniselect when the
player needs bytes. Relative playlist entries resolve against the playlist's
authoritative location. Remote, archive and filesystem-image URI syntax stays
inside the storage libraries and InfiniFolder's IPC provider. Expiring Folder
relay links are never written into playlists.

Version 0.1.1 resolves queued identities with libinfiniselect on a worker before
opening audio, images, video or a gapless preload. It keeps valid current grants
and requests a fresh access link when needed, including canonical SAF locations
which this application cannot read directly. A resolution failure stops with the
provider's error and leaves the queue intact; it does not mark every track
unreadable or attempt to open an SFTP address through Android's local adapter.
Install the current InfiniFolder build alongside client updates when testing
remote playlists; the optional storage provider runs in that application.

## Remote metadata enrichment

Remote tag and artwork reads now use a 30-second cooperative budget for positional
sources and 10 seconds for other inputs, with 16 MiB and 512-read limits per probe.
A failed playlist metadata probe is retried once after the first pass over queued
audio. A blocked provider call may outlast the elapsed-time budget; SFTP over cellular
still needs a post-change device check.

The 0.1.1 Android build passed `./build.sh --console=plain` on Termux with all
91 unit tests passing, including a saved-SFTP-playlist regression. The packaged
manifest reports version code 2. This does not establish device playback or
successful access to a user's saved remote connection.

Version 0.1.2 starts the next audio item over silent ANSI output while the
terminal finishes scrolling, and crossfades visual image changes for one second.
Its Android build passed with 95 unit tests; the APK reports version code 3.
Device playback and visual transition behavior still need on-device acceptance.

## Queueing media

The queue add flow selects audio, video and images together; InfiniMedia requests all three supported media categories without a category-checkbox prompt. From InfiniFolder, **Queue all media in InfiniMedia** sends the directory identity and access grant to Media. Media recursively lists the directory through libinfiniselect, filters supported audio, video and image items, and queues them alphabetically. Runtime format capabilities and MIME/extension filters determine which items are offered.

## Spotify workspace

Debug builds expose an optional Spotify workspace from the player's hamburger menu with live App Remote playback metadata and controls, Spotify Web API catalog search, playlist browsing, and supported playlist edits. Set up a Development Mode client ID and redirect URI in the workspace; account-specific requirements and individually disabled features are documented in [the Spotify workspace guide](docs/spotify-companion.md).

## Home-screen mini player

InfiniMedia provides a one-row, horizontally resizable Winamp windowshade widget.
It shows the current track in the skin's 275×14 windowshade bar, scales to the available
width while preserving that ratio, and stays top-aligned in the widget box. Tap
the title area to open the player; the small windowshade buttons control playback.
The track title scrolls through the title lane when it is longer than the lane.

## ANSI art and ANSI Music

`.ans` and `.ansi` files can be queued alongside audio, images and video. InfiniMedia
detects UTF-8 versus CP437, interprets ANSI terminal control and color sequences in
an 80-column display, and draws the output in the visual-media pane. Long output
scrolls at 9600 baud (8N1 timing). Embedded ANSI Music commands use libinfinisound's
PC-speaker synthesizer and play through the end; the finished frame remains visible
if the tune outlasts the text. If a silent ANSI item is followed by audio, that audio
starts over the still-scrolling terminal; the ANSI sequence remains visible until
complete. Other ANSI items advance when their display and any embedded audio finish.
Visual image changes crossfade over one second. ANSI Music is played locally;
disconnect Cast before starting an ANSI item.

## Build script

`./build.sh` builds the debug APK and runs the application's JVM unit tests.
It fetches only the pinned library closure before invoking this checkout's Gradle wrapper.
Additional Gradle arguments are forwarded unchanged, for example `--max-workers=1` or `-PtargetAbi=arm64-v8a`.

## Fresh checkout build

Install JDK 17 or 21, Python 3, Android SDK platform 36, build tools 35.0.0,
NDK 27.2.12479018 and CMake 3.22.1. Set `ANDROID_HOME` (or `sdk.dir` in this
checkout's untracked `local.properties`).

```sh
git clone https://github.com/infiniforge/infinimedia.git
cd infinimedia
./build.sh --max-workers=1 --console=plain
```

The debug APK is `build/outputs/apk/debug/InfiniMedia-debug.apk`. Optionally pass
`-PtargetAbi=arm64-v8a` to restrict application packaging. Source dependencies
and their transitive closure are pinned in `dependencies.lock.json`; fetching
never requires a sibling application. It refuses to overwrite changed dependency
checkouts. Run `python3 scripts/fetch-dependencies.py --check` to inspect pins.
The flattened app pins choose one exact revision for each shared library and
verify that it descends from every library's declared dependency commit.

For Termux, install its JDK, clang, aapt2, Python, patchelf and libopenmpt packages.
The build script configures native aapt2 automatically; direct Gradle calls need
`android.aapt2FromMavenOverride` set to the installed executable. The Termux native bridge uses `PREFIX`, not a fixed machine
path. Its native tracker adapter currently targets arm64; other hosts retain the
existing portable tracker implementation and use the NDK for the other bridges.

Compilation and local unit tests do not validate Android grants, audio output,
casting, codecs installed on a device, or storage provider lifecycle behavior.
This README records InfiniMedia build checkpoints; the [historical suite-wide
audit](https://github.com/infiniforge/infinifolder/blob/main/docs/architecture-audit.md)
retains the earlier cross-app verification matrix.

Extracted from gretchycat/infinifolder's viewer-audio, viewer-video and viewer-host
sources; the originating repository retains their history. Original InfiniMedia code
is licensed under MIT; preserve bundled third-party notices and skin/font attribution.
See LICENSE.md.

## Build environment discovery

`./build.sh` honors `ANDROID_HOME`, `ANDROID_SDK_ROOT` or this checkout's `local.properties`. With none configured, it discovers an installed SDK in `~/android-sdk`, `~/Android/Sdk` or `~/Library/Android/sdk`, and reports a clear error if absent. It does not install an SDK or write local configuration. On Termux it passes the installed native `aapt2` explicitly and defaults arm64 packaging to `arm64-v8a`; explicit Gradle arguments can override that default. Direct `./gradlew` invocation still requires SDK/tool configuration.

Run `python3 scripts/test-android-build-env.py` for the build entry point's isolated regression checks.

## Owned media assets

Infinimedia Default is the sole packaged skin, generated reproducibly from `theme/` by `scripts/package-default-theme.py`. The four original Winamp archives are preserved under `test-assets/skins` for compatibility tests, outside the APK; original embedded author readmes are preserved. The optional original SF3 bank and its upstream license/provenance live in [`test-assets/soundfonts`](test-assets/soundfonts/README.md). They are outside production source sets, preserving the existing portable synthesizer/user-import behavior. Media tests require every archive and verify the bank's original hash. No asset fixture is read from Folder or another app.

## Android verification checkpoint

On 2026-11-11, implementation commit `9f53814` produced its debug APK and passed 76 unit tests in the user's independent Termux checkout. `./build.sh --max-workers=1 --console=plain` ran with SDK environment variables unset and no local.properties, plus a guard rejecting project/source roots outside that checkout. The 11 build-environment regression checks also passed. APK inspection found exactly four Winamp archives, no SF3 bank and no advanced Folder storage implementations. These checks do not establish device UI, grants or playback behavior. Ubuntu testing and other platform ports remain deferred.

The ANSI and ANSI Music implementation also built on 2026-11-11 and passed all 86 JVM unit tests. The generated and packaged Android intent filters include `.ans` and `.ansi`; the debug APK is 70 MiB. No device playback or UI test was run, so audio output, terminal rendering and playlist timing still need runtime validation.

## Infinimedia Default theme

The custom theme in [`theme/`](theme/README.md) is the default for new installations.
Existing imported skins and explicit palette choices remain available; saved
references to removed bundled archives fall back to this default artwork.
Its corrected `main.iff` is the full opaque faceplate with native palette cycling.
The visual media pane is framed with the VIDEO title sprite and GEN side/bottom
pieces, scales with the player, and retains title-bar collapse and its 16:9 stage.
Skin metadata names it **Infinimedia Default** and preserves the original artwork
attribution to Sven Kistner, Zarko Jovic, GuidoD and Wildrose-Wally.

Skin images use Canvas format discovery, so logical `main.bmp` sprite lookups can
resolve IFF, PNG, SVG and other supported decoders. `theme.json` can select an
arbitrary filename or up to four same-size image layers. IFF palette cycling
animates while the player is resumed and pauses with its lifecycle. SVG/SVGZ,
including the preserved [`infini.svg`](infini.svg) source, render as still images;
custom SVG color-cycling metadata is ignored. The default faceplate is authored
in `theme/main.ora`; the skin packages the ORA unchanged and Canvas cycles its
visible IFF layer directly over the static base. The complete decoded canvas is
scaled to fit the Winamp faceplate.

```sh
python3 scripts/test-package-default-theme.py
# After ./build.sh, on a local Android 10+/Termux runtime:
python3 scripts/verify-theme-runtime.py
```

The build and theme tests require Python 3. No image conversion package is
needed to build the default skin.

The runtime probe checks real SVG/IFF/ORA pixels, cache play/pause/clear, format
signature detection, and frame resizing. It exports full-frame PNG previews to
`build/theme-runtime/`. It does not exercise Activity layout, touch input, video
surfaces, Android permissions or visible on-device playback.

## Default-theme verification checkpoint (2026-11-11)

Implementation 9938277 passed `./build.sh --max-workers=1 --console=plain` in the
independent user checkout with SDK variables unset, no local.properties and a
source-root guard. All 80 app tests and 11 build-environment checks passed.
The APK contains exactly `assets/skins/Infini.wsz`, with no SF3 or other skin
archives. All 8 Android raster/lifecycle checks and 3 packaging checks passed.
The generated skin bytes match between source packaging, the independent build
and its APK (SHA-256 `2165e2594f635273c881cb21e7117bc20aa63058e2c27d1744ac72b9d933717b`).
This supersedes the earlier four-skin packaging checkpoint. Activity appearance,
touch and video surface composition still need device acceptance. Ubuntu tests
and other-platform ports remain deferred.

## File associations

The exported `InfiniMediaActivity` handles Android `ACTION_VIEW` with `CATEGORY_DEFAULT`, including `audio/*`, `video/*`, specific audio/playlist MIME types and content/file URIs. These filters are generated from linked runtime capabilities during the build. No system-wide audio default is changed automatically.

In Android's file-opening resolver, choose Infinimedia and **Always** when offered. A sending app that uses `Intent.createChooser` forces a one-time choice and cannot save an Android default. The app-info “Open by default” screen primarily manages supported web links and may not offer an audio-player selection. See [Android's intent resolution documentation](https://developer.android.com/guide/components/intents-filters).

Inside Infinifolder, use **Open with… → Remember in InfiniFolder → All files of this type**, then choose Infinimedia. Those are local preferences, separate from Android defaults. The Folder update migrates saved choices pointing to its removed internal media players; the shared preference update lets explicit type-wide choices supersede old extension defaults.

The runtime probe checks the built APK's binary manifest with Android's own IntentFilter matcher for opaque content IDs and audio/video/playlist MIME types. It also verifies static SVG/SVGZ rendering, unchanged IFF cycling and first-frame pixels, frame assembly, scheduler deadlines and cache lifecycle. It does not automate Android's visible resolver or default-setting UI.

## Static SVG / audio-default verification checkpoint

Implementation f3d7bea passed this repository's build.sh in the independent user checkout: 80 unit tests, 11 environment checks and all three theme packaging tests. All 13 real Android runtime groups passed against APK SHA-256 `a1bad381fe7f40f74cad1f3983b2228227dec88d5ae34daf9b4b5b8154d0fdb6`. They verify static SVG/SVGZ, unchanged IFF cycling, saved-default serialization/precedence, packaged audio intent matching, frame pixels and lifecycle/deadline behavior. Removed SVG cycling classes are absent from the APK. Visible Android chooser/Always interaction remains manual acceptance. This supersedes the earlier SVG playback experiment; no system default was changed by the probe.

## Authoring-thumbnail verification follow-up

The updated Canvas/Core/UI pins fix ORA/KRA authoring identity, large SVGZ classification and PostScript thumbnail aliases. Implementation aea7644 passed the independent build.sh with 80 unit tests and 11 environment cases; all three skin packaging checks passed. The Android probe passed 16 groups, or 17 with `--image-fixtures /path/to/filesystem-test-images/images` to include the original SVGZ. The real EPS/ORA/KRA and original SVGZ outputs were visually checked. Tested APK SHA-256: `468ce8fb555a1b114247b179b8b94e6f5656e04e879adb1da152654f3dcb43f8`. The fixture option changes test tooling only. No storage implementation or image-viewer screen dependency was added.


## Infinifx build checkpoint (2026-11-20)

The two-stage libinfinifx artwork pipeline and pinned native dependency update
passed the standalone Termux build:

```sh
ANDROID_HOME="$HOME/android-sdk" ./build.sh --no-daemon --max-workers=1 --console=plain
```

The debug APK assembled and all 118 JVM unit tests passed, including the two
random-pipeline and audio-metadata adapter checks. This is not device visual or
GLES performance acceptance; see [visualization integration status](docs/visualization-prototypes.md).


## InfiniFX display and motion follow-up — historical checkpoint, 2026-11-21

At that checkpoint, the graph defaulted to 100% output width and height with no outer inset. It rendered thin, screen-space-antialiased lightning traces at 20× animation speed, with seeded-random spines, six tendrils and shorter twigs per trace by default; each frequency column used one of up to eight popular colors from a deterministic 32×32 sample quantized to six-bit RGB, deduplicated by color bin, and ranked by frequency. Present zero-valued frequency bands had zero height at that library revision; the idle baseline applied only when band data was missing. Rotozoom smoothed tempo and audio modulation, integrated a continuous rotation phase, and clamped its rate to ±4 rad/s.
The library update is pinned at `4b0955cec4ced121ab69f5dd06c9006bbccceb5f`.
The standalone app build passed 133 viewer-audio tests and assembled the debug
APK. The artwork view resumes its render loop after fullscreen reparenting and
retries transient EGL failures with bounded backoff. Device visual and
performance acceptance remain outstanding; see
[visualization status](docs/visualization-prototypes.md).

## Editable InfiniFX chain — 2026-11-21

InfiniMedia now pins libinfinifx commit
`73291cfa9607f2b11885e5ef739ada88e2df854b`. The FX editor lists the available
filters/effects and current ordered chain. Each stage row has an effect dropdown
plus ✏️ edit, ⬆️ up, ⬇️ down, and 🗑️ delete buttons. Edit opens controls from the
effect's declared parameters; Up/Down reorder stages while preserving their
settings. Add effect remains at the bottom (up to 12 stages), and the selection
survives track changes. Lightning spectrum is the default final generator item
and can be replaced or removed. `:viewer-audio:testDebugUnitTest` passed 136
tests, and `ANDROID_HOME="$HOME/android-sdk" ./build.sh --max-workers=1 --console=plain`
assembled `InfiniMedia-debug.apk`. No Android device was connected, so the
updated editor and rendered appearance remain unverified on device.


## InfiniFX rotation follow-up — 2026-11-21

InfiniMedia now pins libinfinifx commit
73291cfa9607f2b11885e5ef739ada88e2df854b. Rotozoom and kaleidoscope
advance independent rotation phases from monotonic render timestamps, cap each
update to 100 ms, and keep moving without audio metadata. Their defaults are
1.0 and 0.8 rad/s at 120 BPM, with bounded optional tempo/audio modulation.
The FX chain editor uses a dropdown and ✏️, ⬆️, ⬇️, and 🗑️ buttons per stage;
Edit exposes declared parameters, and Add remains below the chain. Lightning is
selectable, appended by default, and blended at its stage position.
The library passed 30 unit tests, its shader-source validator, and its standalone
AAR/sample build. InfiniMedia passed 135 viewer-audio tests and assembled the
APK with ANDROID_HOME="$HOME/android-sdk" ./build.sh --max-workers=1
--console=plain. Neither rotation nor lightning appearance was checked on an
Android device.


## FX stage controls — 2026-11-21

Each effect row now has an effect dropdown, ✏️ Edit, ⬆️ Up, ⬇️ Down, and 🗑️
Delete buttons. Edit builds parameter controls from the selected libinfinifx
descriptor (numeric sliders, enum dropdowns, and boolean switches). Parameter
values are stored per stage, preserved when moving a row, and applied to that
node in the graph. `ANDROID_HOME="$HOME/android-sdk" ./gradlew
:viewer-audio:testDebugUnitTest --no-daemon --max-workers=1 --console=plain` passed
136 tests with no failures; `ANDROID_HOME="$HOME/android-sdk" ./build.sh
--max-workers=1 --console=plain` assembled `InfiniMedia-debug.apk`. `adb devices
-l` showed no connected device, so touch layout and visual behavior are not
verified on device.

Debug builds share [standard screenshot/log export actions](docs/debug-actions.md).
