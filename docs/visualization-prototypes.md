# Visualization prototypes and FX pipeline

Infinimedia keeps player-owned visualizer prototypes and hosts a reusable
libinfinifx graph for audio artwork. The app owns presentation, bitmap input,
audio metadata adaptation, and GLES lifecycle; the library owns reusable
filters, generators, graph execution, and per-node simulation state.

## Retained prototypes

- `VisualizerView` remains in the player console and classic Winamp modes. It is
  not drawn over or underneath the audio artwork graph.
- `WinampMainWindowView` can switch among spectrum, oscilloscope, and VU modes.
- `RealAudioVisualizerBridge` exposes the existing decoded-PCM analyzer data;
  these views do not decode or analyze audio independently.
- Static images, animated images, video, ANSI output, and ANSI Music continue
  through their existing presentation paths. They do not use this FX graph.

## libinfinifx host pipeline

`modules/viewer-audio` pins libinfinifx in `dependencies.lock.json` and includes
the source checkout as a standalone Gradle composite. The app-owned
`FxArtworkView` uploads audio artwork as an input texture and renders graph
output into a transparent TextureView. The artwork is read only by an explicit
`generator:image` stage; there is no implicit album-art source in the audio
chain. Media does not capture the visible screen or system wallpaper. The
player window is opaque. A host that supplies a current-screen snapshot can use libinfinifx's generic source
fallback, but Media does not currently supply one.

The first preset, **Audio Line Art**, is also the fresh default:
`generator:parametric-curve → generator:oscilloscope →
generator:lightning-spectrum → distort:rotozoom → distort:kaleidoscope`.
Manual gain starts at 1.0×; optional Auto gain smoothly normalizes audio
metadata sent to reactive effects. Named presets save stage IDs, parameters, and
gain settings in private app storage. Generators after the first output are
alpha-composited at their chain position; filters consume the current chain
output. The UI allows insertion and replacement at any slot, but a filter
before the first generator is currently omitted when Media builds the render
graph. There is no arbitrary 12-stage app cap; the chain list allows up to 64
items, subject to the expanded graph's 64-node and 128-connection limits. Repeated image
generators share `widthScale`.

The image generator is app-owned. Its Properties slider sets image width to
0.1–1.0 of output width. The image is centered and sampled once; height follows
the bitmap aspect ratio, with vertical center-cropping if it exceeds the output
bounds. Album art appears in the graph only through this stage. The player-owned
metadata card is a separate UI overlay above the graph.

The FX editor lists the library's selectable filters and generators plus
`generator:image`. This currently includes `generator:text-scroller`, but the
Media frame adapter does not yet provide the `FxTextInput` it requires, so that
stage cannot render successfully. The built-in `composite:blend` is also not
listed; Media automatically composites generator outputs at their chain slot.

Fullscreen media uses a black backdrop. The windowed player uses the active
app theme. The FX texture retains alpha for compositing within the opaque
player window.

The library options include pass-through, CRT, LCD, rotozoom, kaleidoscope,
water refraction, heat ripple, fire, lightning spectrum, beat lightning, lightning bolt, audio oscilloscope,
audio parametric curve, plasma, and text scroller. Media forwards existing PCM
bands, VU levels, up to 128 signed waveform samples, BPM estimates, and onset
events through immutable audio metadata; InfiniFX performs no audio capture or
analysis.

All three lightning generators share a seeded, branching channel. A dim stepped
leader grows toward the destination, a bright return stroke travels back along
the channel, and the channel fades into a colored afterglow. The spectrum uses
the artwork palette and lets silent bands fade out when `idleHeight` is zero.
Beat lightning chooses new endpoints on timestamped spectral attacks. Its
Properties expose sensitivity, cooldown, and strength response. The Rainbow
Lightning preset color-cycles the kaleidoscope output before adding a second
bolt layer in its natural colors. The
standalone bolt offers fixed endpoints and a repeat interval.

The FX editor opens from the visual pane beside the full-screen button. Saved
preset management and manual/automatic gain controls are implemented. The
current integration build and its validation limits are recorded at the end of
this page.

### InfiniMedia-specific visualizer ideas

These are host-layer mappings and presentation choices. The shared shader library receives generic textures, normalized audio snapshots, parameters, and channels.

- Offer music-oriented presets that map the existing 16-band spectrum, RMS, onset events, tempo, and beat phase onto generic generators such as parametric curves, plasma, radial spectrum, particles, and spectrograms.
- Let the host extract colors from the current artwork and send them through generic palette channels. A library shader consumes color values without knowing where they came from.
- Add an optional artwork-palette aura or color-field preset, built from supplied palette values rather than an implicit artwork input.
- Keep title, artist, album, and playback-position displays as host-owned overlays or metadata generators. Image filters continue to operate only on their explicitly connected image input.
- Offer visualizer-specific compositions such as plasma → kaleidoscope → CRT, parametric curves → rotozoom, and an explicit artwork-image generator layered over a generated scene.
- For XY scope and stereo-orbit presets, provide a bounded left/right PCM sample window in the host adapter; normalized spectrum bands alone do not contain waveform phase detail.

### Artwork and metadata composition

Static still-image presentation uses a separate center-crop ImageView; its
`ArtworkCropGeometry` helper and `ArtworkCropGeometryTest` cover that path. Audio
artwork is different: the FX image generator uses `widthScale` to set display
width, preserves the source ratio, and center-crops vertical overflow when the
computed height exceeds the graph output. The crop is represented in frame
geometry so downstream filters process the same displayed image.

The MTV-style metadata label is a player-owned child overlay outside the FX
graph. Audio metadata uses five rows in this order: artist, quoted track title,
album, record company, and producer. All rows use the same font; missing label
or producer metadata is an empty row. When no actual metadata is present, the
filename is shown alone. A square album-art thumbnail precedes the text and
matches the rendered text block's height. Artwork and text share the same
container and fade schedule, so they appear and disappear together. The current metadata
readers provide artist/title/album; record company and producer are optional
AudioTrack fields and remain blank until a source supplies them. The label is
brought above the GPU artwork and spectrum layers and does not shrink the graph's
full-pane viewport. Its black background is approximately 15% opaque. For audio
with a known duration longer than 22 seconds, it remains visible through 10
seconds, fades out during seconds 10–11, and fades in during the final 11–10
seconds. A backward seek recomputes opacity from playhead time. Short tracks
keep the label visible because the hide and end-fade windows would overlap. With
unknown duration it fades out after 10 seconds and stays hidden.

The host maps the existing smoothed 16 spectrum bands to normalized low/mid/high
energy and uses the existing VU RMS/peak values. libinfinisound estimates tempo
from the low-band envelope for continuous modulation. The spectral onset
detector supplies independent timestamped events. Rotozoom and kaleidoscope integrate
their own rotation phases from monotonic frame timestamps. Rotozoom keeps its
configured rotation speed; the host integrates estimated BPM over playback-position
deltas to create a smooth tempo phase for zoom pulses. The phase follows tempo
but does not identify the track's exact downbeat. When tempo is unavailable,
rotozoom falls back to a smoothed low-frequency energy envelope. Transient events
remain available to other effects through FxAudioEvent. Missing or stale metadata
leaves autonomous effects animated and audio modulation at its neutral value.

FX currently runs for audio artwork bitmaps only. Static still images use the
existing center-crop ImageView. Video remains on its existing playback renderer
because its current output uses `GL_TEXTURE_EXTERNAL_OES`; libinfinifx currently
accepts `GL_TEXTURE_2D` only. Animated image, ANSI, and ANSI Music also bypass
the FX graph. These paths remain on their existing renderers; the library is
packaged as an app dependency and does not need a separate Android application
installation.

## Removed simulation

The app no longer contains the previous live CPU heat/smoke simulation, wind and
lightning effects, shared mutable simulation fields, or their OpenGL overlay.
Heat ripple and fire are now independent built-ins in libinfinifx; the app does
not maintain shared effect simulation state.

## Verification status

On 2026-11-20, after pinning libinfinifx commit
`7bc9ae8b115ba54b469c765bd5d34f77deb46f5c`, the standalone Termux command
`./build.sh --no-daemon --max-workers=1 --console=plain` completed successfully.
It assembled `InfiniMedia-debug.apk` and passed all 121 JVM unit tests, including
the seven `FxPipelineTest` cases for valid generated graphs, lightning overlay,
lightning-only fallback validation, visible idle baseline, and editor parameter
propagation. The build includes the TextureView/EGL renderer, lightning generator graph
branch, silent-band visibility floor, parameter editor, and `audio.fx.*`
diagnostic events. The pinned
libinfinisound Termux compatibility update remains at
`3412205da2501248a0c89f5ab9402049fc89cfd9`.

The standalone libinfinifx validation at the same library commit also passed
`:fx-core:test`, built its GLES library and sample APK, and passed
`python3 scripts/validate-shaders.py` (12 shader checks). These are compile,
portable unit-test, and shader-source checks only. `adb devices -l` reported no
attached device, so the lightning appearance, orientation, TextureView
composition, frame rate, and thermal behavior have **not been verified on an
Android device**. See [app architecture](architecture.md) and the
[libinfinifx effect guide](https://github.com/infiniforge/libinfinifx/blob/main/docs/effects.md).

On 2026-11-21, the segmented spectrum view was used as a fallback underneath
the FX surface until a successful EGL buffer swap. That historical fallback was
later removed from the audio artwork pane; `VisualizerView` remains in the
player console. The 2026-11-21 build and its 121 passing JVM tests are retained
below as historical evidence. Current FX rendering records source size, surface
availability/destruction, skipped render inputs, errors, and successful swaps.

### Onset analysis and diagnostics

The previous bridge selected 30 Hz display-sized PCM excerpts and inferred
lightning hits from bass differences. It could discard attacks between
excerpts and assigned event time at callback delivery. The renderer also
inferred extra hits from tempo and applied a fixed 165 ms strike interval.

The new detector analyzes contiguous PCM in roughly 21 ms Hann windows with a
quarter-window hop. It reuses Sound’s FFT, combines stereo power, and computes
positive frequency-whitened log flux with independently adaptive thresholds
across ten bands. It combines simultaneous spectral coverage with the strongest
local rise, so isolated kicks and hats can contribute. A local peak and a
short detector retrigger interval prevent repeat detections of the same attack.
The separate FX policy controls each layer’s sensitivity and strike cooldown.
A strong hit changes endpoint reach and brightness through the existing shader.

Turn on **Onset diagnostics overlay** in the FX editor. The plot shows the
last three seconds at the presentation clock, with blue flux, yellow coverage,
and white onset markers. Green and red marks show independent accept/reject
decisions from lightning. The band bars show flux and adaptive threshold
ticks. The clock label and last decision identify fallback timing and late
deliveries. Android’s audio timestamp and one display refresh provide the
handset timing estimate. Bluetooth route delays, GPU/compositor timing, and
receiver playback still require device measurements.

### Latest build checkpoint — 2026-11-21

With libinfinisound commit 095c4216ee71257779f7b4f31749cf57f4e2f583 and
libinfinifx commit d48be61714fc4fa231d3eb48df9d56dd7a6869ff pinned in
`dependencies.lock.json`, `./build.sh --max-workers=1 --console=plain`
completed successfully. It built `InfiniMedia-debug.apk` and passed all 123
viewer-audio JVM tests, including the graph-stage, audio metadata adapter, and
metadata fade tests. In the standalone libinfinisound checkout,
`./gradlew :audio-core:test --no-daemon --max-workers=1 --console=plain`
passed, including synthetic 120 BPM pulse and transient-ID coverage. The
libinfinifx `:fx-core:test` task passed, and the app build compiled its GLES
module with the BPM-aware rotozoom runtime.

These are compiler and portable test results. `adb devices -l` listed no
attached device during this checkpoint, so album-art cropping, layer order,
rotozoom tempo behavior, label fade appearance, shader output, and frame timing
remain **not verified on device**.


### GLES shader compile follow-up — 2026-11-21

The latest supplied diagnostic bundle reports a 768×768 artwork bitmap and a
1276×717 FX surface, but every graph render fails before drawing with the
#version directive not on the first line. The screenshot therefore shows the
underlying ImageView fallback; it does not show the rotozoom pipeline.

The fix is in libinfinifx commit
64be3fec6bf3cf65e9ee1ca2b1a019f6a33c54ab, now pinned in
dependencies.lock.json. The backend trims Kotlin raw-string indentation
before GLES compilation. A fresh Infinimedia build against that pinned commit
passed all 125 viewer-audio JVM tests and assembled the debug APK. The
center-crop mapping remains unchanged: for square source art in a 16:9 pane,
the visible source rectangle is Y=7/32..25/32, centered at Y=1/2. No Android
device was connected after the fix, so actual shader-driver compilation and
the artwork's on-screen placement are not yet verified on device.


### MTV metadata label follow-up — 2026-11-21

The audio lower third now renders artist, quoted title, album, record company,
and producer as five rows using the same typeface and size. Missing company or
producer values keep their row blank. If all available metadata is absent, the
filename is shown alone. Optional company/producer fields are preserved in the
app's saved playlist snapshot; current metadata readers do not populate them.

PASS: ANDROID_HOME="$HOME/android-sdk" ./build.sh --no-daemon --max-workers=1 --console=plain
completed and assembled InfiniMedia-debug.apk. The viewer-audio JVM suite
reported 129 tests, 0 failures. adb devices -l reports no attached device;
metadata appearance and GLES layer visibility remain not verified on device.


### Centered spectrum and smoothed rotozoom — historical checkpoint, 2026-11-21

At this earlier checkpoint, the lightning generator used a 90% width default.
The later full-output outline and artwork-palette behavior is recorded below.
The then-current build verified normalized metadata and bounded rotozoom.

PASS: `./build.sh --max-workers=1 --console=plain` completed after resolving the
pinned source dependencies, assembled `InfiniMedia-debug.apk`, and passed all
129 viewer-audio JVM tests (0 failures). `adb devices -l` reports no connected
device. Shader-driver compilation, zero-band pixels, visual width, and runtime
rotozoom smoothness remain **not verified on device**. The library checkout separately passed its portable/GLES tests, AAR/sample
build, and GLSL syntax validation for 12 shader stages at this commit.


### Full-output artwork-palette lightning — 2026-11-21

At that checkpoint, the graph defaulted to 100% of the image width and height. The lightning
generator draws outlined electric paths only, with no filled rectangular bars.
Its procedural lightning evolves at 20× real time. The current treatment uses
thin antialiased lines with seeded-random tendrils. Outline colors cycle through
the eight most common unique colors from a deterministic 32×32 bitmap sample quantized to six-bit RGB.
The library receives these values through `FxMetadataChannels`, so palette
extraction remains an app-owned operation. `FxArtworkView` resumes rendering
when reattached after fullscreen reparenting, ignores stale SurfaceTexture
destroy callbacks, and retries transient EGL lifecycle failures with bounded
backoff. Gain is linear by default to preserve the full normalized band range,
and present zero values remained zero height at that library revision.

The app pins libinfinifx commit `0d62f0bd132974a61e81e82a52e183150db76dec`.
PASS: `python3 scripts/fetch-dependencies.py --check` verified all pinned
revisions. PASS: `ANDROID_HOME="$HOME/android-sdk" ./build.sh --no-daemon
--max-workers=1 --console=plain` assembled `InfiniMedia-debug.apk` and passed all
133 viewer-audio JVM tests (0 failures, 0 errors, 0 skipped), including palette
ranking/deduplication, full-output graph defaults, and bounded render retry
delays. `adb devices -l` reported no attached device, so fullscreen GLES
recovery, visual palette contrast, actual edge coverage, shader-driver behavior,
and performance remain **not verified on device**.

### Random hairline lightning with tendrils — 2026-11-21

The lightning-spectrum generator now uses seeded, interpolated hash noise for
its trunk, side branches, secondary twigs, idle pulse, and flicker instead of
sine-wave shapes. Its bright core is screen-space antialiased at approximately 1.4 output
pixels at nominal scale. Six independently seeded tendrils and a short twig per tendril
are enabled by default; the editor adjusts tendril count, while preserving the
20× animation-speed setting. The editor replaces the previous stroke-width
slider with a tendril-count slider. `branchCount` replaces `boltWidth` in library
descriptor v5. The app pins library commit `4b0955cec4ced121ab69f5dd06c9006bbccceb5f`. The source revision and verification
results are recorded in the library's [test log](../libraries/libinfinifx/docs/builds-and-testing.md).

PASS: `python3 scripts/fetch-dependencies.py --check` verified the library pin.
PASS: `ANDROID_HOME="$HOME/android-sdk" ./build.sh --no-daemon --max-workers=1
--console=plain` assembled the InfiniMedia debug APK and passed all 133
viewer-audio unit tests (0 failures, 0 errors, 0 skipped). `adb devices -l`
reported no connected device, so the resulting lightning appearance and GLES
driver/runtime behavior remain **not verified on device**.


### Editable image-effect chain — 2026-11-21

The FX editor shows the current ordered chain as dark stage rows. Each row has
an effect dropdown and ✏️, ⬆️, ⬇️, and 🗑️ buttons. Edit opens the selected effect's
declared parameters; Add effect sits below the chain.
The chain accepts zero through twelve stages; the starting selection is
rotozoom, CRT, water refraction, and lightning spectrum, and it remains selected across track
changes. Fire and lightning spectrum are generator stages with explicit alpha
blending at their chain positions. Lightning is included last by default and can
be replaced or deleted. Stage parameters are editable from each row; saved
recipes remain future work.

InfiniMedia pins libinfinifx commit
`73291cfa9607f2b11885e5ef739ada88e2df854b`.
`python3 scripts/fetch-dependencies.py --check` verified all pinned revisions.
PASS: `ANDROID_HOME="$HOME/android-sdk" ./gradlew :viewer-audio:testDebugUnitTest
--no-daemon --max-workers=1 --console=plain` — 134 tests, zero failures,
errors, or skips. PASS: `ANDROID_HOME="$HOME/android-sdk" ./build.sh
--no-daemon --max-workers=1 --console=plain` assembled
`InfiniMedia-debug.apk` from the same library source tree.

The lightning shader also no longer clamps noisy spine positions at the band
edge, which could create a short straight vertical streak. Its antialiased core
is slightly stronger at about 1.4 output pixels at nominal scale. Shader syntax
validation, GLES AAR/sample assembly, and portable library tests passed;
`adb devices -l` reports no connected device, so the editor presentation and
updated stroke appearance remain **not verified on device**.


### Autonomous rotation follow-up — 2026-11-21

libinfinifx now advances both rotozoom and kaleidoscope from the host's
monotonic frame timestamps rather than depending on per-frame delta alone. The
first frame can use the supplied delta; later timestamp steps are clamped to
100 ms. Each effect owns independent state, uses no-audio motion by default, and
accepts optional bounded tempo/audio modulation. Defaults are 1.0 rad/s for
rotozoom and 0.8 rad/s for kaleidoscope at 120 BPM. InfiniMedia pins library
commit 73291cfa9607f2b11885e5ef739ada88e2df854b. The dependency check
python3 scripts/fetch-dependencies.py --check passed. The standalone build
ANDROID_HOME="$HOME/android-sdk" ./build.sh --max-workers=1 --console=plain
assembled the APK and passed all 135 viewer-audio tests. No Android device was
attached, so the animation is not verified on device.


### Lightning as an editable chain stage — 2026-11-21

The lightning-spectrum generator is now selectable like any other effect and is
included as the default final chain item. The graph creates its transparent
generator node at the selected stage and connects it to an explicit alpha blend
with the image produced by preceding stages. Later filters process that composite
normally. Removing lightning leaves no implicit generator or fallback overlay;
the empty chain is a source bypass. Its existing sliders configure the chain
generator. Graph tests cover stage order, explicit blend inputs, moving/removing
the generator, and the empty-chain bypass.

The latest verification passed `ANDROID_HOME="$HOME/android-sdk" ./gradlew
:viewer-audio:compileDebugKotlin --rerun-tasks --no-daemon --max-workers=1
--console=plain`, `ANDROID_HOME="$HOME/android-sdk" ./gradlew
:viewer-audio:testDebugUnitTest --no-daemon --max-workers=1 --console=plain`
(135 tests; 0 failures), and `ANDROID_HOME="$HOME/android-sdk" ./build.sh
--max-workers=1 --console=plain`, which assembled `InfiniMedia-debug.apk`. No
Android device was connected, so the editor and rendered placement are not
verified on device.


### FX row actions and parameter editor — 2026-11-21

Each stage row has an effect dropdown and UTF-8/emoji buttons for edit (✏️), up
(⬆️), down (⬇️), and delete (🗑️). Edit generates controls from the built-in
effect descriptor: sliders for numeric values, dropdowns for enums, and switches
for booleans. Values belong to each individual stage and travel with it when the
user changes its order. The graph receives the updated stage parameters.

`ANDROID_HOME="$HOME/android-sdk" ./gradlew :viewer-audio:testDebugUnitTest
--no-daemon --max-workers=1 --console=plain` passed 136 tests (0 failures, 0
errors, 0 skipped). `ANDROID_HOME="$HOME/android-sdk" ./build.sh --max-workers=1
--console=plain` assembled `InfiniMedia-debug.apk`. No device was connected; the
editor layout and its interactive behavior remain not verified on device.


### GL fallback and sequential input behavior — 2026-11-21

The app no longer updates the legacy spectrum fallback view while a GL frame is
rendering successfully. It remains a visible startup/recovery fallback when the
GL path is unavailable. The image graph is sequential: each transformer reads
the output of its prior chain item, so Kaleidoscope transforms the preceding
effect's result rather than independently sampling the original artwork.
`FxPipelineTest` covers that connection.

### Current integration checkpoint — 2026-12-08

InfiniMedia's dependency lock pins libinfinifx commit
`a32a67e68410844165e9885e8a2f58147ec8460e`. The standalone library Kotlin/AAR
build and the full Media `:assembleDebug` build passed. No unit tests or separate
GLSL source syntax check were run for the heat-ripple update. No device was
connected; shader-driver compilation and visual acceptance remain pending.
