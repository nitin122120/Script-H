## Version 0.3.19

- Keeps ruled-paper guides transparent beneath text; adds an actual pixel test that checks a rule remains visible through whitespace within a large text line.
- Replaces the overly broad whole-word shirorekha-width heuristic with a strict raster comparison against an independent Android StaticLayout using the selected Kalam Devanagari face and hi-IN shaping. This preserves the font's native matra and conjunct geometry, including दृष्टि.
- Updates the home-screen release identity regression test to expect 0.3.19.

# Project D0X — Document to Notebook Print Renderer

Android-first offline document-to-notebook workspace with DOCX/TXT/RTF import, document-aware notebook styling, live first-page preview and configurable PDF/PNG print export. The original source file is never modified.

## Version 0.3.18

- Fixes ruled-paper background regression by removing opaque line-envelope masks; notebook guides remain behind rendered text instead of being erased in paragraph-wide bands.
- Fixes Hindi font selection on Save: the selected Kalam Devanagari typeface is now resolved consistently across preview, save and settings restore.
- Adds regression tests for the Hindi font-selection path and for the absence of opaque ruled-guide masks.

## Version 0.3.17

- 0.3.17 renderer correction: forward-only Dot Grid table positioning and Devanagari shirorekha qualification.
- Corrects Dot Grid table placement: table starts are now snapped forward to the next grid row, never to the nearest row above preceding text. The heading/description/table reservation estimate uses the identical forward-only calculation; a regression verifies the estimated and actual table origins agree.
- Makes Devanagari headline integrity an explicit renderer requirement. Continuous word-level script runs are shaped with the selected Devanagari typeface and hi-IN locale so the font's OpenType shaping supplies matras, half-forms, reph and continuous shirorekha. Instrumentation records script-run shaping without recording document text.
- Adds real bitmap regression coverage for shirorekha continuity across हिन्दी, विद्यालय, प्रज्ञा, दृष्टि and स्वतंत्रता, including bold and bold-italic runs, plus a Dot Grid paragraph-to-table overlap fixture.
- Keeps high-fidelity raster-image PDF export intentionally. Searchable/selectable PDF text is not a requirement and no text-layer conversion has been introduced.
- Final rendering correction without replacing the qualified StaticLayout/page engine: NotebookFontConfig now remains authoritative for output typography. Imported DOCX font-family metadata is retained for diagnostics but can no longer override the selected Latin or Devanagari notebook font after script spans are applied.
- Hindi/Kalam qualification now compares actual rendered Devanagari pages against system sans-serif output. It no longer treats a multi-codepoint Hindi word as though it must be a single glyph in Paint.hasGlyph().
- Single, word-only, double and styled OOXML underlines now use the print-DPI-aware line-decoration renderer. The stroke is positioned in the lower font-metric band, below glyph descenders, and word-only underlines skip spaces.
- Preserves bold, italic, point size, text colour, highlight, strikethrough, paragraph alignment, tables, embedded images, page breaks and existing section-aware pagination while applying the selected notebook typefaces.
- Retains the API 35 system-bar/display-cutout safe-area handling and the Notebook Studio interface. Version identity and CI artifacts are bumped to 0.3.16 / versionCode 23.
- Adds emulator regression coverage for visible underline ink, rendered Devanagari handwriting, DOCX font-family override precedence and safe-area padding.
- Notebook Studio home screen redesigned with warm ivory surfaces, ink/navy hierarchy, live first-page document preview, clear import/customise/export actions, paper summary, support/diagnostics and current release identity.
- Notebook settings now show the actual production-renderer first-page preview at 150 DPI. Preview refreshes when paper template, spacing, colours, margins, writing fonts or print settings change. Stale preview jobs are skipped and stale thumbnails are recycled.
- Document import and DOCX/TXT/RTF parsing run on a dedicated background executor with progress state, a 64 MB cap, result-generation checks and structured success/failure diagnostics. Failed or stale imported images are recycled.
- Document image/table-cell bitmap release is queued behind the serial preview executor. Replacing or clearing a document no longer recycles source images while a home/settings preview may still be drawing them.
- Diagnostic ZIP creation streams current and rotated JSONL logs directly from files under a consistent snapshot lock; it no longer reads complete logs into heap ByteArrays. Bundle schema 2 records exact byte/event counts, snapshot sequence, operation state and streaming memory mode.
- Adds the D0X adaptive launcher icon, application colour palette and matching light ivory/navy application theme.
- Release validation is consolidated into one GitHub Actions job (unit tests → API 35 emulator → APK assembly), with a single checkout/Java/Gradle setup, superseded main runs cancelled, and documentation-only changes excluded. APK and test reports are uploaded even when a regression test fails, while the workflow remains failed.
- Adds UI smoke tests for the Notebook Studio release identity and reachable workflows, settings preview callback, and diagnostic streaming snapshot metadata.
- Cumulative release: retains 0.3.9 sequential page-bitmap export, document formatting, Hindi/Latin shaping, diagnostic telemetry and regression coverage while adding automatic spacing, pagination improvements, live preview and print layout controls.
- Fixes the 0.3.12 Android visual-test references: Dot Grid comparisons use natural StaticLayout line metrics (no ruled-only guide span); table-cell reference geometry uses the fixed 1.5 mm physical padding; opaque-cell pixel samples are taken inside the actual cell.
- Section keep-with-next now scans a sequence of explanatory body paragraphs up to the next table. It measures the actual paragraph layouts, grid-start adjustment, table rows and cell images. If the complete group fits on a fresh page, heading, explanation and table remain together. Otherwise it reserves the description and table header/first data rows when they fit.
- Table pagination recognises a section heading through intervening body paragraphs, so a table is not independently moved away from its preceding section heading. Multi-page table rows still break only at row boundaries; configured headers repeat when the following row fits.
- StreamingImagePdfWriter now compresses each page directly into the PDF output stream using an indirect image-stream Length object. This removes the complete compressed-JPEG ByteArray previously retained in Java heap while keeping page-at-a-time serialization.
- Adds an end-to-end heading → explanatory paragraph → table page-boundary regression. Existing strict pixel thresholds remain unchanged.
- Corrects the 0.3.11 emulator-test source error: diagnostics recentEvents() returns a String and its test now uses a string containment assertion.
- Dot Grid now treats dots as a visual lattice only; its pitch no longer rounds paragraph line heights or table row heights to whole dot intervals. Ruled paper alone uses guide-aware paragraph line height.
- Ruled-paper paragraph drawing masks horizontal guide strokes only across the text extent where the line intersects the shaped glyph metric envelope, preventing guides from crossing large headings while preserving the rule on either side.
- Section headings reserve measured following-table geometry. When the entire table fits with the heading it stays together; when it cannot fit, the heading is kept with header rows and the first data row. An immediately following table is not unconditionally moved away from its heading.
- At 600 DPI, opaque page bitmaps use RGB_565 to reduce the A4 600-DPI page surface from approximately 139 MB to approximately 70 MB while retaining 4961 × 7016 pixels. This halves memory at the cost of reduced colour precision; 150/300 DPI remain ARGB_8888.
- Heading keep-with-next estimation now measures the actual following table cell layouts, physical insets and embedded image heights. A table that fits on a fresh page is reserved with its section heading; when the whole table cannot fit, the heading is kept with its configured header rows and first data row. A table immediately following a heading is not moved away from that heading.
- Ruled guides are masked only where their horizontal strokes intersect a shaped text line's ascent/descent envelope. The guide remains visible outside the text extent; large 26/32 pt headings are covered by a dedicated visual regression.
- At 600 DPI, opaque page surfaces use RGB_565 (16-bit) while preserving the full 600-DPI pixel dimensions. This halves page bitmap memory from roughly four bytes to two bytes per pixel; it is a memory/colour-depth trade-off, not vector output. 150/300 DPI remain ARGB_8888.
- New emulator tests cover heading/table keep-together behaviour, large ruled text, and 600-DPI bitmap allocation and recycling.
- Fixes 0.3.10 defects found in the comprehensive ruled/dot-grid test: table-cell padding is a fixed 1.5 mm inset independent of dot pitch; embedded table images use DOCX extents scaled to output DPI, are centred/clipped to the cell and emit a TABLE_CELL_IMAGE_DRAWN event; standalone image extents scale with output DPI.
- PDF export now uses StreamingImagePdfWriter. Each full-resolution page bitmap is compressed as a high-quality JPEG image XObject and written to the PDF stream immediately; no Android PdfDocument page list/native backing is retained. The page tree and xref are written after the last page. Source page bitmaps are still recycled by renderEachPage after serialization.
- Regression tests verify physical table padding at 150/300/600 DPI, visible table-image pixels in ruled and dot-grid output, and opening/rendering the generated multi-page PDF with Android PdfRenderer.
- Android/Kotlin application.
- TXT, RTF and DOCX import.
- DOCX paragraph order and text extraction.
- Paragraph alignment, title/heading styles, basic bold and italic runs.
- Basic numbered and bulleted paragraph styles.
- Simple DOCX tables retain rows/columns, cell background shading, each cell paragraph's own alignment, supported run formatting and grid borders.
- DrawingML images in ordinary document paragraphs are extracted as image blocks and retained with aspect ratio. Their exact inline anchoring is not preserved. Images inside table cells are retained and positioned within their cells.
- Bundled Kalam is used for Latin and Devanagari handwriting by default. It includes Devanagari glyphs and conjuncts; Android system sans-serif, system serif and monospace remain available as Hindi alternatives. Devanagari runs retain the Hindi locale for native shaping.
- Mixed Hindi/English text is shaped in a single Android StaticLayout context. A paragraph that fits on one page draws its complete native layout in one operation; a paragraph spanning pages draws contiguous page segments, preserving native relative baselines, shaping and justification without independently translating individual lines. Ruled alone uses a guide-aware line-height span. Dot Grid uses natural paragraph line metrics and an independent visual dot lattice; Plain uses natural StaticLayout metrics without visible guides. On ordinary guided lines, Devanagari shirorekha aligns to the upper guide, all Latin text, in Latin-only and mixed Hindi/Latin lines, is centred between adjacent guides using one line-wide font-metric envelope. Every Latin word and formatting span on the same visual line shares one baseline; q/y/j/g/p descenders never reposition individual words. Normal lines are drawn as complete contextual script runs; justified lines retain StaticLayout word positions. Devanagari retains its shirorekha-to-upper-guide alignment, including in table cells; Latin text uses the same line-wide centred baseline rule inside tables.
- A4/300-DPI page engine with three templates: ruled, plain and dot grid. Square and graph templates are removed for now.
- Page appearance is data-driven: ARGB background, guide and margin colours; guide thickness; ruled/dot spacing; dot radius; margins; and margin-line visibility are configurable independently of document content. Dot Grid uses a shared origin and pitch for dot placement, table column alignment and table top placement. Dot pitch does not expand paragraph line height or table row height; both use natural shaped content metrics plus fixed physical cell padding. Plain paragraphs and tables use natural line metrics without notebook guides.
- Script-specific font configuration separates the Latin and Devanagari typefaces and language locale. The default is Kalam for both scripts, with Android system sans-serif, serif and monospace alternatives for Hindi.
- Hindi font shaping is also applied inside simple table cells, not just ordinary paragraphs.
- A user-facing Notebook settings dialog exposes three page templates, page/guide colour swatches and hex input, ruled/dot spacing, margin visibility, separate Latin/Hindi font choices, an A4-proportioned preview using configured spacing, and persistent local preferences. Existing Square/Graph preferences migrate to Ruled.
- Automatic notebook guide spacing is enabled by default. A character-weighted dominant body font-size profile excludes title/heading/subtitle styles, calculates ruled and dot-grid pitch separately, and increases ruled clearance when Devanagari is present. Users can switch to manual spacing and set ruled and dot-grid pitch independently. Plain paper remains guide-free.
- The live document preview renders the first page through the production renderer, scales it to a bounded thumbnail and releases the full-resolution working page. It refreshes after document import and page/font setting changes.
- Print layout supports A4, A5, A3, Letter and Legal paper, portrait/landscape orientation, 150/300/600 DPI, editable four-sided margins, 50–150% actual/custom content scale, all-page or comma-separated page-range PDF/PNG export, optional notebook guides, optional paper background, optional page numbering, and an orientation-aware page appearance preview. 600 DPI is marked high-memory; custom scaling adjusts text, margins, guides and embedded image extents together.
- Pagination keeps title/heading/subtitle blocks with at least the first line of the following block where possible and applies a widow-prevention rule to long paragraphs. Table rows continue at row boundaries, and configured header rows repeat on subsequent pages when the repeated header plus the following row fits; oversized rows that cannot fit with a repeated header are placed without that repeated header.
- DOCX font families are resolved deterministically to Android serif, sans-serif and monospace families (Aptos/Arial-class, Times/Georgia-class and Courier-class). Requested names are retained in diagnostics; exact desktop font metrics require separately licensed and bundled font files.
- DOCX underline variants are retained from Word run properties. Single underline uses Android's native underline; double, dotted, dashed, dash-dot and wave decorations are drawn as range-aware line decorations.
- Word highlight enum coverage includes the standard cyan/magenta and dark colour variants, in addition to yellow, green, red, blue and the app's previously supported values.
- Table cells are painted as opaque paper/shaded surfaces. Ruled lines and dot-grid marks no longer bleed through table content or over shaded headers; grid-aligned table geometry and borders remain in place.
- Full-document PDF and PNG ZIP exports use sequential page rendering: each full-resolution page bitmap is passed directly to its serializer and recycled immediately after the callback. Export runs on a dedicated single-thread executor, reports page progress, writes to a temporary cache file first, and copies to the selected destination only after successful completion.
- Streaming export diagnostics record per-page bitmap allocation, release state, total rendered bitmap bytes, peak single-page bitmap allocation and whether the renderer used streaming delivery. The regular render() API remains available for callers that intentionally need a retained page list, such as tests/previews.
- Image-based PDF export and lossless ZIP export with one A4/300-DPI PNG per page.
- Full local diagnostic centre and ZIP export: structured JSONL events, app/device/build environment, current settings and document structure, paragraph/line geometry, alignment choices, page lifecycle, table cell surface rectangles and colour, image placement, import/export timings, Java/native heap, process PSS and exception stack traces. Source document bytes and document text are excluded by default.
- Android-compatible XML parsing: optional parser features are guarded, DOCTYPE declarations are rejected, external relationships are ignored, and XML/package expansion is bounded.
- Import input is capped at 64 MB; DOCX ZIP entries and aggregate uncompressed content are also bounded to avoid oversized package imports.
- Automated JVM regression tests cover document structure, underline/highlight import, font mapping, automatic typography spacing, Devanagari share, manual spacing override, paper geometry, orientation, DPI and page-range validation. Android emulator tests verify native mixed-script shaping, pagination, streamed bitmap recycling, PDF/PNG serialization, first-page preview, clean table surfaces and shaded headers before APK assembly.
- GitHub Actions runs JVM tests and Android API 35 emulator rendering tests before building the debug APK on pushes to main.

## Input support and known limits

The app is offline-first and does not upload document contents. The imported source is read into memory, processed locally, and never overwritten. The 64 MB import cap applies to TXT, RTF and DOCX input.

- DOCX: paragraphs, left/centre/right/justified alignment, common named bullet/number styles with nested list levels, run-level bold/italic, supported underline variants, strikethrough, font-family category/size, text colour/highlight, simple tables with individual paragraph alignment preserved inside cells, embedded images inside table cells and inline DrawingML image extraction are handled. Desktop font-family names are mapped to deterministic Android generic families; exact font-file parity is not claimed. This is not a full Microsoft Word layout engine.
- Complex nested tables, floating/anchored image positioning, text boxes, shapes, SmartArt, equations, footnotes/endnotes, comments, headers/footers, section-specific page geometry, columns, tracked changes and custom multilevel numbering may not be reproduced exactly.
- Legacy binary .doc files are rejected with a conversion instruction. Export them as .docx first.
- RTF is decoded with common control words and Unicode escapes; unusual embedded objects and complex RTF destinations are not rendered.
- Google Docs files should be exported/downloaded as .docx or .pdf before import. A Drive provider that supplies a DOCX stream can be detected by its ZIP signature.
- The source is unchanged; the app currently exports a separate image-based PDF only. Exporting back to the original DOCX/RTF/TXT format is not yet implemented.

## Font

Kalam Regular is bundled from the Google Fonts repository and is used for both Latin and Devanagari handwriting by default. The Devanagari runs are assigned the `hi-IN` locale so Android applies native script shaping. The app keeps the two script typefaces independently configurable through `NotebookFontConfig`, with system sans-serif, serif and monospace alternatives for Hindi. Kalam is distributed under the SIL Open Font License 1.1; the license is included in `app/src/main/assets/OFL-Kalam.txt`.

## Build

GitHub Actions runs the import regression suite before `assembleDebug`. Workflow artifact: `Project-D0X-debug-apk`. A successful compile is not equivalent to a successful on-device import/render test; validate the generated PDF on the target Android device with the supplied Hindi fixture.
