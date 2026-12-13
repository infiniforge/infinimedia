# InfiniMedia storage integration

InfiniMedia keeps its own queues, playlists, settings, and playback state. A
resource's authoritative URI is its stable identity; a current `content://` URI
is the Android handle used to read it. Saved playlists retain authoritative
URIs and do not persist temporary Infinifolder relay links.

## Access paths

1. All file selection, source resolution, grants and save destinations use
   libinfiniselect. Its local/SAF fallback is available only when Folder is absent.
2. InfiniMedia uses the public `libinfiniselect` API to retain and resolve
   resource references, including references handled by Infinifolder.
3. When installed, Infinifolder supplies the optional storage provider and owns
   its remote, archive, filesystem-image, and credential implementations. Media
   uses the public `FolderStorage.list` API to enumerate handed-off directories;
   each playable child is resolved to a current content URI only when needed.

The client does not package Infinifolder's storage engine or access its private
files. An installed Folder failure or denial remains visible with retry/cancel;
the app does not switch to SAF. When Folder is absent, libinfiniselect owns the
local/SAF selection fallback. Relative playlist
entries resolve through the selected source contract rather than client-side
parsing of Infinifolder URI schemes.

## Playback startup

Audio and video begin once their decoders have the headers and data they need.
Playable transport can begin before the provider reaches the end of a file.
Remote video containers may require an index, and legacy audio formats can
require complete preparation. Ordinary PNG images from native Android URIs
can go straight to the platform decoder after a bounded header check. Animated
and layered formats can require their complete container.

This describes the implemented API boundary. Provider grants, remote reads,
playback, and provider lifecycle still require Android-device acceptance; a
successful compile or unit test does not prove those interactions.
