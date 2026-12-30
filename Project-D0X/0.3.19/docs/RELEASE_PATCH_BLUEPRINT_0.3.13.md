# Project D0X 0.3.13 — Penultimate Functionality Patch Blueprint

## Release position
0.3.13 is update 5 of the six-update completion commitment (0.3.9–0.3.14). 0.3.14 remains reserved for premium UI/UX completion, final live-preview/customisation polish, end-to-end regression and release hardening. This update must be cumulative: preserve all working 0.3.9–0.3.12 changes and correct the demonstrated defects without restarting or replacing the Android StaticLayout shaping pipeline.

## Product vision to preserve
- Offline-first document-to-notebook renderer; no runtime cloud dependency and no source-file overwrite.
- TXT, RTF and DOCX import for the documented supported subsets.
- Preserve document order, text, alignment, list structure, supported run formatting, simple tables, cell shading, and embedded images.
- Attractive notebook output with only Ruled, Dot Grid and Plain templates.
- Separate English/Kalam and Hindi/Devanagari shaping; preserve complete mixed-script line shaping and consistent baselines.
- Automatic and manual spacing; dot pitch is a visible lattice and must not dictate body paragraph line height or table row height.
- Live first-page preview, notebook customisation and configurable print/export controls.
- Printable A4/A5/A3/Letter/Legal output at 150/300/600 DPI, with page range, orientation, margins, optional guides/background and page numbering.

## Evidence carried forward
- 0.3.12 Build #214: APK assembly and JVM/import tests passed; Android emulator suite failed four visual tests.
- Three failures compare production Dot Grid output with stale reference layouts that still apply NotebookGuideLineHeightSpan using dot pitch.
- One opaque-cell test samples at top + one full dot pitch even though a blank table row now has height 2 × fixed physical padding; the sample is outside the actual cell.
- The latest three PDF exports show the Dot Grid section 7 heading and explanatory paragraph at the bottom of page 4 while its following table is moved to page 5, leaving most of page 5 empty. The current keep-with-next logic examines only the immediate following block and does not see through explanatory body paragraphs.
- 600-DPI opaque page surfaces are RGB_565, reducing one A4 page bitmap from roughly 139 MB to roughly 70 MB. The PDF writer still buffered each compressed JPEG page in a Java ByteArrayOutputStream before writing it, creating avoidable Java-heap pressure.
- The mixed Hindi/Latin StaticLayout pipeline, embedded image table placement, physical table padding, image-based PDF page tree and immediate page bitmap recycling must be preserved.

## P0 — Fix the four failing 0.3.12 emulator tests
1. Make the test-only reference StyledText helper accept an optional guide pitch. Apply NotebookGuideLineHeightSpan only for Ruled tests. Dot Grid and Plain references use natural StaticLayout line metrics.
2. Update mixed-script single-line and multiline Dot Grid comparisons to use natural metrics; do not increase raster tolerances or weaken glyph comparison.
3. Update the mixed-script table reference to use the same fixed 1.5 mm physical padding as production, natural cell text metrics, and content-height plus padding row geometry.
4. Update the opaque-cell test to sample within the actual cell rectangle (fixed padding inset), not at a dot-pitch offset beyond the row.
5. Keep all existing strict pixel thresholds unchanged.

## P0 — Section-aware heading/table pagination
1. Replace one-block keep-with-next estimation with a section look-ahead that recognises Heading/Title/Subtitle → explanatory body paragraph(s) → first following table.
2. Measure following paragraph layouts using the same paint, text formats, Devanagari spans, width and effective line metrics as the production draw path.
3. Measure following table rows using actual cell text, physical padding, image extents, selected DPI and dot-grid column widths.
4. Include the Dot Grid start-position snap delta in the reservation calculation.
5. If heading + explanatory paragraphs + the whole table fit on a fresh page, move the complete group together when it does not fit in the remaining page area.
6. If the full table cannot fit with the heading group, reserve the explanation plus table header and first data row when the minimum group fits; allow remaining rows to break only at row boundaries.
7. When rendering a table, recognise a preceding section heading through intervening body paragraphs; do not independently eject the table away from its heading.
8. Stop section look-ahead at another heading, image, explicit page break, previous table, or unrelated block. Never reserve an unlimited document tail.
9. Emit HEADING_SECTION_KEEP_ESTIMATE, HEADING_KEPT_WITH_NEXT and TABLE_KEPT_WITH_PRECEDING_HEADING diagnostics with measured heights, row counts, block indices and page positions.

## P1 — Lower peak memory during PDF serialization
1. Retain the 600-DPI RGB_565 opaque page surface and its explicit quality trade-off. Do not reduce output dimensions or silently downgrade DPI.
2. Remove the compressed-page ByteArrayOutputStream from StreamingImagePdfWriter.
3. Compress each Bitmap directly to the PDF output stream using a counting OutputStream.
4. Use an indirect PDF image-stream Length object written after the compressed stream; verify object IDs, xref offsets, page tree and stream lengths.
5. Keep immediate page bitmap recycling after the serializer callback.
6. Record compressed bytes, page allocation, PSS/native heap and that the writer retains neither page bitmaps nor a complete compressed-image byte array.
7. Open and render the produced PDF with Android PdfRenderer in emulator tests. Validate at least one rendered page contains actual content.

## P1 — Regression fixtures
- A Dot Grid and Ruled document with a section heading, explanatory paragraph and table placed near a page boundary.
- Assert the heading, paragraph and whole table share a page when the group fits on a fresh page.
- A case where the full table cannot fit with the heading; assert heading, description, header and first data row remain together when possible.
- Mixed-script one-line, multiline and table-cell comparisons against native Android StaticLayout using correct template metrics.
- Empty shaded and unshaded table cells sampled inside the physical cell bounds.
- A long table spanning multiple pages with repeated headers and row-boundary breaks.
- Large 26 pt / 32 pt ruled headings with guide-intersection masking.
- A4 600-DPI RGB_565 allocation and recycling; assert dimensions remain 4961 × 7016 and allocation remains close to two bytes per pixel.
- PDF parser/open/render validation for the indirect-length image streams.
- Preserve tests for embedded JPEG/PNG table images, all three paper templates, and explicit page breaks.

## P2 — Cumulative product readiness work
- Keep the real first-page renderer preview and settings refresh path; do not replace it with a mock page.
- Keep manual/automatic ruled and dot spacing independent; retain only Ruled, Dot Grid and Plain.
- Preserve configurable paper size/orientation/DPI/margins/content scale/page range/guides/background/page numbering.
- No new unsupported Word layout claims. Complex floating/anchored wrapping, full Word theme inheritance, merged cells, full desktop font metrics and searchable/vector PDF remain explicit limitations unless fully implemented and regression-tested.
- The premium UI/UX overhaul and final editor/preview polish are allocated to 0.3.14.

## CI/release acceptance gates
1. testDebugUnitTest passes.
2. API 35 emulator connectedDebugAndroidTest passes, including all existing mixed-script pixel assertions at their original strict thresholds.
3. APK assembles as version 0.3.13 / versionCode 20.
4. APK and Android test reports are uploaded from the exact same commit.
5. The APK artifact is downloaded and checked against its SHA-256 metadata.
6. All 0.3.12 defects that are fixed are listed separately from remaining product limitations.
7. Do not label 0.3.13 fully qualified until the emulator suite and APK build are both successful.

## Final update 0.3.14
Reserve the final update for premium UI/UX, finishing the live-preview/customisation interactions, end-to-end supported-format tests, target-device memory checks, regression hardening, final APK validation and release documentation. Do not restart the renderer or reopen already passing 0.3.13 fixes without a reproducible regression.
