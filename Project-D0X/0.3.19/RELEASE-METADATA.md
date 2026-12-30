# Project D0X 0.3.19 — Release Snapshot

- Upstream repository: https://github.com/nitin122120/Project-D0X
- Exact upstream commit: c363ae9620327816805681ac157edcc80b792f57
- Version: 0.3.19
- Android versionCode: 26
- Snapshot date: 2026-12-30
- Snapshot contents: all 33 tracked files from the upstream commit, including Android application source, JVM and instrumentation tests, Gradle build configuration, CI workflow, documentation, Android resources, and the bundled Kalam font asset with its OFL license.

## Changes in 0.3.19
- Replaced the broad Devanagari whole-word shirorekha-width heuristic with raster comparison against an independent Android StaticLayout using the selected Kalam face and hi-IN shaping.
- Added a pixel test checking that ruled-paper guide lines remain visible through whitespace inside a large text line.
- Updated release identity coverage and version metadata.

## Validation note
The Devanagari instrumentation test compares production output with Android's own shaping using the same selected typeface. Passing it is not independent proof of visual correctness on every physical device. Verify exported PDFs on-device.

## Upstream release and CI
- Commit: https://github.com/nitin122120/Project-D0X/commit/c363ae9620327816805681ac157edcc80b792f57
- Actions run: https://github.com/nitin122120/Project-D0X/actions/runs/52742979430
- Generated APK and test-report artifacts remain attached to the upstream Actions run; this source snapshot contains the complete tracked source, not generated build outputs.
