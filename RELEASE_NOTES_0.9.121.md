# BV Storyboarder 0.9.121

## Memory and cache lifecycle
- Complete bitmap cache cleanup for the third drawing layer and reference-collage base surfaces.
- Release inactive third-layer and collage bitmaps under memory pressure, matching the existing foreground, background and reference-image lifecycle.
- Release all third-layer and collage bitmaps during full cache release, preserving their image data in the existing temporary PNG cache before recycling memory.
- Clear stale third-layer and reference-collage cache files when a new DrawingView session is initialized. These directories are disposable working caches; persistent project data remains in the .sbd archive.

## Compatibility
- No project format, drawing behavior, UI, tool, timeline, or export behavior changes.
- Existing .sbd sessions remain the source of truth for project data.

## Validation
- GitHub Actions builds the debug APK and runs Android lint on pushes to main.
- Device-level verification is still required for long drawing sessions and memory-pressure behavior.
