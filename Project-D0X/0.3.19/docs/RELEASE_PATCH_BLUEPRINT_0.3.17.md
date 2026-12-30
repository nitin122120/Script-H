# Project D0X 0.3.17 — Dot Grid and Devanagari rendering correction

## Release identity
- Version name: 0.3.17
- Version code: 24
- Base: main at 7c457f6b862979f3164b480961118717a802cf07 (0.3.16 CI-qualified baseline)

## Corrections
1. Dot Grid table placement uses forward-only snapping, including fractional coordinate rounding. A table can never begin above the preceding paragraph.
2. Section keep-with-next geometry estimates use the same forward-only snap as actual rendering. Tests compare estimated and actual table origins and assert non-negative snap advance.
3. Devanagari script runs remain contiguous per word and use the selected Devanagari typeface with locale hi-IN. Android/OpenType shaping supplies matras, reph, half-forms, conjuncts and continuous shirorekha. No synthetic overline is painted.
4. Adds pixel-level output tests for connected shirorekha over five Devanagari words, including normal, bold and bold-italic formatting, and a paragraph-to-table Dot Grid overlap case.
5. Raster-image PDF export is intentionally retained. Searchable/selectable text is not a product requirement.

## Qualification
- JVM tests pass.
- API 35 emulator bitmap/UI tests pass.
- 0.3.17 debug APK is assembled with checksum/build metadata and test reports.
- Inspect the same comprehensive DOCX on the user's Moto G57 Power after installation. Confirm both Ruled and Dot Grid exports; especially page 6's heading → description → table sequence and Devanagari words in paragraphs and table cells.
