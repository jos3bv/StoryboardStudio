# BV Storyboarder 0.9.124

## Background project saving
- Project metadata and image resources are captured as an immutable save snapshot.
- PNG compression, ZIP assembly, archive replacement and versioned-autosave copying run on a dedicated low-priority worker.
- Resident bitmaps are copied into immutable snapshot bitmaps; file-backed PNG assets are pinned with hard links when available, with a private-copy fallback.
- Snapshot metadata no longer forces inactive bitmaps to be PNG-spilled on the UI thread.
- Save generations prevent an older snapshot from clearing the dirty state after newer edits.
- Repeated session-save requests are coalesced while a save is active.
- Existing temporary-file and backup replacement safeguards are retained.
- The five-version autosave policy and five-second idle condition remain unchanged.

## Scope
- No change to the SBD manifest version or archive entry layout.
- No changes to drawing, layers, timeline, S Pen, history, or UI controls.
- Manual session copies and SAF exports also use the snapshot writer.

## Validation
- GitHub Actions debug APK build and Android lint must pass.
- Device testing is required for save during drawing, edits during an active save, app background/close during save, multilayer/reference projects, legacy SBD files, and restoration of the five versioned autosaves.
