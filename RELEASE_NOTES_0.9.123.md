# BV Storyboarder 0.9.123

## History storage optimization
- Added background compaction for long, linear stroke-history chains after the retained undo window reaches 100 steps.
- The oldest retained undo checkpoint becomes a new archive base; its already-represented patch prefix is folded into the corresponding layer PNGs.
- Retained undo checkpoints and the current state are rebased onto the new base while preserving patch order and direct stroke undo/redo references.
- Compaction is skipped for redo branches, pending stroke writes, mixed structural bases, or changed history revisions.
- Cleanup is deferred while the worker reads source files. If the live history changes during compaction, the generated archive is discarded.

## Scope and safety
- No changes to drawing tools, layer behavior, S Pen input, timeline, SBD project format, autosave cadence, or project saving.
- The existing 100-step undo/redo limit remains unchanged.
- Compaction runs on a separate low-priority worker and never reads or mutates live DrawingView bitmaps.

## Validation
- GitHub Actions debug APK build and Android lint must pass.
- Device testing remains necessary for long drawing sessions, undo/redo across the 100-step boundary, branching after undo, structural timeline edits, and memory pressure.
