# BV Storyboarder 0.9.125

## Timeline, loading feedback and fullscreen playback

- Optimized the guillotine split workflow by moving history archive compression and writing to the background while preserving a captured project snapshot.
- Added safe sequencing for asynchronous history checkpoints, including protection against session resets and deferred regular checkpoints.
- Added a thin loading indicator to the top banner for session, image, subtitle, audio, timeline scrub commit and guillotine operations.
- Timeline scrubbing now uses the reduced-resolution playback preview cache, with prefetch on both sides of the current shot. The selected full-resolution frame is committed when the gesture ends.
- Audio seeking during manual timeline scrubbing is deferred until release to avoid repeatedly seeking the media player during drag.
- Playback controls remain available in canvas fullscreen mode, anchored at the lower-right with a 12dp margin matching the canvas controls. Their original toolbar position is restored when fullscreen mode closes.
- Frame duplication reuses cached layer files through hard links when possible, avoiding unnecessary decoding and file copying for inactive background, third and reference layers.
- Overlapping guillotine operations are held off while an asynchronous history checkpoint is being written, preserving undo ordering.

## Compatibility and validation

- Preserves the SBD archive format and existing project metadata.
- Preserves the three drawing layers, S Pen drawing workflow, timeline data, audio and reference assets.
- Build and Android Lint results will be recorded after GitHub Actions completes.
- Device-level performance validation remains pending on the Galaxy Tab S6 Lite.
