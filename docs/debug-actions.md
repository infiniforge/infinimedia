# Debug information

Debug builds use the pinned [libinfinibug](../libraries/libinfinibug/README.md)
for the supplied bug button, screenshot, report text, attachment choices,
directory export and ZIP sharing. Tap to prepare debug information; if no dump
directory is set, the directory picker opens directly. Long-press the button to
choose or change the destination. Add notes and exclude either attachment before
saving. No GitHub sign-in or automatic upload is used. All directory selection
and public writes go through InfiniSelect. Release builds use a no-op backend.

See the library’s [integration guide](../libraries/libinfinibug/docs/integration.md)
before adding a debug action or diagnostic contributor. Keep application-specific
state collection here; reuse the shared public API for capture and export. The
library stores its debug-only draft/cache and destination grant inside this host.
Device capture, picker grants and export still require on-device verification.
