# BV Storyboarder 0.9.119

## Stability
- Fixed a startup crash when an SVG-backed toolbar control has no Android drawable resource ID. SVGs now render directly; Android resources are loaded only for actual resource-backed controls.
- Added a stable development signing key to keep successive debug APK builds update-compatible. This key is for development/debug builds only, not production distribution.

## Drawing performance
- Reused bitmap, paper, selection and lasso drawing paints/path in the drawing render loop to reduce per-frame allocations and garbage collection.
- Changed alpha-selection masks to ALPHA_8 surfaces (one byte per pixel) to reduce selection memory usage.
- Updated only the latest stroke segment's dirty rectangle when applying the selection mask, instead of reprocessing the entire accumulated stroke bounds on every stylus sample.

## Validation
- Build and Android lint must both pass in CI before the APK artifact is published.
- Device-level runtime testing is still required for S Pen latency, long sessions and memory pressure.
