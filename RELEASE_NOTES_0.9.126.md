# BV Storyboarder 0.9.126

## Header and controls
- Removed the redundant BV Storyboarder brand/version label from the top header. The original header and project-name field remain; no extra banner is introduced.
- Kept the loading indicator as a thin 3dp strip over the existing header, without increasing header height.
- Unified the remaining sliders with the same custom HorizontalSliderView used by brush size and brush opacity: reference-image opacity, timeline zoom, and the color-dialog opacity control.
- Added consistent tracking callbacks to the custom slider so timeline zoom interaction starts and ends correctly.

## Loading feedback
- The header indicator covers SBD session saves (manual and automatic), local snapshots, versioned autosaves, session exports, PDF/PNG exports, imports, audio loading, and session recovery.
- Manual session imports and recent-session recovery now copy and unpack session archives on a worker thread before applying the parsed project on the UI thread, so the loading strip remains visible while files are read.
- Existing loading counters remain reference-counted so overlapping tasks do not hide the indicator prematurely.

## Frame navigation performance
- Frame switching no longer forces synchronous PNG spills of every active layer on each selection.
- The editable foreground cache now keeps a bounded recent-frame window and preloads the next frame's editable bitmap on the preview worker.
- Background, third, reference and reference-collage bitmaps retain a bounded recent-frame cache, reducing repeated decode/write work when moving between nearby shots.
- Memory-pressure handling still explicitly releases inactive cached bitmaps; the project archive format and drawing data remain unchanged.

## Compatibility and validation
- Preserves the SBD project format, all drawing layers, S Pen workflow, timeline, audio, reference assets, undo/redo and autosave retention policy.
- Build and Android Lint results will be recorded after GitHub Actions completes.
- Device-level performance validation remains pending on the Galaxy Tab S6 Lite.
