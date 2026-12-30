# Project D0X 0.3.8 — Consolidated Patch Blueprint

## Release objective
Stop the repeated patch/test loop by correcting the defects demonstrated by the comprehensive rendering fixture, adding focused regression coverage, and shipping one reproducible APK from a fully green CI run. Keep rendering offline and retain the existing Android StaticLayout mixed-script pipeline.

## Evidence baseline
- Current main: 0f238b42824cbf0e51d5e114c8975dfa8450db28 (0.3.7, versionCode 14).
- The supplied diagnostic bundle shows 8,634 characters, 83 imported blocks, 18 rendered/serialized page events across three exports, and no recorded renderer/export exceptions.
- Import events retain Aptos, Arial, Times New Roman, Courier New and Georgia as run names, but the renderer passes those arbitrary names directly to Typeface.create(); Android can silently substitute one fallback face.
- The text-decoration import stores underline as Boolean and discards w:u/@w:val; the current renderer can therefore draw only a single underline.
- The supplied formatting diagnostic records only two highlight ranges in the formatting sample; the Word highlight colour enum mapping is incomplete (notably cyan/dark variants).
- Table rendering draws notebook grid dots over shaded cells and allows page guides to show through unshaded cells.
- Environment diagnostics record Java heap but omit native heap/PSS, which is material for 2480x3508 ARGB page bitmaps (~33.2 MiB each).

## Patch set

### P0 — importer/model fidelity
1. Add a normalized underline-style field to TextFormatRange while retaining the existing Boolean for compatibility.
2. Parse the exact OOXML w:u value (single, double, dotted, dashed, dashDot, wave, words, none); do not collapse it to a Boolean.
3. Expand OOXML highlight enum handling, including cyan, darkCyan, darkMagenta, darkGreen, darkYellow, darkGray and lightGray; retain a test for cyan/turquoise.
4. Keep text-colour, highlight, font-family and size offsets as UTF-16 offsets. Add import tests for the new values.

### P1 — deterministic font resolution and decorations
1. Resolve common desktop font names to Android's explicit generic families: sans-serif (Aptos/Arial/Calibri class), serif (Times New Roman/Georgia class), and monospace (Courier New/Consolas class).
2. Preserve the requested family in model/diagnostics and log the resolved family plus whether substitution occurred. Unknown names get a deterministic sans-serif fallback rather than a device-dependent default.
3. Render single underline with the native span; render double/dotted/dashed/dash-dot variants with a range-aware line-decoration span. Add an Android bitmap regression test for double underline and a helper-level font-family mapping test.
4. Do not claim exact desktop-font metrics without embedding/licensing the actual font files. This patch provides deterministic typographic-class fallbacks; exact font parity remains a separate licensed-font task.

### P2 — clean table surface
1. Paint every table cell with its own shading or the notebook paper background before drawing cell text/images.
2. Do not redraw dot-grid marks on top of shaded headers or leave ruled page guides visible through table contents.
3. Keep grid-aligned table geometry, borders, row padding and text contrast unchanged. Extend emulator tests to assert a solid shaded header and a clean unshaded cell surface.

### P3 — useful memory diagnostics
1. Add Java heap, native heap allocated/free, process PSS and page-bitmap byte estimates to render/export events and the environment snapshot.
2. Keep diagnostic exports offline, privacy-preserving and document-text-free.
3. Retain strict event sequencing and error capture. Do not treat successful serialization as proof of visual correctness.

### P4 — release and verification
1. Bump app version to 0.3.8 / versionCode 15 in Gradle and in-app diagnostics.
2. Update README with the deterministic font fallback behaviour and known limits.
3. Run import JVM tests, Android emulator bitmap tests, APK assembly and artifact upload. Do not loosen existing pixel tolerances.
4. Download and inspect the resulting APK artifact; provide it only after the workflow completes successfully.

## Explicitly out of scope for this emergency patch
- Exact Aptos/Arial/Times New Roman/Courier New/Georgia binaries and metrics. Use deterministic Android generic-family mapping until properly licensed font assets are available.
- Full Word style/theme inheritance, paragraph before/after spacing, first-line/hanging indentation, table grid widths, merged cells and per-edge borders.
- Floating/anchored Word image wrapping; the existing two-column table test is not proof of floating wrap support.
- Searchable/vector PDF text. The current notebook export intentionally serializes full-page 300-DPI bitmaps; text extraction/accessibility remains a separate architecture feature.
- Full editor selection/cursor/viewport telemetry where those UI states are not currently implemented.

## Acceptance gates
- Import tests prove underline style and Word highlight enum fidelity.
- Android tests prove double underline rendering, font family class resolution, clean table backgrounds and existing Hindi/mixed-script/pagination pixel invariants.
- Existing 11-pixel raster tolerance remains unchanged.
- CI completes every step through APK artifact upload with conclusion=success.
- Release notes distinguish implemented fixes from explicit limitations above.
