# InfiniMedia application

## Purpose

InfiniMedia is InfiniForge's independent Android audio/video player, playlist manager, and media-presentation application. It plays supported audio, video, and animated or still visual media while owning the playback interface, queues, playlists, player settings, and presentation lifecycle. “Universal” is the product direction; available codecs and behavior depend on the app's declared libraries, Android device, source capabilities, and documented format limits.

## Primary use cases

- Open media from Android intents, local files, SAF, or an optional Infinifolder resource handoff.
- Build and persist queues/playlists, inspect available metadata/artwork, navigate items, and use supported gapless/preload behavior.
- Play supported audio including documented MIDI and tracker formats, with optional user-imported soundfonts where supported.
- Play supported video and present supported image/animation items in the visual-media surface.
- Use the retained PCM-driven spectrum, oscilloscope, and VU prototypes plus a libinfinifx graph over audio artwork, custom player themes/Winamp-style presentation, and available cast or external playback routes.
- Receive a Folder directory handoff, recursively list supported audio, video, and image resources through libinfiniselect, and assemble an alphabetized queue in Media.
- Use the hamburger player menu for settings, playlist/output actions, and, in debug builds only, a Spotify workspace for live external playback control, Spotify catalog search, and playlist management.

## Implementation status

Status note: implementation statements below reflect inspected source. Spotify account connectivity and live playback behavior still require device acceptance with a configured Development Mode app.

### Implemented in this checkout

This checkout contains an Android app with separate audio and video viewer modules. The audio host owns its player UI/service, playlist persistence and ordering, Android output, casting routes, and presentation; libinfinisound owns reusable decoding, synthesis, and analysis APIs. The audio module hosts a libinfinifx graph over audio artwork. Its first visualization preset and fresh default follow the screenshot's audio line-art chain: parametric-curve generator → oscilloscope generator → lightning-spectrum generator → rotozoom filter → kaleidoscope filter. Rotozoom consumes the preceding generated output; artwork enters only through the explicit image generator. That generator centers one image at a widthScale from 0.1 to 1.0; a too-tall image is vertically center-cropped to the output bounds. The audio player uses an opaque window with a black backdrop in fullscreen. A filter before the first generator is currently omitted from the app graph. The editor has no arbitrary 12-stage cap; its chain list allows up to 64 items, subject to the expanded graph's 64-node and 128-connection bounds. Per-item Properties, reorder, insert, replace, and delete controls support repeated generator/filter types. Repeated album-art generators share widthScale. Lightning spectrum, Beat lightning, and Lightning bolt are independently selectable generator stages. Lightning spectrum and Lightning bolt include a stepped leader. Beat lightning aligns its bright return stroke to detected musical attacks with per-layer sensitivity, cooldown, and strength response. Spectrum height follows normalized frequency bands. The player-owned metadata label remains above the graph. If a graph containing lightning fails, the renderer retries the lightning generator alone. The text-scroller item is selectable, but Media does not yet supply its required FxTextInput. Static images, video, animated images, ANSI, and ANSI Music remain on their existing paths rather than this FX graph. Video playback remains in its own module through libinfinivideo; libinfiniui and libinfinicanvas provide shared presentation and image functionality.

Source and current format guides document playlist and queue handling, gapless queue behavior, metadata/artwork work, MIDI and supported tracker rendering, image/animation presentation, visualization prototypes, ANSI/ANSI Music presentation, and a packaged custom skin. The output switcher exposes Google Cast and Android audio routes. The repository also contains dormant DLNA code. Only the app's documented supported formats/codecs are claimed; unsupported codecs should report failure rather than substitute invented audio. Device codec availability, receiver compatibility, real playback, and visual timing still have acceptance limits noted in the guides.

The [generated ecosystem map](ECOSYSTEM.md) lists component owners, exact dependency sources, and the current interapplication contracts.

## Responsibilities and shared libraries

InfiniMedia owns playback controls, queue/playlist behavior, app settings, Android media lifecycle/output, and presentation. It owns the `FxArtworkView`, bitmap texture upload, analyzer-to-metadata adapter, and the selectable FX chain/editor; reusable shaders, graph execution, and effect state belong to libinfinifx. The old shared-field app simulation remains removed. It does not own remote-storage drivers, archive/filesystem-image readers, or general-purpose codec implementations.

- libinfinisound: audio decoding, synthesis, analysis, and related audio processing.
- libinfinifx: reusable GLES 3 effect graph and built-in texture filters/generators.
- libinfinivideo: reusable video playback API/backend.
- libinfiniselect: open/save selection, grant-aware resource references, and lazy resolution.
- libinfiniui and libinfinicanvas: shared Android viewer/presentation and image decoding/animation APIs.
- libinfiniscribe: capability and processing integrations used for selected media/document routes where declared.

Exact dependency pins are authoritative in this repository's Gradle configuration and dependencies.lock.json.

## Interoperability

Infinifolder may supply remote and container access through its public provider contract. InfiniMedia stores the authoritative resource location in queue/playlist data and resolves a current content-access URI through libinfiniselect; temporary relay URIs are not durable playlist identities. Local and SAF playback remain available without Folder. Folder can hand supported resources to Media with Android intents and grants. No special runtime dependency on Infinifolder, Infiniscribe, or Infinikey is required.

## Planned and potential work

Spotify App Remote controls and metadata, OAuth-backed Web API search, and supported playlist management are implemented in a separate optional provider module. Configure and validate a Development Mode account on an Android device using the [Spotify workspace guide](spotify-companion.md). Features needing separate approval remain individually disabled.

The product direction includes richer palette and animation workflows, richer album-oriented organization beyond current alphabetical directory queues and file-selection grouping, per-track or automated effect recipes beyond the current manually saved named graph presets, playback ranges, and deterministic video export. Silence removal and any additional casting/output behavior need explicit design and implementation before being described as supported. The former app-owned field simulations remain outside the current app architecture. Reusable effects run through libinfinifx.

## Limitations and outstanding work

- “Universal” does not guarantee every codec, container, MIDI dialect, or device decoder. Format guides distinguish actual decoding from recognition and association.
- Playback, Cast/DLNA receiver behavior, platform codec availability, Android grants, and timing need real-device checks beyond compilation/JVM tests.
- The retained spectrum, oscilloscope, and VU views are app-owned presentation prototypes, not a general timeline editor or deterministic renderer. The FX editor provides per-stage ordering and descriptor-driven parameters, a manual 1.0× default audio input gain with optional Auto gain, and named recipes saved in InfiniMedia's private app storage. Tempo and transient response come from the existing libinfinisound analysis/metadata bridge and are estimates, not a musical beat-grid detector. FX rendering currently runs for audio artwork only; static images, video, animated image, and ANSI FX integration is deferred. Media does not supply a captured current-screen or wallpaper texture to leading filters.
- Layered playlist compositions, range editing, compositing workflows, and video export are not established as implemented features.
- InfiniMedia does not implement storage backends or replace Infinifolder as the suite's file-navigation app.

## Documentation audit

- Consistent: the README and architecture guide identify Media as an independent player with app-owned playback, queues, playlists, and presentation, using shared decode APIs.
- Current checkpoint (2026-12-08): the libinfinifx consumer and full InfiniMedia debug APK compile against library commit `a32a67e68410844165e9885e8a2f58147ec8460e`. No tests or separate GLSL syntax check were run for the heat-ripple visibility update; shader-driver and on-device visual acceptance remain outstanding. The PCM-driven spectrum, oscilloscope, and VU prototypes remain app-owned, and the removed shared simulation is not implemented.
- Unverified: codecs and some playback, Cast/DLNA, grant, and timing behavior still require device acceptance beyond JVM/build evidence.
- Reconciliation: format guides remain authoritative for actual codec support; the app does not claim every recognized media format decodes.
