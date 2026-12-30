# Project D0X 0.3.15 — release patch and qualification

## Release identity
- Version name: 0.3.15
- Version code: 22
- Base: main at 260d519b25d0d3613005ee1e022f7402fc22a924 (v0.3.14 source baseline)

## Included changes
1. Apply AndroidX system-bar and display-cutout insets to the Notebook Studio scroll surface. Render the ivory workspace edge-to-edge with light status/navigation bar icons while maintaining safe content padding.
2. Keep the bundled Kalam font independent by script, and add a Hindi/Devanagari Kalam choice. Kalam is the default for Hindi on fresh installs; existing saved system-font choices remain respected. The system sans-serif, serif and monospace choices remain available.
3. Route the legacy single-typeface renderer overload through the two-script Kalam configuration.
4. Add emulator checks for Devanagari glyph/conjunct coverage, visible underlining, and system-bar/cutout padding.
5. Bump app, README, CI artifact names and build metadata to version 0.3.15 / versionCode 22.

## Qualification requirements
- JVM import and formatting tests pass.
- API 35 emulator visual and UI tests pass.
- Debug APK assembles and CI artifacts include APK, build metadata, checksum and test reports.
- Install and inspect on a physical device, including Hindi/English DOCX fixtures and PDFs. CI success alone is not physical-device qualification.

## Deliberate non-goals
- No renderer architecture rewrite.
- No DOCX feature expansion or cloud service.
- No claim of vector-PDF output; export remains image-based.
