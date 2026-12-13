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

## Cast playback

The Cast button uses the Cast SDK's MediaRouter control. It opens Android's
system output switcher where available and the standard MediaRouter chooser
or controller on other devices. The SDK owns an enabled remote media session
so Android handles hardware volume keys and shows its receiver volume panel.
The same SDK session provides the receiver's media notification controls.
The handset's media session and local volume and balance controls are inactive
while the receiver owns playback. A service notification keeps the LAN sender
available in the background.

Stopping Cast ends playback on the receiver and leaves the handset paused.
Session callbacks distinguish preparation, buffering, playback, and pause.
Progress and queue transitions use the receiver's current media identifier, so a
late status from a replaced item cannot advance the playlist. If the control
connection is temporarily suspended, the handset stays silent. On reconnect
InfiniMedia adopts only the active or preloaded stream from its own queue.

The native receiver queue gives upcoming items up to 45 seconds to preload.
InfiniMedia reserves prepared sources, keeps up to 256 KiB of the beginning of
each upcoming seekable item, and serves those bytes directly on range requests.
For compatible audio-only playback, groups of up to four exact-frame,
positionally readable songs share one normalized PCM/WAVE stream. The bounded
preparation window for a foreground load keeps a slow source from holding up
the session. Separate receiver items, including groups, use native preloading
and may still have receiver-dependent gaps. Unsupported files can use the
individual-item path without changing their local playback status.

A screen receiver gets compatible video with its original audio or 384×216
HLS visualization with H.264 and AAC at 10 fps. Each visualization segment starts with
an independently decodable picture. Neighboring PCM warms the encoder across
segment boundaries, and the bounded cache prepares up to four segments ahead.
The next visualization is warmed while the current item plays. The renderer drops to 5 fps when encoding starts falling behind and falls
back to audio after sustained overload at that rate. It prewarms the next
visualization only when the current stream has enough buffered drawings and
encoder time to spare. If the current track is about to end without that
headroom, the sender queues audio for the next track. Video byte ranges keep up to 512 KiB in flight while the receiver drains the socket.

The December 13 diagnostic capture recorded 21 AAC segment-finish errors
and 40 visualization segments whose preparation exceeded their 1.6-second
playback duration. The encoder now remembers EOS even when it arrives during
an opportunistic drain, and it can finish once all published AAC access units
are available. If a requested segment still fails, the sender falls back to
audio at the receiver position. The same capture showed source-preparation
failures, so next-track preparation now resolves each authoritative source
through libinfiniselect before opening its access URI. A later capture shows
a 7.6-second buffer stall at the same receiver position while the encoder
repeatedly spent more than 1.6 seconds producing 1.6-second segments.

For device acceptance, compare a known gapless album on a speaker and screen.
Test transitions with a slow source as well as local files. Pause and seek during
buffering, change the queued order, and stop from both the route controller and
the app. Confirm the receiver stops, the handset stays paused, and hardware
volume controls follow the selected route. Sender unit tests cover stream
continuity and delayed receiver status, while receiver buffering, audible gaps,
and Android route behavior need a connected device.

## Storage boundary

All file selection, source resolution, URI grants and save destinations use
libinfiniselect. The app reads its returned Android content URIs.
`libinfiniselect` preserves authoritative resource identity separately from a
current Android access URI and can resolve resources exposed by Infinifolder's
provider. Infinifolder remains an optional companion: without it, Media retains
the library-owned SAF/local-file fallback. Installed-Folder failures remain
visible and never trigger an app-owned fallback picker. See [storage integration](storage.md).
