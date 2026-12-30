# Project D0X 0.3.16 — final rendering correction

## Release identity
- Version name: 0.3.16
- Version code: 23
- Base: main at b6da63782779678ae1c89f73af0fe224c37da87e (0.3.15 candidate)

## Corrections
1. NotebookFontConfig is the authoritative output font selection for Latin and Devanagari. Imported DOCX rFonts names remain available in diagnostics but no longer replace the user-selected notebook output face. Bold, italic, size, colour, highlight, underline and strike formatting remain applied.
2. Replace Android's default UnderlineSpan for imported underline formatting with a print-DPI-aware LineBackgroundSpan. Single and word-only lines use a visible stroke; word-only mode skips spaces. Double and other supported line styles share the same coordinate path.
3. Replace the unreliable Paint.hasGlyph("हिन्दी") whole-word assertion with an actual production-renderer bitmap comparison against system sans-serif. Add a regression that verifies DOCX font-family metadata cannot override selected notebook fonts.
4. Preserve the existing StaticLayout renderer, page splitting, table/image handling, PDF streaming, system-bar insets and offline-only architecture.

## Required qualification
- JVM/import tests pass.
- All API 35 emulator visual/UI tests pass.
- Debug APK assembles and the workflow uploads APK, build metadata, checksum and test reports.
- Physical-device inspection is still required for the user's Moto G57 Power. CI output alone does not qualify the final release.
