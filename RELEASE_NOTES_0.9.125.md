# BV Storyboarder 0.9.125

## Timeline, loading feedback and fullscreen playback

- Optimized the guillotine split workflow by moving history archive compression and writing to the background while preserving a captured project snapshot.
- Added safe sequencing for asynchronous history checkpoints, including protection against session resets and deferred regular checkpoints.
- Added a thin loading indicator to the top banner for session, image, subtitle, audio, timeline scrub commit and guillotine operations.
- Timeline scrubbing now uses the existing reduced-resolution playback preview cache and prefetch path while dragging, then commits the selected frame when the gesture ends.
- The playback controls remain available in canvas fullscreen mode, anchored at the lower-right with a 12dp margin matching the canvas controls.
- Frame duplication now reuses cached layer files through hard links when possible, avoiding unnecessary decoding and file copying for inactive background, third and reference layers.

## Compatibility and validation

- Preserves the SBD archive format and existing project metadata.
- Preserves the three drawing layers, S Pen drawing workflow, timeline data, audio and reference assets.
- Build and Android Lint results will be recorded after GitHub Actions completes.
- Device-level performance validation remains pending on the Galaxy Tab S6 Lite.
