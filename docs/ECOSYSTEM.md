# InfiniForge ecosystem

This file is generated from the authoritative [ecosystem manifest](https://github.com/infiniforge/.github/blob/main/ecosystem.json) (inventory checked 2026-12-04). Do not edit this copy; changes are synchronized from that repository through reviewable pull requests.

This is a suite-wide inventory snapshot. Each checkout’s build metadata, dependency pins and revision-specific API guides govern its available features; an older pinned library does not gain newer APIs from this reference.

InfiniForge is a set of independently buildable and released Android applications and reusable library repositories. Each app owns its application identity, UI, lifecycle, settings, user data, permissions, and standalone build. Libraries provide reusable APIs and do not make one application depend on another.

## Component inventory

The inventory contains 12 applications (9 with standalone builds and 3 planned placeholders), 17 shared libraries, and 1 canonical asset repository.

### Applications

#### [infinifolder](https://github.com/infiniforge/infinifolder)

**State:** active · **Build:** standalone app build · **Versions:** no published release verified; build declares `0.1.20`

**Purpose:** Android file manager and advanced storage companion. Owns the complete file manager UI, browser views, breadcrumbs, directory navigation, gestures, menus and artwork. The existing FolderBrowserController is hosted by floating windows and cross-app embedded sessions; InfiniSelect is the public gateway. Composes libinfinicore, libinfinistore and libinfinivault for local/SAF, remote, archive and filesystem-image storage. Provides grant-aware Android document/selection integration, non-UI JSON listings and caller-scoped shortcut collections. Storage permissions and credentials remain in Folder. Companion apps use libinfiniselect for selection and library-owned SAF fallback when Folder is absent. Archive navigation validates recognized archive filenames through the real parser even when compression signatures are unavailable. Pinned Vault fixes native archive initialization and optional 7z timestamps; RAR/Zstandard Android instrumentation execution remains pending. The existing directory relay accepts selected archive file URIs directly and preserves link/read-error metadata for non-UI clients. Store owns periodic remote keep-alives and bounded SFTP read reconnect/resume. Folder metadata selects category or folder artwork, with the canonical icon theme packaged by libinfiniui. Current source and validation are documented locally.

**Pinned source dependency closure:** [libinfinemesh](https://github.com/infiniforge/libinfinemesh), [libinfinibug](https://github.com/infiniforge/libinfinibug), [libinfinicanvas](https://github.com/infiniforge/libinfinicanvas), [libinfinicore](https://github.com/infiniforge/libinfinicore), [libinfinimeta](https://github.com/infiniforge/libinfinimeta), [libinfiniscribe](https://github.com/infiniforge/libinfiniscribe), [libinfiniselect](https://github.com/infiniforge/libinfiniselect), [libinfinisound](https://github.com/infiniforge/libinfinisound), [libinfinistore](https://github.com/infiniforge/libinfinistore), [libinfinistream](https://github.com/infiniforge/libinfinistream), [libinfiniui](https://github.com/infiniforge/libinfiniui), [libinfinivault](https://github.com/infiniforge/libinfinivault), [libinfinivideo](https://github.com/infiniforge/libinfinivideo)

**Exact dependency pins:** [dependencies.lock.json](https://github.com/infiniforge/infinifolder/blob/main/dependencies.lock.json)

**Optional/runtime integrations:** [infinimesh](https://github.com/infiniforge/infinimesh)

**Public API and architecture documentation:** [architecture.md](https://github.com/infiniforge/infinifolder/blob/main/docs/architecture.md), [libinfiniselect.md](https://github.com/infiniforge/infinifolder/blob/main/docs/libinfiniselect.md), [runtime-capabilities.md](https://github.com/infiniforge/infinifolder/blob/main/docs/runtime-capabilities.md), [directory-properties.md](https://github.com/infiniforge/infinifolder/blob/main/docs/directory-properties.md), [network-keepalive.md](https://github.com/infiniforge/infinifolder/blob/main/docs/network-keepalive.md), [launch-programs.md](https://github.com/infiniforge/infinifolder/blob/main/docs/launch-programs.md)

#### [infinimedia](https://github.com/infiniforge/infinimedia)

**State:** active · **Build:** standalone app build · **Versions:** no published release verified; build declares `0.1.2`

**Purpose:** Standalone Android audio, video, and image player. Owns playback UI and lifecycle, queues, playlists, player settings, casting, and media presentation. Reusable decoding and playback APIs belong to shared libraries. File workflows remain available without Infinifolder through libinfiniselect, which owns the SAF fallback.

**Pinned source dependency closure:** [libinfinibug](https://github.com/infiniforge/libinfinibug), [libinfinicanvas](https://github.com/infiniforge/libinfinicanvas), [libinfinicore](https://github.com/infiniforge/libinfinicore), [libinfinifx](https://github.com/infiniforge/libinfinifx), [libinfiniscribe](https://github.com/infiniforge/libinfiniscribe), [libinfiniselect](https://github.com/infiniforge/libinfiniselect), [libinfinisound](https://github.com/infiniforge/libinfinisound), [libinfinistream](https://github.com/infiniforge/libinfinistream), [libinfiniui](https://github.com/infiniforge/libinfiniui), [libinfinivideo](https://github.com/infiniforge/libinfinivideo)

**Exact dependency pins:** [dependencies.lock.json](https://github.com/infiniforge/infinimedia/blob/main/dependencies.lock.json)

**Optional/runtime integrations:** [infinifolder](https://github.com/infiniforge/infinifolder)

**Public API and architecture documentation:** [architecture.md](https://github.com/infiniforge/infinimedia/blob/main/docs/architecture.md), [storage.md](https://github.com/infiniforge/infinimedia/blob/main/docs/storage.md), [audio-formats.md](https://github.com/infiniforge/infinimedia/blob/main/docs/audio-formats.md), [video-formats.md](https://github.com/infiniforge/infinimedia/blob/main/docs/video-formats.md), [TODO.md](https://github.com/infiniforge/infinimedia/blob/main/docs/TODO.md)

#### [infiniscribe](https://github.com/infiniforge/infiniscribe)

**State:** active · **Build:** standalone app build · **Versions:** no published release verified; build declares `0.1.1`

**Purpose:** Standalone Android document viewer/editor and ebook reader; format coverage is incomplete. Owns document viewer and editing UI, navigation, and app state. Reusable document parsing and format backends belong to shared libraries. File workflows remain available without Infinifolder through libinfiniselect, which owns the SAF fallback.

**Pinned source dependency closure:** [libinfinibug](https://github.com/infiniforge/libinfinibug), [libinfinicanvas](https://github.com/infiniforge/libinfinicanvas), [libinfinicore](https://github.com/infiniforge/libinfinicore), [libinfiniscribe](https://github.com/infiniforge/libinfiniscribe), [libinfiniselect](https://github.com/infiniforge/libinfiniselect), [libinfinisound](https://github.com/infiniforge/libinfinisound), [libinfinistream](https://github.com/infiniforge/libinfinistream), [libinfiniui](https://github.com/infiniforge/libinfiniui)

**Exact dependency pins:** [dependencies.lock.json](https://github.com/infiniforge/infiniscribe/blob/main/dependencies.lock.json)

**Optional/runtime integrations:** [infinifolder](https://github.com/infiniforge/infinifolder)

**Public API and architecture documentation:** [architecture.md](https://github.com/infiniforge/infiniscribe/blob/main/docs/architecture.md), [storage.md](https://github.com/infiniforge/infiniscribe/blob/main/docs/storage.md), [text-and-document-formats.md](https://github.com/infiniforge/infiniscribe/blob/main/docs/text-and-document-formats.md), [document-and-ebook-readers.md](https://github.com/infiniforge/infiniscribe/blob/main/docs/document-and-ebook-readers.md)

#### [infinikey-ime](https://github.com/infiniforge/infinikey-ime)

**State:** active · **Build:** standalone app build · **Versions:** released `0.3.9`; build declares `0.3.9`; tag `v0.3.9`

**Purpose:** Independent Android keyboard input method. Owns its IME service, keyboard UI, layouts, themes, settings, user data and app-owned DocumentsProvider. Uses libinfiniselect for file open/save, directory browsing and URI grants; Folder is optional, with SAF fallback owned exclusively by the library. The basic picker module preserves Android API 24 support.

**Pinned source dependency closure:** [libinfinibug](https://github.com/infiniforge/libinfinibug), [libinfinicore](https://github.com/infiniforge/libinfinicore), [libinfiniselect](https://github.com/infiniforge/libinfiniselect), [libinfinistream](https://github.com/infiniforge/libinfinistream)

**Exact dependency pins:** [dependencies.lock.json](https://github.com/infiniforge/infinikey-ime/blob/main/dependencies.lock.json)

**Optional/runtime integrations:** [infinifolder](https://github.com/infiniforge/infinifolder)

**Public API and architecture documentation:** [ARCHITECTURE.md](https://github.com/infiniforge/infinikey-ime/blob/main/docs/ARCHITECTURE.md), [LAYOUT_DESCRIPTOR_SPEC.md](https://github.com/infiniforge/infinikey-ime/blob/main/docs/LAYOUT_DESCRIPTOR_SPEC.md), [THEMING_SPEC.md](https://github.com/infiniforge/infinikey-ime/blob/main/docs/THEMING_SPEC.md), [WYSIWYG_EDITOR_SPEC.md](https://github.com/infiniforge/infinikey-ime/blob/main/docs/WYSIWYG_EDITOR_SPEC.md)

#### [infinicanvas](https://github.com/infiniforge/infinicanvas)

**State:** active · **Build:** standalone app build · **Versions:** no published release verified; build declares `0.7.0`

**Purpose:** Standalone Android image editor. Owns image editing UI, selections, crop/scale, layers, indexed palettes, animation projects, undo/recovery and format-aware saving through pinned Canvas and InfiniSelect APIs. Format fidelity and device checks remain documented in the application; this inventory does not establish complete format coverage.

**Pinned source dependency closure:** [libinfinibug](https://github.com/infiniforge/libinfinibug), [libinfinicanvas](https://github.com/infiniforge/libinfinicanvas), [libinfinicore](https://github.com/infiniforge/libinfinicore), [libinfiniselect](https://github.com/infiniforge/libinfiniselect), [libinfinistream](https://github.com/infiniforge/libinfinistream)

**Exact dependency pins:** [dependencies.lock.json](https://github.com/infiniforge/infinicanvas/blob/main/dependencies.lock.json)

**Optional/runtime integrations:** None recorded

**Public API and architecture documentation:** [APPLICATION.md](https://github.com/infiniforge/infinicanvas/blob/main/docs/APPLICATION.md), [architecture.md](https://github.com/infiniforge/infinicanvas/blob/main/docs/architecture.md), [validation.md](https://github.com/infiniforge/infinicanvas/blob/main/docs/validation.md)

#### [infiniwave](https://github.com/infiniforge/infiniwave)

**State:** active · **Build:** standalone app build · **Versions:** no published release verified; build declares `0.4.1`

**Purpose:** Standalone Android multitrack audio editor and parameter-based sound-design workspace inspired by Audacity. Owns multitrack waveform editing, compact toolbars and navigable tool dialogs, selection deletion, anchored workspace pinch zoom across tracks, explicit single-track edit controls, chosen-channel split/recombine and mono mixing, continuous playback with live mute/solo, immutable projects and history, recovery, versioned JSON synthesis profiles and exports through libinfiniselect. Uses libinfinisound for portable decoding and PCM effects (polarity, peak/DC normalization, filters and gating), and libinfinisynth for synthesis. Infinifolder remains optional. Recording, plugin effects, spectral denoising, automation and complete Audacity parity remain planned.

**Pinned source dependency closure:** [libinfinibug](https://github.com/infiniforge/libinfinibug), [libinfinicore](https://github.com/infiniforge/libinfinicore), [libinfiniselect](https://github.com/infiniforge/libinfiniselect), [libinfinisound](https://github.com/infiniforge/libinfinisound), [libinfinistream](https://github.com/infiniforge/libinfinistream), [libinfinisynth](https://github.com/infiniforge/libinfinisynth)

**Exact dependency pins:** [dependencies.lock.json](https://github.com/infiniforge/infiniwave/blob/main/dependencies.lock.json)

**Optional/runtime integrations:** [infinifolder](https://github.com/infiniforge/infinifolder)

**Public API and architecture documentation:** [APPLICATION.md](https://github.com/infiniforge/infiniwave/blob/main/docs/APPLICATION.md), [architecture.md](https://github.com/infiniforge/infiniwave/blob/main/docs/architecture.md), [storage.md](https://github.com/infiniforge/infiniwave/blob/main/docs/storage.md), [profiles.md](https://github.com/infiniforge/infiniwave/blob/main/docs/profiles.md), [editing.md](https://github.com/infiniforge/infiniwave/blob/main/docs/editing.md), [validation.md](https://github.com/infiniforge/infiniwave/blob/main/docs/validation.md)

#### [infinitrack](https://github.com/infiniforge/infinitrack)

**State:** planned placeholder · **Build:** no build yet · **Versions:** no published release verified; not versioned yet

**Purpose:** Planned Android music tracker and digital audio workstation. Placeholder only; no application source or standalone build is present. Future sequencing and production workflows and session state belong here.

**Pinned source dependency closure:** None declared

**Exact dependency pins:** Use the component's Gradle/package metadata; no ecosystem source lock is declared.

**Optional/runtime integrations:** None recorded

**Public API and architecture documentation:** None published yet

#### [infinilaunch](https://github.com/infiniforge/infinilaunch)

**State:** active · **Build:** standalone app build · **Versions:** no published release verified; build declares `0.1.0`

**Purpose:** Android Home application with shared Programs directories and workspaces. Owns the Home entry point, workspace/widget layout and launch interactions. Uses InfiniFolder public provider contracts through InfiniSelect for Programs and dock directories; app and library builds remain independent. Wallpaper authoring and other unimplemented features remain planned as documented locally.

**Pinned source dependency closure:** [libinfinibug](https://github.com/infiniforge/libinfinibug), [libinfinicore](https://github.com/infiniforge/libinfinicore), [libinfiniselect](https://github.com/infiniforge/libinfiniselect), [libinfinistream](https://github.com/infiniforge/libinfinistream)

**Exact dependency pins:** [dependencies.lock.json](https://github.com/infiniforge/infinilaunch/blob/main/dependencies.lock.json)

**Optional/runtime integrations:** None recorded

**Public API and architecture documentation:** [APPLICATION.md](https://github.com/infiniforge/infinilaunch/blob/main/docs/APPLICATION.md), [architecture.md](https://github.com/infiniforge/infinilaunch/blob/main/docs/architecture.md), [programs.md](https://github.com/infiniforge/infinilaunch/blob/main/docs/programs.md), [home.md](https://github.com/infiniforge/infinilaunch/blob/main/docs/home.md)

#### [infiniplay](https://github.com/infiniforge/infiniplay)

**State:** active · **Build:** standalone app build · **Versions:** no published release verified; build declares `0.5.13`

**Purpose:** Standalone Android emulator frontend running Libretro cores inside the application. Owns the game library, controller layouts and USB input, session lifecycle, source imports, firmware launch gates and per-game saves. Compiled core bundle covers selected systems through the SNES era including Sega add-ons and Neo Geo, plus GBA, Neo Geo Pocket/Color, WonderSwan/Color and bundled N64/PlayStation/PSP/DS/3DS profiles. PSP core data ships with the app; 3DS requires decrypted content and GLES 3.2. gpSP and melonDS remain import-only alternatives. Emulation remains in independently pinned third-party cores. Main UI embeds InfiniSelect with Recents/Favorites/Open, hamburger setup, automatic system dispatch and immediate View/Share launch. Shared .iflink collections live under internal storage/infini/play; native working copies and saves stay private. Declares no broad storage permissions: listings and shared collection writes go through the InfiniSelect/Folder relay; absent Folder, local app-private link collections and normal Android file selection remain available. Stereo-capable Virtual Boy, Master System and NES sessions use libinfinifx for a flat-default output-mode slider, anaglyph/parallel/cross-eye/Cardboard conversion and tilt viewing; app-owned generated source adapters expose shutter signals. Per-game touch light-gun selection supports Master System Light Phaser, NES Zapper, Genesis Menacer/Justifier and SNES Super Scope/Justifier with tap/drag aiming and core cursors. Auto is the default for unset per-game selections, reusing bundled core ROM detection plus known SNES identifiers; unknown games use controllers and explicit overrides remain authoritative. Manual gun support and the Auto workflow are user-confirmed; individual game/region coverage is not exhaustive. Version 0.5.0 bundles 25 source-built cores, adding Jaguar cartridges (Virtual Jaguar), 3DO (Opera with open-source opera-boot), Saturn (Beetle Saturn; user-selected region BIOS files) and CHIP-8/Super-CHIP/XO-CHIP profiles (JAXE). New profiles remain awaiting real-game/device validation; further CHIP dialects are roadmap entries. Master System exposes per-game Yamaha YM2413 FM Auto/On/Off options through the bundled core, applied at next launch; generated FM-tone synthesis tests pass, with game/device audio acceptance pending. Imports the first playable archive member in stable filename order with CUE/M3U companions through InfiniSelect directory/entry APIs, normalizes supported single-session Nero NRG CDs to BIN/CUE, and retains encoded CD tracks for native WAV/Vorbis playback or Sound-owned positional PCM views. Folder owns archive cataloging/decompression behind InfiniSelect; Play opens only selected entries. InfiniSelect-negotiated seekable sources feed positional NRG readers; source media remains read-only and local emulator paths remain private. Debug sharing is available during loading, after errors and from the library/pause menu; bounded reports include disc layouts, firmware hashes, source-access progress, memory/disk data and persistent core messages. Saturn/PCE CD disable full-disc RAM caching, and private short aliases adapt legacy core path limits. Play bounds active streamed-audio decoders; no complete PCM transcode occurs during import. A shared data-first CD queue covers Sega CD, PCE CD, Saturn, PlayStation and 3DO: accurate layouts precede launch, pending audio emits explicit temporary silence with a track notice, and a generic theme-ready activity indicator reports reads/materialization. Relative cached aliases and bounded in-place repair preserve relocated media and saves. Supported imports include InfiniSelect-browsed archives, NRG, cdrdao TOC and CloneCD CCD/IMG/SUB. Numbered ISO/MP3 sets require explicit confirmation of an estimated layout. Sega CD, Saturn and PlayStation select matching regional BIOS requirements from bounded private-media inspection; unreadable formats use a remembered per-game choice. Independent CD audio uses data-first publication, background materialization and pending-track notices. These features are not blanket retail-game compatibility claims.

**Pinned source dependency closure:** [libinfinibug](https://github.com/infiniforge/libinfinibug), [libinfinicore](https://github.com/infiniforge/libinfinicore), [libinfinifx](https://github.com/infiniforge/libinfinifx), [libinfiniselect](https://github.com/infiniforge/libinfiniselect), [libinfinisound](https://github.com/infiniforge/libinfinisound), [libinfinistore](https://github.com/infiniforge/libinfinistore), [libinfinistream](https://github.com/infiniforge/libinfinistream), [libinfinivault](https://github.com/infiniforge/libinfinivault)

**Exact dependency pins:** [dependencies.lock.json](https://github.com/infiniforge/infiniplay/blob/main/dependencies.lock.json)

**Optional/runtime integrations:** [infinifolder](https://github.com/infiniforge/infinifolder)

**Public API and architecture documentation:** [APPLICATION.md](https://github.com/infiniforge/infiniplay/blob/main/docs/APPLICATION.md), [systems.md](https://github.com/infiniforge/infiniplay/blob/main/docs/systems.md), [architecture.md](https://github.com/infiniforge/infiniplay/blob/main/docs/architecture.md), [storage.md](https://github.com/infiniforge/infiniplay/blob/main/docs/storage.md), [validation.md](https://github.com/infiniforge/infiniplay/blob/main/docs/validation.md), [third-party.md](https://github.com/infiniforge/infiniplay/blob/main/docs/third-party.md), [browser.md](https://github.com/infiniforge/infiniplay/blob/main/docs/browser.md), [stereo.md](https://github.com/infiniforge/infiniplay/blob/main/docs/stereo.md), [lightguns.md](https://github.com/infiniforge/infiniplay/blob/main/docs/lightguns.md), [master-system-fm.md](https://github.com/infiniforge/infiniplay/blob/main/docs/master-system-fm.md), [media-import.md](https://github.com/infiniforge/infiniplay/blob/main/docs/media-import.md), [debugging.md](https://github.com/infiniforge/infiniplay/blob/main/docs/debugging.md), [cd-loading.md](https://github.com/infiniforge/infiniplay/blob/main/docs/cd-loading.md), [media-import.md](https://github.com/infiniforge/infiniplay/blob/main/docs/media-import.md), [media-regions.md](https://github.com/infiniforge/infiniplay/blob/main/docs/media-regions.md), [cd-loading.md](https://github.com/infiniforge/infiniplay/blob/main/docs/cd-loading.md)

#### [infinimesh](https://github.com/infiniforge/infinimesh)

**State:** active · **Build:** standalone app build · **Versions:** no published release verified; build declares `0.1.3`

**Purpose:** Standalone read-only Android 3D model and G-code viewer. Owns read-only model presentation, viewer controls, G-code playback clock, lifecycle and app preferences. Uses libinfiniselect for file selection, grant-aware reads and durable source resolution; shared mesh parsing and rendering belong to libinfinemesh. No editing, slicing or printer control.

**Pinned source dependency closure:** [libinfinemesh](https://github.com/infiniforge/libinfinemesh), [libinfinibug](https://github.com/infiniforge/libinfinibug), [libinfinicore](https://github.com/infiniforge/libinfinicore), [libinfiniselect](https://github.com/infiniforge/libinfiniselect), [libinfinistream](https://github.com/infiniforge/libinfinistream)

**Exact dependency pins:** [dependencies.lock.json](https://github.com/infiniforge/infinimesh/blob/main/dependencies.lock.json)

**Optional/runtime integrations:** [infinifolder](https://github.com/infiniforge/infinifolder)

**Public API and architecture documentation:** [APPLICATION.md](https://github.com/infiniforge/infinimesh/blob/main/docs/APPLICATION.md), [architecture.md](https://github.com/infiniforge/infinimesh/blob/main/docs/architecture.md)

#### [infiniskin](https://github.com/infiniforge/infiniskin)

**State:** planned placeholder · **Build:** no build yet · **Versions:** no published release verified; not versioned yet

**Purpose:** Planned Android application for creating, editing, and previewing InfiniForge themes. Theme authoring UI, previews, editable theme documents, and import/export workflows. Shared theme parsing, rendering, and consumer APIs remain in their owning libraries (currently libinfiniui). Canonical icon sources remain in infini-icon-theme. Documentation scaffold only; no source modules or build yet.

**Pinned source dependency closure:** None declared

**Exact dependency pins:** Use the component's Gradle/package metadata; no ecosystem source lock is declared.

**Optional/runtime integrations:** None recorded

**Public API and architecture documentation:** [README.md](https://github.com/infiniforge/infiniskin/blob/main/README.md), [architecture.md](https://github.com/infiniforge/infiniskin/blob/main/docs/architecture.md), [framework.md](https://github.com/infiniforge/infiniskin/blob/main/docs/framework.md)

#### [infinistep](https://github.com/infiniforge/infinistep)

**State:** planned placeholder · **Build:** no build yet · **Versions:** no published release verified; not versioned yet

**Purpose:** Gesture-invoked accessory interface with launchers and dock apps. Planned Window Maker / NeXTSTEP style interface shown while other applications run. Owns accessory interface and lifecycle; InfiniLaunch retains the Home role. Documentation scaffold only; gesture, window mechanism, permissions, dock capabilities and build remain undecided.

**Pinned source dependency closure:** None declared

**Exact dependency pins:** Use the component's Gradle/package metadata; no ecosystem source lock is declared.

**Optional/runtime integrations:** None recorded

**Public API and architecture documentation:** [README.md](https://github.com/infiniforge/infinistep/blob/main/README.md), [architecture.md](https://github.com/infiniforge/infinistep/blob/main/docs/architecture.md), [framework.md](https://github.com/infiniforge/infinistep/blob/main/docs/framework.md)

### Shared libraries

#### [libinfinicanvas](https://github.com/infiniforge/libinfinicanvas)

**State:** active · **Build:** standalone library build · **Versions:** no published release verified; build declares `0.1.0`

**Purpose:** Reusable image decoding, thumbnails, bitmap/frame adapters, and image animation. Owns image codec and decode APIs and image data adapters; host applications own viewer/editor UI and lifecycle. It depends on Stream and declared codec adapters, not on Infinifolder or other applications.

**Pinned source dependency closure:** [libinfinistream](https://github.com/infiniforge/libinfinistream)

**Exact dependency pins:** [dependencies.lock.json](https://github.com/infiniforge/libinfinicanvas/blob/main/dependencies.lock.json)

**Optional/runtime integrations:** None recorded

**Public API and architecture documentation:** [README.md](https://github.com/infiniforge/libinfinicanvas/blob/main/README.md), [CAPABILITIES.md](https://github.com/infiniforge/libinfinicanvas/blob/main/CAPABILITIES.md), [svg-palette-cycling.md](https://github.com/infiniforge/libinfinicanvas/blob/main/docs/svg-palette-cycling.md)

#### [libinfinicore](https://github.com/infiniforge/libinfinicore)

**State:** active · **Build:** standalone library build · **Versions:** no published release verified; build declares `0.1.1`

**Purpose:** Provider-neutral resource contracts and Android local/SAF support. Owns resource identities, capability/error types, stream and block adapters, guarded content replacement and recovery, disk cache, diagnostics, MIME identification, transfer coordination, and Android local/SAF adapters. It does not own remote clients, mounted filesystems, or app UI.

**Pinned source dependency closure:** [libinfinistream](https://github.com/infiniforge/libinfinistream)

**Exact dependency pins:** [dependencies.lock.json](https://github.com/infiniforge/libinfinicore/blob/main/dependencies.lock.json)

**Optional/runtime integrations:** None recorded

**Public API and architecture documentation:** [README.md](https://github.com/infiniforge/libinfinicore/blob/main/README.md)

#### [libinfinimeta](https://github.com/infiniforge/libinfinimeta)

**State:** active · **Build:** standalone library build · **Versions:** no published release verified; build declares `0.1.0`

**Purpose:** Identifies byte streams and extracts bounded, format-specific metadata through reusable registry and parser APIs. Owns bounded, format-specific identity/metadata parsers and ServiceLoader registrations through meta-core and system-specific modules. Consumes Stream contracts without Android/application UI; a header identification result does not imply emulation, decryption, extraction or container browsing.

**Pinned source dependency closure:** [libinfinistream](https://github.com/infiniforge/libinfinistream)

**Exact dependency pins:** [dependencies.lock.json](https://github.com/infiniforge/libinfinimeta/blob/main/dependencies.lock.json)

**Optional/runtime integrations:** None recorded

**Public API and architecture documentation:** [README.md](https://github.com/infiniforge/libinfinimeta/blob/main/README.md)

#### [libinfiniscribe](https://github.com/infiniforge/libinfiniscribe)

**State:** active · **Build:** standalone library build · **Versions:** no published release verified; build declares `0.1.0`

**Purpose:** Reusable document, text, ebook, and format-processing backends. Owns reusable parsers and format services. The Infiniscribe application owns document navigation, editing workflows, and viewer UI.

**Pinned source dependency closure:** [libinfinistream](https://github.com/infiniforge/libinfinistream)

**Exact dependency pins:** [dependencies.lock.json](https://github.com/infiniforge/libinfiniscribe/blob/main/dependencies.lock.json)

**Optional/runtime integrations:** None recorded

**Public API and architecture documentation:** [README.md](https://github.com/infiniforge/libinfiniscribe/blob/main/README.md), [CAPABILITIES.md](https://github.com/infiniforge/libinfiniscribe/blob/main/CAPABILITIES.md), [document-readers.md](https://github.com/infiniforge/libinfiniscribe/blob/main/docs/document-readers.md), [dos-text.md](https://github.com/infiniforge/libinfiniscribe/blob/main/docs/dos-text.md)

#### [libinfiniselect](https://github.com/infiniforge/libinfiniselect)

**State:** active · **Build:** standalone library build · **Versions:** no published release verified; build declares `0.2.7`

**Purpose:** Reusable Android file open/save selection and resource-resolution client APIs. Owns application-facing file open/save, directory selection, document access and URI grant handling. Prefers InfiniFolder whenever installed; Android SAF is a library-owned fallback only when Folder is absent. Installed-Folder failures surface retry/cancel instead of silently changing providers. The API-24 select-android module provides selection, Save As and unsaved-change dialogs; the optional API-26 select-storage module composes guarded replacement/recovery through libinfinicore. EmbeddedFileBrowser is a SurfaceControlViewHost gateway to the complete Folder-owned browser; it implements no file views, breadcrumbs or directory navigation. Also provides .iflink serialization, scoped shortcut collections and paged JSON directory listing requests. Folder owns advanced storage and the entire browser. Container traversal and entry reads use the existing listing/resolution APIs; clients do not parse/decompress outer archives. Optional link/read-error fields retain storage safety metadata.

**Pinned source dependency closure:** [libinfinicore](https://github.com/infiniforge/libinfinicore), [libinfinistream](https://github.com/infiniforge/libinfinistream)

**Exact dependency pins:** [dependencies.lock.json](https://github.com/infiniforge/libinfiniselect/blob/main/dependencies.lock.json)

**Optional/runtime integrations:** [infinifolder](https://github.com/infiniforge/infinifolder)

**Public API and architecture documentation:** [README.md](https://github.com/infiniforge/libinfiniselect/blob/main/README.md), [embedded-browser.md](https://github.com/infiniforge/libinfiniselect/blob/main/docs/embedded-browser.md), [relay-storage.md](https://github.com/infiniforge/libinfiniselect/blob/main/docs/relay-storage.md), [TODO.md](https://github.com/infiniforge/libinfiniselect/blob/main/docs/TODO.md)

#### [libinfinisound](https://github.com/infiniforge/libinfinisound)

**State:** active · **Build:** standalone library build · **Versions:** no published release verified; build declares `0.2.1`

**Purpose:** Reusable audio parsing, decoding, synthesis, metadata, playlists, and signal processing. Owns shared audio processing and PCM APIs, portable decoders and synthesis, Android media adapters, and audio capability discovery. Consuming applications own playback UI, queues, and app state. Portable PcmEffects exposes immutable selection polarity/normalization, low/high-pass and notch filtering, and linked noise gating; hosts own editing/history/selection UI. CdAudio prepares installed-decoder inputs as bounded 44.1 kHz stereo 16-bit PCM WAVE with CD-sector padding and random header writes; consumers own descriptors, publication and whole-media budgets. CdAudio.open exposes sector-padded positional CD PCM with decoder seeking and measured/cached exact lengths when necessary; nativeFileType identifies native CD-compatible WAVE/Vorbis. Android AudioPcmDescriptor projects caller-owned PCM as a read-only seekable file descriptor. Apps own sessions and cache lifetime; source selection remains in InfiniSelect. CdAudio.waveHeader supplies validated canonical headers for exact sector-padded timelines without decoding samples.

**Pinned source dependency closure:** [libinfinistream](https://github.com/infiniforge/libinfinistream)

**Exact dependency pins:** [dependencies.lock.json](https://github.com/infiniforge/libinfinisound/blob/main/dependencies.lock.json)

**Optional/runtime integrations:** None recorded

**Public API and architecture documentation:** [README.md](https://github.com/infiniforge/libinfinisound/blob/main/README.md), [CAPABILITIES.md](https://github.com/infiniforge/libinfinisound/blob/main/CAPABILITIES.md), [architecture.md](https://github.com/infiniforge/libinfinisound/blob/main/docs/architecture.md), [third-party.md](https://github.com/infiniforge/libinfinisound/blob/main/docs/third-party.md), [pcm-effects.md](https://github.com/infiniforge/libinfinisound/blob/main/docs/pcm-effects.md)

#### [libinfinistore](https://github.com/infiniforge/libinfinistore)

**State:** active · **Build:** standalone library build · **Versions:** no published release verified; build declares `0.1.1`

**Purpose:** Storage providers and remote/backend resource access. Owns local/remote storage backend implementations and provider integration, including network clients and storage protocol adapters. Shared resource primitives belong to libinfinicore; archive and filesystem-image handling belongs to libinfinivault. Owns bounded SFTP read reconnect/resume and process-owned SSH, idle FTP/FTPS, SMB and WebDAV keep-alive adapters. Protocol signals never replay user writes; stream, server and Android lifecycle limits are documented in the library.

**Pinned source dependency closure:** [libinfinicore](https://github.com/infiniforge/libinfinicore), [libinfinistream](https://github.com/infiniforge/libinfinistream)

**Exact dependency pins:** [dependencies.lock.json](https://github.com/infiniforge/libinfinistore/blob/main/dependencies.lock.json)

**Optional/runtime integrations:** None recorded

**Public API and architecture documentation:** [README.md](https://github.com/infiniforge/libinfinistore/blob/main/README.md), [CAPABILITIES.md](https://github.com/infiniforge/libinfinistore/blob/main/CAPABILITIES.md), [dependencies.md](https://github.com/infiniforge/libinfinistore/blob/main/docs/dependencies.md), [connection-keepalive.md](https://github.com/infiniforge/libinfinistore/blob/main/docs/connection-keepalive.md), [sftp-recovery.md](https://github.com/infiniforge/libinfinistore/blob/main/docs/sftp-recovery.md)

#### [libinfinistream](https://github.com/infiniforge/libinfinistream)

**State:** active · **Build:** standalone library build · **Versions:** no published release verified; build declares `0.1.0`

**Purpose:** Portable byte-stream, positional I/O, resource, metadata, and processing contracts. Owns JVM stream and processor APIs, capability and format discovery contracts, bounded probing, and processing negotiation/execution. Domain libraries provide actual handlers; it does not provide Android application UI.

**Pinned source dependency closure:** None declared

**Exact dependency pins:** [dependencies.lock.json](https://github.com/infiniforge/libinfinistream/blob/main/dependencies.lock.json)

**Optional/runtime integrations:** None recorded

**Public API and architecture documentation:** [README.md](https://github.com/infiniforge/libinfinistream/blob/main/README.md), [CAPABILITIES.md](https://github.com/infiniforge/libinfinistream/blob/main/CAPABILITIES.md)

#### [libinfiniui](https://github.com/infiniforge/libinfiniui)

**State:** active · **Build:** standalone library build · **Versions:** no published release verified; build declares `0.1.0`

**Purpose:** Shared Android viewer UI, themes, source adaptation, and common dialogs. Owns common UI and viewer dispatch, shared image viewer composition, theme/icon handling, external-editor handoff, diagnostics, and cache/recovery dialogs. Application screens and decoding implementations remain in their owners.

**Pinned source dependency closure:** [libinfinibug](https://github.com/infiniforge/libinfinibug), [libinfinicanvas](https://github.com/infiniforge/libinfinicanvas), [libinfinicore](https://github.com/infiniforge/libinfinicore), [libinfiniscribe](https://github.com/infiniforge/libinfiniscribe), [libinfiniselect](https://github.com/infiniforge/libinfiniselect), [libinfinistream](https://github.com/infiniforge/libinfinistream)

**Exact dependency pins:** [dependencies.lock.json](https://github.com/infiniforge/libinfiniui/blob/main/dependencies.lock.json)

**Optional/runtime integrations:** [infini-icon-theme](https://github.com/infiniforge/infini-icon-theme)

**Public API and architecture documentation:** [README.md](https://github.com/infiniforge/libinfiniui/blob/main/README.md)

#### [libinfinivault](https://github.com/infiniforge/libinfinivault)

**State:** active · **Build:** standalone library build · **Versions:** no published release verified; build declares `0.1.0`

**Purpose:** Archive and filesystem-image readers, writers, and mounted resource providers. Owns container parsing and writes, nested image filesystems, archive entry sources, compression, mutation batches, and native filesystem integration. It consumes storage/stream APIs and does not own the host app's cache policy or UI. Portable disc-core owns bounded single-session Nero NRG inspection/normalization with caller-owned positional Source input, cdrdao TOC normalization and CloneCD CCD/IMG/SUB layout preparation. Source-preservation and unsupported subchannel behavior remain explicit. Android archive import APIs catalog without expanding every native payload and enforce selected-entry extraction byte budgets; host cache/selection policy stays outside the library.

**Pinned source dependency closure:** [libinfinicore](https://github.com/infiniforge/libinfinicore), [libinfinisound](https://github.com/infiniforge/libinfinisound), [libinfinistore](https://github.com/infiniforge/libinfinistore), [libinfinistream](https://github.com/infiniforge/libinfinistream)

**Exact dependency pins:** [dependencies.lock.json](https://github.com/infiniforge/libinfinivault/blob/main/dependencies.lock.json)

**Optional/runtime integrations:** None recorded

**Public API and architecture documentation:** [README.md](https://github.com/infiniforge/libinfinivault/blob/main/README.md), [CAPABILITIES.md](https://github.com/infiniforge/libinfinivault/blob/main/CAPABILITIES.md), [dependencies.md](https://github.com/infiniforge/libinfinivault/blob/main/docs/dependencies.md)

#### [libinfinivideo](https://github.com/infiniforge/libinfinivideo)

**State:** active · **Build:** standalone library build · **Versions:** no published release verified; build declares `0.1.0`

**Purpose:** Reusable video playback contracts and Android/libVLC backend. Owns backend-neutral video controls/events and Android playback backend, native player integration, surfaces, playback events, and audio focus. Consuming applications own controls, navigation, lifecycle decisions, and source leases.

**Pinned source dependency closure:** [libinfinistream](https://github.com/infiniforge/libinfinistream)

**Exact dependency pins:** [dependencies.lock.json](https://github.com/infiniforge/libinfinivideo/blob/main/dependencies.lock.json)

**Optional/runtime integrations:** None recorded

**Public API and architecture documentation:** [README.md](https://github.com/infiniforge/libinfinivideo/blob/main/README.md), [CAPABILITIES.md](https://github.com/infiniforge/libinfinivideo/blob/main/CAPABILITIES.md), [libvlc.md](https://github.com/infiniforge/libinfinivideo/blob/main/docs/libvlc.md)

#### [libinfinemesh](https://github.com/infiniforge/libinfinemesh)

**State:** active · **Build:** standalone library build · **Versions:** no published release verified; build declares `0.2.1`

**Purpose:** Reusable read-only model geometry, STL decoding, G-code simulation and Android 3D rendering. Owns portable geometry and normals, decoder registry, STL and tolerant G-code parsing, timed toolpaths, reusable GLES viewer surface and bounded transparent mesh/toolpath thumbnails through libinfinistream capabilities. Applications own URI access, lifecycle, playback clocks and settings. Texture support and other formats are planned.

**Pinned source dependency closure:** [libinfinistream](https://github.com/infiniforge/libinfinistream)

**Exact dependency pins:** [dependencies.lock.json](https://github.com/infiniforge/libinfinemesh/blob/main/dependencies.lock.json)

**Optional/runtime integrations:** None recorded

**Public API and architecture documentation:** [API.md](https://github.com/infiniforge/libinfinemesh/blob/main/docs/API.md)

#### [libinfinisynth](https://github.com/infiniforge/libinfinisynth)

**State:** active · **Build:** standalone library build · **Versions:** no published release verified; build declares `0.1.0`

**Purpose:** Reusable offline sound generation, FM synthesis, SF2 sample extraction and native sound-chip rendering. Owns immutable float PCM, DAHDSR envelopes, 1–8-operator FM matrices, sample pitch/loop rendering, bounded mono/stereo 16/24-bit SF2 sample pools, Nuked-OPL3, chips m6581 SID 6581 and dual SAA1099 CMS cores with patch/register APIs. Hosts own storage, audio devices, mixing/editing, project/profile persistence and sequencing. No instrument bank is bundled.

**Pinned source dependency closure:** None declared

**Exact dependency pins:** Use the component's Gradle/package metadata; no ecosystem source lock is declared.

**Optional/runtime integrations:** None recorded

**Public API and architecture documentation:** [API.md](https://github.com/infiniforge/libinfinisynth/blob/main/docs/API.md), [THIRD_PARTY.md](https://github.com/infiniforge/libinfinisynth/blob/main/docs/THIRD_PARTY.md)

#### [libinfinibrain](https://github.com/infiniforge/libinfinibrain)

**State:** planned placeholder · **Build:** no build yet · **Versions:** no published release verified; not versioned yet

**Purpose:** Reusable AI integration for InfiniForge applications. Provider-neutral AI requests, responses, capability reporting, cancellation, and adapters for explicitly configured AI backends. Speech recognition and speech synthesis belong in libinfinigab; application UI and workflows stay in the host app. Documentation scaffold only; no source modules or build yet.

**Pinned source dependency closure:** None declared

**Exact dependency pins:** Use the component's Gradle/package metadata; no ecosystem source lock is declared.

**Optional/runtime integrations:** None recorded

**Public API and architecture documentation:** [README.md](https://github.com/infiniforge/libinfinibrain/blob/main/README.md), [architecture.md](https://github.com/infiniforge/libinfinibrain/blob/main/docs/architecture.md), [framework.md](https://github.com/infiniforge/libinfinibrain/blob/main/docs/framework.md)

#### [libinfinigab](https://github.com/infiniforge/libinfinigab)

**State:** planned placeholder · **Build:** no build yet · **Versions:** no published release verified; not versioned yet

**Purpose:** Reusable speech-to-text and text-to-speech integration for InfiniForge applications. Speech recognition/transcription and speech synthesis contracts, engine adapters, capability reporting, cancellation, and audio handoff. General AI provider integration belongs in libinfinibrain; app permissions, controls, and user-facing speech workflows stay in the host app. Documentation scaffold only; no source modules or build yet.

**Pinned source dependency closure:** None declared

**Exact dependency pins:** Use the component's Gradle/package metadata; no ecosystem source lock is declared.

**Optional/runtime integrations:** None recorded

**Public API and architecture documentation:** [README.md](https://github.com/infiniforge/libinfinigab/blob/main/README.md), [architecture.md](https://github.com/infiniforge/libinfinigab/blob/main/docs/architecture.md), [framework.md](https://github.com/infiniforge/libinfinigab/blob/main/docs/framework.md)

#### [libinfinifx](https://github.com/infiniforge/libinfinifx)

**State:** active · **Build:** standalone library build · **Versions:** no published release verified; build declares `0.1.0`

**Purpose:** Reusable Android GLES image effects, simulations, and texture compositing. Owns a standalone GLES 3.0 graph/effect API, pooled RGBA8 render targets, versioned preset JSON, compositing, and per-node visual effect state. Built-ins include pass-through, CRT/LCD, album-art rotozoom, kaleidoscope, analytic water refraction, heat ripple, fire generation, and alpha/add blending. Host applications own input/output textures, EGL lifecycle, media clocks, audio analysis, file formats, display layout, and UI. Effects do not share mutable simulation fields. The Infinimedia host adapter is app-owned; the library has no application source dependency or published artifact. Stereo APIs accept separate eyes, packed parallel/cross-eye pairs and anaglyph sources, with flat, stereo, Cardboard and tilt outputs. InfiniPlay is an existing stereo host; sensor registration and screen/input layout remain host-owned.

**Pinned source dependency closure:** None declared

**Exact dependency pins:** Use the component's Gradle/package metadata; no ecosystem source lock is declared.

**Optional/runtime integrations:** [infinimedia](https://github.com/infiniforge/infinimedia)

**Public API and architecture documentation:** [README.md](https://github.com/infiniforge/libinfinifx/blob/main/README.md), [api.md](https://github.com/infiniforge/libinfinifx/blob/main/docs/api.md), [architecture.md](https://github.com/infiniforge/libinfinifx/blob/main/docs/architecture.md), [effects.md](https://github.com/infiniforge/libinfinifx/blob/main/docs/effects.md), [integration.md](https://github.com/infiniforge/libinfinifx/blob/main/docs/integration.md)

#### [libinfinibug](https://github.com/infiniforge/libinfinibug)

**State:** active · **Build:** standalone library build · **Versions:** no published release verified; build declares `0.1.0`

**Purpose:** Shared debug screenshot, diagnostic log and directory export actions. Owns debug-only buttons, long-press directory selection, report notes, attachment choices, own-window capture, bounded diagnostics, directory export and ZIP sharing. Uses libinfiniselect for storage. No GitHub authorization or automatic submission. Applications supply domain-specific diagnostic sources. Release builds retain a no-op API.

**Pinned source dependency closure:** [libinfiniselect](https://github.com/infiniforge/libinfiniselect), [libinfinicore](https://github.com/infiniforge/libinfinicore), [libinfinistream](https://github.com/infiniforge/libinfinistream)

**Exact dependency pins:** [dependencies.lock.json](https://github.com/infiniforge/libinfinibug/blob/main/dependencies.lock.json)

**Optional/runtime integrations:** None recorded

**Public API and architecture documentation:** [README.md](https://github.com/infiniforge/libinfinibug/blob/main/README.md), [integration.md](https://github.com/infiniforge/libinfinibug/blob/main/docs/integration.md), [architecture.md](https://github.com/infiniforge/libinfinibug/blob/main/docs/architecture.md), [validation.md](https://github.com/infiniforge/libinfinibug/blob/main/docs/validation.md)

### Canonical assets

#### [infini-icon-theme](https://github.com/infiniforge/infini-icon-theme)

**State:** active · **Build:** documented asset build · **Versions:** no published release verified

**Purpose:** Canonical vector artwork and deterministic build tools for the InfiniFolder default icon theme. Owns icon-theme source artwork and its importable export. libinfiniui pins and packages the canonical theme; applications should not maintain independent copies of the theme source.

**Pinned source dependency closure:** None declared

**Exact dependency pins:** Use the component's Gradle/package metadata; no ecosystem source lock is declared.

**Optional/runtime integrations:** None recorded

**Public API and architecture documentation:** [README.md](https://github.com/infiniforge/infini-icon-theme/blob/main/README.md)

Exact dependency commits and package versions remain authoritative in each repository's Gradle/package metadata, source lock, or submodule gitlink. Dependency lists above identify ecosystem components in the locked source closure and can include transitive libraries. Optional integrations are runtime relationships, not build dependencies.

## Responsibility boundaries and resource flow

- **Applications** own their installable entry points and app-specific UI, state, data, and permissions. Infinifolder is the file manager and advanced storage companion, but it is optional. Infinimedia owns playback and playlists; Infiniscribe owns document viewing/editing; Infinikey owns its IME and its private layouts/themes. Canvas, Wave, Track, Launch, and Play are planned placeholders.
- **Libraries** own reusable public APIs. libinfinicore supplies provider-neutral resource contracts and Android local/SAF support; libinfinistore owns storage backends; libinfinivault owns archive/filesystem-image handling; libinfiniselect owns file selection and resource-resolution client APIs; libinfinistream owns stream/resource/processor contracts. Format, metadata, media, and shared UI responsibilities are assigned in the component inventory above.
- Apps must consume reusable functionality through the library's public API. They must not import another app's classes, database, private files, build output, or Gradle project. Each app must build from its own checkout and declared/pinned libraries.
- Cross-app operations use documented Android contracts: SAF/DocumentsProvider, Android intents, content URIs, and URI permission grants. Missing companion apps and denied permissions require a local/SAF or explicit error path.

### Authoritative resource identity and current access

A resource's authoritative URI/reference records its persistent identity and location. It can identify a local/SAF item, remote object, archive member, or filesystem-image resource. A resolved content URI is the current Android access handle, often accompanied by a time-limited grant. Keep these values distinct: persist the authoritative reference when supplied, pass access URIs only with valid grants, and do not treat a temporary relay as a durable identity. Relative references are resolved against their authoritative parent through libinfiniselect's existing APIs; apps must not independently parse private backend URI formats.

Infinifolder's DocumentsProvider exposes opaque document IDs through Android SAF. Its libinfiniselect relay currently expires after 24 hours. Android SAF document URIs can themselves be both identity and access URI when the provider defines them as canonical; preserve only grants Android actually issued. Infinikey's DocumentsProvider serves Infinikey-owned data and is separate from Infinifolder storage.

## Implemented interoperability contracts

The protocol versions below describe the current codebase. `null` means no InfiniForge protocol version field or negotiation mechanism was found; library version equality is not a substitute for protocol compatibility.

### Android Storage Access Framework (SAF)

**ID:** `android-saf` · **Protocol version:** `null` (platform-defined; no InfiniForge protocol version or negotiation is implemented) · **Implemented by:** [infinifolder](https://github.com/infiniforge/infinifolder), [infinikey-ime](https://github.com/infiniforge/infinikey-ime), [libinfiniselect](https://github.com/infiniforge/libinfiniselect), [infinimesh](https://github.com/infiniforge/infinimesh), [infiniwave](https://github.com/infiniforge/infiniwave)

- **Resource identity:** A provider's document or tree content URI is opaque. Preserve the URI and Android grants; do not decode document IDs or assume they are filesystem paths.
- **Request:** Applications use libinfiniselect public APIs for open/save, directory selection, document access and URI grants. Only the library launches SAF client intents. App-owned DocumentsProvider implementations continue publishing the standard Android contract; Folder provider-root authorization also delegates to the library.
- **Response:** The selected provider returns document/tree URIs and only the permissions it grants. Operations include root/document listing, metadata queries, document reads, and provider-supported writes.
- **Errors:** Android provider and permission failures are surfaced through framework exceptions/results. Lack of a provider or denied grants must be handled by the caller.
- **Compatibility:** This is the Android platform contract. Infinifolder exposes com.infinifolder.documents; Infinikey exposes its own provider for Infinikey-owned layout/theme data. Those providers do not share storage or private data.
- **Fallback:** libinfiniselect uses Android SAF only when the optional InfiniFolder app is absent. Installed-Folder failures remain explicit errors with retry/cancel.
- **Negotiation:** No InfiniForge-specific version negotiation exists. Check provider availability and actual grants/capabilities at operation time.

### libinfiniselect open/save Activity contract

**ID:** `infini-select-intents` · **Protocol version:** `null` (unversioned; no compatibility handshake is implemented) · **Implemented by:** [libinfiniselect](https://github.com/infiniforge/libinfiniselect), [infinifolder](https://github.com/infiniforge/infinifolder), [infiniwave](https://github.com/infiniforge/infiniwave)

- **Resource identity:** A result can carry a current grantable content URI and a separate authoritative URI. Persist the authoritative URI when it is supplied; a Folder relay is a temporary access handle.
- **Request:** FileSelectionContract defines ACTION_SELECT and ACTION_SAVE plus request extras for client identity, MIME/extensions, multiplicity, initial directory, and save options. Requests are sent to the optional Infinifolder selector when present.
- **Response:** Activity results include selected content URI(s), names/MIME/size, and authoritative reference(s) in separate fields. RESULT_SELECTED is 1, RESULT_CANCELLED is 0, and RESULT_FALLBACK is -1; grants are carried by Android flags/ClipData only for access URIs. Multi-item selection can return a generated JSPF document and per-item references.
- **Errors:** Cancellation is distinct from fallback. Fallback results may include EXTRA_FALLBACK_TO_SOURCES and EXTRA_FAILURE_MESSAGE. Source resolution APIs return null when callers choose nullable methods, or throw SourceResolutionException with provider details from strict methods.
- **Compatibility:** The constants and request/result model live in libinfiniselect's FileSelectionContract. No explicit protocol version or range is present. Exact library revisions in consumers' source locks do not by themselves determine runtime interoperability.
- **Fallback:** Only when the optional InfiniFolder selector is absent, libinfiniselect offers Android SAF. Save As uses its ACTION_CREATE_DOCUMENT fallback internally. Applications do not launch fallback intents themselves.
- **Negotiation:** None. Consumers use the library for availability checks, URI grant handling and fallback routing.

### Infinifolder resource-resolution ContentProvider calls

**ID:** `folder-resource-resolution` · **Protocol version:** `null` (unversioned; no compatibility handshake is implemented) · **Implemented by:** [infinifolder](https://github.com/infiniforge/infinifolder), [libinfiniselect](https://github.com/infiniforge/libinfiniselect), [infiniwave](https://github.com/infiniforge/infiniwave)

- **Resource identity:** Requests use authoritative source URIs, which may identify local, SAF, remote, archive-member, or filesystem-image resources. Document IDs are opaque. Returned content URIs are access handles and may be short-lived.
- **Request:** libinfiniselect calls ContentResolver.call on com.infinifolder.selection. Methods include RESOLVE_SOURCE, RESOLVE_RELATIVE_ARCHIVE, DESCRIBE_ARCHIVE, and CANONICALIZE_SOURCE. Requests use the STORAGE_* Bundle keys in FileSelectionContract; relative archive resolution takes an authoritative base URI and relative path.
- **Response:** RESOLVE_SOURCE returns a read-granted content URI plus authoritative URI and optional display name, MIME type, and size. Relative resolution returns an authoritative URI. Describe returns metadata. Canonicalize returns an authoritative URI.
- **Errors:** Missing/invalid locations and unsupported operations surface as provider exceptions or unavailable results; strict library calls preserve provider failure details. Callers must not downgrade a permission failure to unrestricted filesystem access.
- **Compatibility:** The method and Bundle constants are defined in libinfiniselect and implemented by Infinifolder. There is no version field, negotiation, or separately declared protocol compatibility range. Library SemVer alone is not a runtime protocol version.
- **Fallback:** libinfiniselect resolves ordinary hierarchical and SAF references locally where supported and uses SAF/local source selection when Folder is absent. Archive traversal and advanced remote/container access require the installed Folder provider; if unavailable, report the provider error and retain the authoritative reference.
- **Negotiation:** None for source resolution. Installed-Folder failures remain explicit. Relative filenames preserve literal punctuation; clients do not parse backend URI syntax. Versioned listing/browser/Programs contracts are recorded separately.

### Android Intent and content-URI handoff

**ID:** `android-uri-handoff` · **Protocol version:** `null` (platform-defined; no InfiniForge protocol version or negotiation is implemented) · **Implemented by:** [infinifolder](https://github.com/infiniforge/infinifolder), [infinimedia](https://github.com/infiniforge/infinimedia), [infiniscribe](https://github.com/infiniforge/infiniscribe), [libinfiniui](https://github.com/infiniforge/libinfiniui), [libinfiniselect](https://github.com/infiniforge/libinfiniselect), [infinimesh](https://github.com/infiniforge/infinimesh), [infiniwave](https://github.com/infiniforge/infiniwave), [infinicanvas](https://github.com/infiniforge/infinicanvas), [infiniplay](https://github.com/infiniforge/infiniplay), [infinilaunch](https://github.com/infiniforge/infinilaunch), [infinikey-ime](https://github.com/infiniforge/infinikey-ime)

- **Resource identity:** The content URI in data, EXTRA_STREAM, or ClipData identifies the current Android access path and is usable only with the attached URI grant. Where a separate authoritative URI is available, keep that for later reopening.
- **Request:** Applications use Android ACTION_VIEW/send-style intents, MIME types, data/EXTRA_STREAM, ClipData, and read/write/persistable grant flags as appropriate to the operation.
- **Response:** The receiving app opens the granted URI under its own UID and owns its own UI/state. The sender may provide display metadata and an authoritative reference using documented library extras.
- **Errors:** A missing handler, revoked grant, or denied permission must be handled in the sending/receiving app. No app may read another app's private files or assume a URI grant exists.
- **Compatibility:** Standard Android intent and content-provider behavior, with optional InfiniForge extras documented by libinfiniselect. No suite-wide version negotiation is implemented.
- **Fallback:** Keep an in-app local/SAF path when an optional companion app is missing; report access failure instead of treating a URI string as a file path.
- **Negotiation:** None beyond Android package/intent/provider discovery and runtime permission checks.

### Folder paged directory and container listing

**ID:** `folder-directory-listing` · **Protocol version:** `1` · **Implemented by:** [infinifolder](https://github.com/infiniforge/infinifolder), [libinfiniselect](https://github.com/infiniforge/libinfiniselect), [infinimedia](https://github.com/infiniforge/infinimedia), [infiniplay](https://github.com/infiniforge/infiniplay)

- **Resource identity:** Authoritative directory URI and opaque returned entry/file URIs; archive construction belongs to Folder.
- **Request:** FolderStorage.list calls LIST_DIRECTORY on com.infinifolder.selection with directory identity and offset.
- **Response:** Version-1 Bundle with JSON entries, next offset, loading and optional notice. Entries keep browse uri separate from optional fileUri and retain link/read-error metadata.
- **Errors:** Reject unsupported versions, denied grants, invalid paths and unavailable provider operations; preserve the source identity and show the failure.
- **Compatibility:** The response version must equal 1; clients retry loading replies with a bound and retain opaque entry identities.
- **Fallback:** Advanced directory/container listing requires Folder; a missing/failed provider is not an app-owned archive reader.
- **Negotiation:** Exact version checks where specified; no SemVer-based runtime negotiation.

### Complete Folder browser surface

**ID:** `folder-embedded-browser` · **Protocol version:** `1` · **Implemented by:** [infinifolder](https://github.com/infiniforge/infinifolder), [libinfiniselect](https://github.com/infiniforge/libinfiniselect), [infinilaunch](https://github.com/infiniforge/infinilaunch), [infiniplay](https://github.com/infiniforge/infiniplay)

- **Resource identity:** Opaque per-host session plus authoritative current directory; no client file-list implementation.
- **Request:** EmbeddedBrowserProtocol on API 30+: create/configure/open/resize/back/refresh/close with host token, lifetime, receiver and session identity.
- **Response:** Version-1 surface/session replies and navigation/error events from the Folder-owned browser.
- **Errors:** Reject unsupported versions, denied grants, invalid paths and unavailable provider operations; preserve the source identity and show the failure.
- **Compatibility:** Exact protocol version 1. Visibility/lifetime follows the host; stopped sessions close and reconnect when shown. Programs workspace preview is a separate v2 operation.
- **Fallback:** InfiniSelect may offer its ordinary selector if embedding is unavailable; installed-Folder errors are visible and do not launch SAF.
- **Negotiation:** Exact version checks where specified; no SemVer-based runtime negotiation.

### Launch Programs, dock and workspace operations

**ID:** `folder-programs` · **Protocol version:** `2` · **Implemented by:** [infinifolder](https://github.com/infiniforge/infinifolder), [infinilaunch](https://github.com/infiniforge/infinilaunch)

- **Resource identity:** Real shared directories, .iflink resources and apps://package identities; Folder owns access and authorization.
- **Request:** Caller-checked Launch Programs operations through com.infinifolder.selection, carrying version 2 and operation-specific Bundle fields.
- **Response:** Version-2 results for Programs synchronization, dock/workspace configuration, previews and launch actions.
- **Errors:** Reject unsupported versions, denied grants, invalid paths and unavailable provider operations; preserve the source identity and show the failure.
- **Compatibility:** Client, broker and provider gates require version 2. Workspace layout/checkpoint JSON versions are separate formats.
- **Fallback:** Launch reports a capability unavailable or update-needed state; it does not construct another file browser or application catalog.
- **Negotiation:** Exact version checks where specified; no SemVer-based runtime negotiation.

### Interoperable .iflink documents

**ID:** `infini-file-shortcut` · **Protocol version:** `1` · **Implemented by:** [infinifolder](https://github.com/infiniforge/infinifolder), [libinfiniselect](https://github.com/infiniforge/libinfiniselect), [infinilaunch](https://github.com/infiniforge/infinilaunch), [infiniplay](https://github.com/infiniforge/infiniplay)

- **Resource identity:** Direct targetUri; Android applications use apps://package/<package>.
- **Request:** FileShortcut encodes version 1, direct targetUri, displayNameOverride, targetMimeType, targetIsDirectory, creation time and optional infiniPlaySystem.
- **Response:** Decoded durable target and display metadata; target access resolves through InfiniSelect.
- **Errors:** Reject unsupported versions, denied grants, invalid paths and unavailable provider operations; preserve the source identity and show the failure.
- **Compatibility:** Reject unsupported version and temporary selection relays; targets are direct authoritative identities rather than hashes.
- **Fallback:** Missing target/access remains an error; a .iflink itself never grants access to another resource.
- **Negotiation:** Exact version checks where specified; no SemVer-based runtime negotiation.

### Caller-scoped shortcut collections

**ID:** `folder-shortcut-collections` · **Protocol version:** `null` (unversioned method contract) · **Implemented by:** [infinifolder](https://github.com/infiniforge/infinifolder), [libinfiniselect](https://github.com/infiniforge/libinfiniselect), [infiniplay](https://github.com/infiniforge/infiniplay)

- **Resource identity:** Preserve direct shortcut target identity independently from its storage filename.
- **Request:** ShortcutCollections calls SHORTCUT_COLLECTION with caller/client namespace, kind/system segments and directory/put/remove operation.
- **Response:** Collection/link URI or removal result under the caller-scoped shared tree.
- **Errors:** Reject unsupported versions, denied grants, invalid paths and unavailable provider operations; preserve the source identity and show the failure.
- **Compatibility:** No wire-version field is advertised; collection path validation and caller scoping remain mandatory. The link document itself is version 1.
- **Fallback:** When Folder is absent, the library supplies the existing app-private collection fallback; an installed-Folder error is not permission to bypass it.
- **Negotiation:** Exact version checks where specified; no SemVer-based runtime negotiation.

## Independent component releases and compatibility

Semantic Versioning MAJOR.MINOR.PATCH for independently released applications and libraries where practical. Each repository releases on its own schedule.

- **MAJOR:** Incompatible change to that component's public API or documented behavior.
- **MINOR:** Backward-compatible public functionality addition.
- **PATCH:** Backward-compatible fix.
- **Tags:** Tag each component repository independently as vMAJOR.MINOR.PATCH and attach its GitHub Release to that tag. Do not advance unrelated components to the same version.
- **Release notes:** A release description must identify the component version, exact shared-library versions or pinned source commits used, implemented protocol IDs and versions/status, public API changes, breaking changes, and migration steps.
- **Version evidence:** Build version declarations are not automatically releases. The component repository's Gradle/Cargo/package metadata and dependency lock files remain authoritative for build inputs. released_version is populated only from an observed published release; null means no release was verified on audited_on.
- **Dependency pins:** Do not copy dependency versions or commit pins into this manifest. Existing Gradle/package declarations and dependencies.lock.json (or the source submodule gitlink) are authoritative. Release notes record the versions/commits actually used.
- **Protocol compatibility:** Protocol versions are independent of library versions. Selection/source-resolution contracts remain unversioned; directory listing, embedded browser and .iflink documents explicitly use version 1, while Launch Programs uses version 2. Exact checks and fallback/compatibility behavior belong to each contract; a library SemVer mismatch alone does not establish protocol incompatibility.

## Finding and changing an API

Start at the component's repository README and API/architecture links in the inventory. Read that component's `AGENTS.md` and `docs/README.md` before editing. Before adding shared behavior, inspect the owning library repository; update that library's public API documentation and dependent application docs when behavior changes. For cross-repository changes, check both the source dependency pin and the implemented protocol contract, and preserve optional-app and permission fallback paths.
