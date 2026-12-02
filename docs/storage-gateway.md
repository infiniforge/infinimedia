# File and storage gateway

User-selected file opening, save destinations, folder selection, Android document
metadata and URI grants go through the pinned libinfiniselect APIs. Folder is
preferred when installed. An installed Folder failure is reported with retry or
cancel; SAF is used only by the library when Folder is absent. Features that
require Folder retain their unavailable state instead of opening a second picker.

`StorageAccess.openIntent`, `createDocumentIntent` and `directoryIntent` support
Activity-result hosts. `InfiniSelect.open`, `saveAs` and generated document APIs
remain available for ordinary callers. Keep authoritative resource identity
separate from a temporary access URI. Use the optional `select-storage` module
for guarded in-place replacements and shared provider adapters; it does not
create a second browser. Existing recovery directories and write-conflict guards
are retained.

Folder's own storage-source authorization asks the library for a platform-provider
grant; it must not recursively open itself to authorize an inaccessible source.
Publishing an app-owned Android DocumentsProvider is a server contract, not a
client fallback. Provider permissions and opaque document IDs remain authoritative.

`build.sh` runs the selector's `scripts/check-client-storage.py` before Gradle.
It rejects direct SAF picker/grant/document-client calls in production application
source, including app-owned viewer modules. Shared viewer builds run the same
check. Private app data, incoming Android intents, provider publication and
platform media codecs remain owned by their existing components.
