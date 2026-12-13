# InfiniMedia architecture

InfiniMedia is an independent Android media player. Its own Gradle root owns the
application and audio and video viewer modules. It does not include Infinifolder
or Infiniscribe as Gradle projects and does not import their application source.

## Application ownership

- The application root owns launch routing, app configuration, exported intent
  handling, and generated Android file-opening filters.
- `modules/viewer-audio` owns audio playback UI and service behavior, queues,
  playlist generation and persistence, Cast integration, and the bridge from
  shared audio decoding to Android output. Directory requests use libinfiniselect
  listings to recursively find supported audio, video and image sources. Its
  hamburger player menu groups player settings and optional provider entry points.
- `modules/spotify-companion` owns Spotify OAuth/PKCE storage, the bounded Web
  API client, App Remote lifecycle, Spotify workspace UI, and per-feature approval
  flags. It connects only after user action and keeps Spotify playback outside
  the native decoder and visualization pipeline. See [Spotify workspace](spotify-companion.md).
- `modules/viewer-video` owns video playback controls, lifecycle, and media
  source leases while using the public `libinfinivideo` API for playback.
- `modules/viewer-audio` keeps the PCM-driven spectrum, oscilloscope, and VU
  prototypes for its classic skins and hosts a `libinfinifx` graph for the audio
  visualizer. Its TextureView-backed `FxArtworkView` owns an EGL/GLES render
  thread and only supplies the current artwork texture to an explicit image
  generator stage. The first visualization preset and fresh default are the
  screenshot's chain: parametric curve, oscilloscope, lightning spectrum,
  rotozoom, then kaleidoscope. Each filter reads the preceding chain
  output; generator outputs composite at their place in the chain. Filters
  placed before the first generator are currently omitted from the app graph.
  Media does not capture the current screen or wallpaper as a source texture;
  the library's generic source fallback works only when a host supplies one.
  The image generator's Properties slider sets its output width from 0.1 to 1.0;
  height follows image aspect ratio, with vertical center-cropping if it exceeds
  the output bounds. Each stage has a dropdown, ⚙️ Properties,
  reorder, insert-at-position, and delete controls; every slot can select any
  available generator or filter, and item types can repeat. There is no app-level
  arbitrary 12-item cap; the chain list allows up to 64 items, subject to the
  expanded graph's 64-node and 128-connection bounds. Repeated image generators share their source
  widthScale.
  The player window is opaque, with a black backdrop in fullscreen. A player-owned
  metadata label remains above the graph. The editor supports named saved presets and a chain-wide audio gain (manual 1.0× by
  default, with optional automatic normalization); presets retain both settings.
  The lightning spectrum maps 16 normalized bands to staggered strike heights.
  It uses up to eight artwork colors from a deterministic 32×32 sample and
  fades silent bands out when `idleHeight` is zero. Beat lightning consumes
  timestamped spectral onsets, with a separate sensitivity, cooldown, and
  strength response per stage. Tempo still drives continuous effects such as
  rotozoom. The standalone bolt exposes normalized endpoints and an RGB afterglow. Media forwards immutable metadata and owns
  the live parameter editor and metadata fade schedule.
  The host adapter also forwards up to 128 signed waveform samples from that PCM snapshot for the generic `generator:oscilloscope`; other reusable generators include an energy-shaped parametric curve and procedural plasma. The library receives immutable frame metadata and performs no audio capture or analysis.
- `libinfinifx` owns the public graph/effect API, GLES executor, shaders, and
  per-node state. Its Infinimedia adapter is app-owned and does not import this app.
- `libinfinisound`, `libinfinivideo`, `libinfiniselect`, and `libinfiniui` own
  reusable APIs and adapters in their respective repositories.

Some shared library types retain the `com.infinifolder.*` package namespace for
compatibility. That namespace does not mean the Infinifolder application is a
build dependency. Application and library revisions are pinned within this
checkout; see [standalone build instructions](../README.md#fresh-checkout-build). The
libinfinifx dependency is source-pinned in `dependencies.lock.json` and included
as a Gradle composite; no sibling checkout or app project dependency is used.

## Musical onset timing

The handset analyzer reads the decoded WAVE cache sequentially with bounded
lookahead, through the existing Sound PCM reader. Sound reports attack
timestamps at the center of overlapping Hann windows, independently of the
display spectrum and render rate. InfiniMedia releases due events to FX when
Android’s presentation timestamp reaches them, projected to the frame’s
estimated display time. It uses the current player-position estimate when
Android has no timestamp. Seek and source changes clear pending events and the
lightning layers’ trigger histories. For Cast video, encoder output consumes
onsets by the same media timeline as the multiplexed audio and video. An
audio-only Cast route uses the receiver’s reported position. If a direct
compressed Cast stream has no exact PCM seek support, the handset still
displays its spectrum and meters through the existing analyzer.

## Cast visual output

The Cast sender chooses between the audio route and screen playback using
the receiver's advertised video-output capability. Standalone video's Cast
action hands the granted URI, starting position, and playback state to the
playlist player. Compatible queued videos are served through the existing
range-capable storage adapter, with their original video and audio tracks.
The Cast server reads up to 512 KiB ahead per video request while the receiver
drains the connection. It sends the first block as soon as it is available and
logs source-read and receiver-write timing independently.

For songs on a screen, libinfinisound supplies normalized PCM. A
session-owned EGL encoder renders the selected libinfinifx graph with audio
metadata computed from that PCM. The localhost/LAN Cast server exposes a
token-scoped HLS playlist and lazily encoded MPEG-TS segments. Each segment
starts with an independently decodable AVC frame and contains timestamped
AAC-LC audio. The AAC encoder receives neighboring PCM on both sides of each
segment. Only access units on that segment's presentation timeline are sent,
so the start of each segment does not include a fresh encoder warm-up.
A bounded cache holds recent segments, and route/track changes
retire the stream and its PCM and encoder resources.

## Storage boundary

All file selection, source resolution, URI grants and save destinations use
libinfiniselect. The app reads its returned Android content URIs.
`libinfiniselect` preserves authoritative resource identity separately from a
current Android access URI and can resolve resources exposed by Infinifolder's
provider. Infinifolder remains an optional companion: without it, Media retains
the library-owned SAF/local-file fallback. Installed-Folder failures remain
visible and never trigger an app-owned fallback picker. See [storage integration](storage.md).
