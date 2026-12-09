# BV Storyboarder 0.9.122

## Pixel-alpha selection
- Replaced alpha-only selection surfaces with explicit ARGB_8888 masks.
- The mask is opaque white multiplied by the source layer alpha, preserving antialiased and partially transparent edges.
- The inverse state is built with destination-out against the same base mask.
- Existing three-state controls and per-layer behavior are retained; no selection tool was removed.
- The same mask continues to constrain the live S Pen preview and committed strokes.

## Scope and safety
- No changes to the SBD format, drawing engine, layer order, undo/redo, timeline, audio, export, or autosave scheduling.
- History-chain compaction and background project-archive serialization remain separate high-risk changes. They require snapshot/restore and concurrency tests before activation; combining them with this correction could risk undo integrity or project data.

## Validation
- GitHub Actions must pass the debug APK build and Android lint before distribution.
- Device testing is required for alpha selection on all three layers, partial-alpha edges, erasing, and rapid S Pen strokes.
