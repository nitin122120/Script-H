package com.projectd0x.notebook

import android.app.Dialog
import android.content.Context
import android.graphics.Canvas
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.BitmapDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.*
import java.util.Locale

object NotebookSettingsDialog {
    private val paperPalette = intArrayOf(
        0xFFFFFEF9.toInt(), 0xFFFFFFFF.toInt(), 0xFFF4F0E6.toInt(),
        0xFFE9F3E8.toInt(), 0xFFE8F0FA.toInt(), 0xFFF8E9EA.toInt(),
        0xFF20252B.toInt(), 0xFF111827.toInt()
    )
    private val guidePalette = intArrayOf(
        0xFFB1CADE.toInt(), 0xFF6D9DC5.toInt(), 0xFFB78AA5.toInt(),
        0xFF92AD89.toInt(), 0xFFD28F8F.toInt(), 0xFF808080.toInt(),
        0xFF4B5563.toInt(), 0xFFFFFFFF.toInt()
    )

    fun show(
        context: Context,
        initialStyle: NotebookPageStyle,
        initialFonts: NotebookFontConfig,
        kalamTypeface: Typeface,
        initialLatinChoice: String,
        initialHindiChoice: String,
        initialDocument: NotebookDocument?,
        initialPrintSettings: NotebookPrintSettings,
        onPreviewRequested: (
            NotebookPageStyle,
            NotebookFontConfig,
            NotebookPrintSettings,
            (Bitmap?) -> Unit
        ) -> Unit,
        onApply: (NotebookPageStyle, NotebookFontConfig, String, String, NotebookPrintSettings) -> Unit
    ): Dialog {
        var style = initialStyle
        var printSettings = initialPrintSettings
        var requestDocumentPreview: () -> Unit = {}
        fun effectivePreviewStyle() = effectiveNotebookPageStyle(style, initialDocument)
        D0xDiagnostics.record(
            "NOTEBOOK_SETTINGS_OPENED",
            "template" to initialStyle.template.name,
            "latinTypeface" to initialFonts.latinTypeface.toString(),
            "hindiTypeface" to initialFonts.devanagariTypeface.toString()
        )
        val dialog = Dialog(context)
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(22, 18, 22, 14)
            setBackgroundColor(0xFFF3F0E8.toInt())
        }
        root.addView(TextView(context).apply {
            text = "Notebook settings"
            textSize = 23f
            setTextColor(0xFF20252B.toInt())
            setTypeface(Typeface.DEFAULT, Typeface.BOLD)
        })
        root.addView(TextView(context).apply {
            text = "Choose the paper, guides, spacing and writing fonts."
            textSize = 13f
            setTextColor(0xFF687078.toInt())
            setPadding(0, 3, 0, 12)
        })

        val scroll = ScrollView(context)
        val body = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        scroll.addView(body)
        root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        fun dp(value: Int) = (value * context.resources.displayMetrics.density).toInt()
        fun section(title: String) {
            body.addView(TextView(context).apply {
                text = title.uppercase(Locale.ROOT)
                textSize = 10f
                letterSpacing = 0.10f
                setTextColor(0xFF58748A.toInt())
                setTypeface(Typeface.DEFAULT, Typeface.BOLD)
                setPadding(0, 18, 0, 7)
            })
        }

        val actualPreviewCard = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(13), dp(12), dp(13), dp(12))
            background = GradientDrawable().apply {
                setColor(0xFFFFFFFF.toInt())
                cornerRadius = dp(17).toFloat()
                setStroke(dp(1), 0xFFE6E1D8.toInt())
            }
        }
        actualPreviewCard.addView(TextView(context).apply {
            text = "LIVE DOCUMENT PREVIEW"
            textSize = 10f
            letterSpacing = 0.10f
            setTypeface(Typeface.DEFAULT, Typeface.BOLD)
            setTextColor(0xFF718090.toInt())
        })
        val actualPreviewImage = ImageView(context).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            setBackgroundColor(0xFFF4F0E6.toInt())
            contentDescription = "Actual first page rendered using the current notebook settings"
        }
        actualPreviewCard.addView(actualPreviewImage, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(245)
        ).apply { topMargin = dp(8) })
        val actualPreviewPlaceholder = TextView(context).apply {
            text = if (initialDocument == null) {
                "Import a document to see its rendered page here."
            } else {
                "Rendering the first page with current settings…"
            }
            textSize = 12f
            gravity = Gravity.CENTER
            setTextColor(0xFF7B8791.toInt())
            setPadding(dp(6), dp(7), dp(6), dp(7))
        }
        actualPreviewCard.addView(actualPreviewPlaceholder)
        actualPreviewCard.layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(12) }
        body.addView(actualPreviewCard)

        val preview = PagePreviewView(context, effectivePreviewStyle(), printSettings)
        body.addView(preview, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(145)))

        section("PAGE TEMPLATE")
        val templateNames = listOf("Ruled notebook", "Plain paper", "Dot grid")
        val templateSpinner = Spinner(context).apply {
            adapter = ArrayAdapter(context, android.R.layout.simple_spinner_dropdown_item, templateNames)
            setSelection(style.template.ordinal)
        }
        body.addView(templateSpinner)
        templateSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                style = style.copy(template = NotebookPageTemplate.values()[position])
                D0xDiagnostics.record(
                    "PAGE_TEMPLATE_PREVIEW_SELECTED",
                    "template" to style.template.name,
                    "position" to position
                )
                preview.pageStyle = effectivePreviewStyle()
                preview.invalidate(); requestDocumentPreview()
            }
        }

        fun addColorSection(title: String, palette: IntArray, current: Int, onPick: (Int) -> Unit) {
            section(title)
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            palette.forEach { colour ->
                val chip = View(context).apply {
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.RECTANGLE
                        cornerRadius = dp(7).toFloat()
                        setColor(colour)
                        setStroke(dp(if (colour == current) 3 else 1),
                            if (colour == current) 0xFF2F526F.toInt() else 0xFFB8BEC4.toInt())
                    }
                    contentDescription = String.format("#%06X", 0xFFFFFF and colour)
                    setOnClickListener {
                        onPick(colour)
                        D0xDiagnostics.record(
                            "PAGE_COLOUR_SELECTED",
                            "control" to title,
                            "argb" to colour
                        )
                        preview.pageStyle = effectivePreviewStyle()
                        preview.invalidate(); requestDocumentPreview()
                    }
                }
                row.addView(chip, LinearLayout.LayoutParams(dp(36), dp(32)).apply {
                    rightMargin = dp(6)
                })
            }
            body.addView(HorizontalScrollView(context).apply {
                isHorizontalScrollBarEnabled = false
                addView(
                    row,
                    ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    )
                )
            })

            val customRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val hex = EditText(context).apply {
                hint = "#RRGGBB"
                isSingleLine = true
                setText(String.format("#%06X", 0xFFFFFF and current))
            }
            val applyHex = Button(context).apply {
                text = "Apply"
                isAllCaps = false
            }
            customRow.addView(hex, LinearLayout.LayoutParams(0, dp(48), 1f))
            customRow.addView(applyHex)
            applyHex.setOnClickListener {
                runCatching { Color.parseColor(hex.text.toString().trim()) }
                    .onSuccess {
                        onPick(it)
                        D0xDiagnostics.record(
                            "PAGE_CUSTOM_COLOUR_APPLIED",
                            "control" to title,
                            "argb" to it
                        )
                        preview.pageStyle = effectivePreviewStyle()
                        preview.invalidate(); requestDocumentPreview()
                    }
                    .onFailure { hex.error = "Enter a colour such as #B1CADE" }
            }
            body.addView(customRow)
        }

        addColorSection("PAGE COLOUR", paperPalette, style.backgroundColor) {
            style = style.copy(backgroundColor = it)
        }
        addColorSection("RULER / GRID COLOUR", guidePalette, style.guideColor) {
            style = style.copy(guideColor = it, majorGuideColor = it)
        }

        section("SPACING")
        val initialProfile = initialDocument?.let { calculateDocumentSpacingProfile(it) }
        val autoSpacing = CheckBox(context).apply {
            text = "Automatically adapt spacing to document typography"
            isChecked = style.autoSpacingEnabled
        }
        body.addView(autoSpacing)
        val ruledEffective = effectivePreviewStyle().ruledLineSpacingMm
        val dotEffective = effectivePreviewStyle().dotGridSpacingMm
        val dominantLabel = TextView(context).apply {
            text = initialProfile?.let {
                "Dominant body size: ${"%.1f".format(Locale.ROOT, it.dominantBodyFontSizePt)} pt · Devanagari: ${(it.devanagariCharacterShare * 100).toInt()}%"
            } ?: "Import a document to calculate automatic spacing."
            setTextColor(0xFF687078.toInt())
            textSize = 12f
        }
        body.addView(dominantLabel)
        val ruledLabel = TextView(context).apply {
            text = "Ruled line spacing: ${ruledEffective} mm"
        }
        body.addView(ruledLabel)
        val ruledSeek = SeekBar(context).apply {
            max = 20
            progress = ((style.ruledLineSpacingMm - 4f) * 2f).toInt().coerceIn(0, 20)
        }
        body.addView(ruledSeek)
        val gridLabel = TextView(context).apply {
            text = "Dot grid spacing: ${dotEffective} mm"
        }
        body.addView(gridLabel)
        val gridSeek = SeekBar(context).apply {
            max = 14
            progress = ((style.dotGridSpacingMm - 3f) * 2f).toInt().coerceIn(0, 14)
        }
        body.addView(gridSeek)

        fun refreshSpacingControls() {
            val effective = effectivePreviewStyle()
            ruledLabel.text = "Ruled line spacing: ${effective.ruledLineSpacingMm} mm" +
                if (style.autoSpacingEnabled) " · automatic" else " · manual"
            gridLabel.text = "Dot grid spacing: ${effective.dotGridSpacingMm} mm" +
                if (style.autoSpacingEnabled) " · automatic" else " · manual"
            ruledSeek.isEnabled = !style.autoSpacingEnabled
            gridSeek.isEnabled = !style.autoSpacingEnabled
            preview.pageStyle = effective
            preview.invalidate(); requestDocumentPreview()
        }
        autoSpacing.setOnCheckedChangeListener { _, checked ->
            if (!checked && style.autoSpacingEnabled) {
                // Hand manual mode the currently effective values, so toggling
                // Auto off never causes an unexpected spacing jump.
                val currentEffective = effectiveNotebookPageStyle(style, initialDocument)
                style = style.copy(
                    autoSpacingEnabled = false,
                    ruledLineSpacingMm = currentEffective.ruledLineSpacingMm,
                    dotGridSpacingMm = currentEffective.dotGridSpacingMm
                )
                ruledSeek.progress = ((style.ruledLineSpacingMm - 4f) * 2f).toInt().coerceIn(0, 20)
                gridSeek.progress = ((style.dotGridSpacingMm - 3f) * 2f).toInt().coerceIn(0, 14)
            } else {
                style = style.copy(autoSpacingEnabled = checked)
            }
            D0xDiagnostics.record(
                "AUTOMATIC_SPACING_MODE_CHANGED",
                "enabled" to checked,
                "dominantBodyFontSizePt" to initialProfile?.dominantBodyFontSizePt,
                "ruledSpacingMm" to effectivePreviewStyle().ruledLineSpacingMm,
                "dotGridSpacingMm" to effectivePreviewStyle().dotGridSpacingMm
            )
            refreshSpacingControls()
        }
        ruledSeek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                val value = 4f + progress / 2f
                style = style.copy(autoSpacingEnabled = false, ruledLineSpacingMm = value)
                autoSpacing.isChecked = false
                D0xDiagnostics.record("RULED_SPACING_CHANGED", "spacingMm" to value, "mode" to "manual")
                refreshSpacingControls()
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
            override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
        })
        gridSeek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                val value = 3f + progress / 2f
                style = style.copy(autoSpacingEnabled = false, dotGridSpacingMm = value)
                autoSpacing.isChecked = false
                D0xDiagnostics.record("DOT_GRID_SPACING_CHANGED", "spacingMm" to value, "mode" to "manual")
                refreshSpacingControls()
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
            override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
        })
        refreshSpacingControls()

        section("PRINT LAYOUT")
        val scaleLabel = TextView(context).apply {
            text = "Content scale: ${printSettings.contentScalePercent}% " +
                if (printSettings.contentScalePercent == 100) "· actual size" else "· custom"
            textSize = 12f
        }
        body.addView(scaleLabel)
        body.addView(SeekBar(context).apply {
            max = 20
            progress = ((printSettings.contentScalePercent - 50) / 5).coerceIn(0, 20)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    if (!fromUser) return
                    val value = 50 + progress * 5
                    printSettings = printSettings.copy(contentScalePercent = value)
                    scaleLabel.text = "Content scale: $value%" +
                        if (value == 100) " · actual size" else " · custom"
                    preview.printSettings = printSettings
                    preview.invalidate(); requestDocumentPreview()
                    D0xDiagnostics.record("PRINT_CONTENT_SCALE_CHANGED", "contentScalePercent" to value)
                }
                override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
                override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
            })
        })
        body.addView(TextView(context).apply {
            text = "100% preserves imported point sizes; custom scale adjusts text, margins, guides and embedded image dimensions together."
            textSize = 11f
            setTextColor(0xFF687078.toInt())
        })
        body.addView(TextView(context).apply { text = "Paper size" })
        val paperChoices = NotebookPaperSize.values().toList()
        val paperSpinner = Spinner(context).apply {
            adapter = ArrayAdapter(context, android.R.layout.simple_spinner_dropdown_item, paperChoices.map { it.label })
            setSelection(paperChoices.indexOf(printSettings.paperSize).coerceAtLeast(0))
            onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onNothingSelected(parent: AdapterView<*>?) = Unit
                override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                    printSettings = printSettings.copy(paperSize = paperChoices[position])
                    preview.printSettings = printSettings
                    preview.invalidate(); requestDocumentPreview()
                    D0xDiagnostics.record("PRINT_PAPER_SIZE_PREVIEW_CHANGED", "paperSize" to printSettings.paperSize.name)
                }
            }
        }
        body.addView(paperSpinner)
        body.addView(TextView(context).apply { text = "Orientation" })
        val orientationChoices = NotebookOrientation.values().toList()
        val orientationSpinner = Spinner(context).apply {
            adapter = ArrayAdapter(context, android.R.layout.simple_spinner_dropdown_item, orientationChoices.map { it.label })
            setSelection(orientationChoices.indexOf(printSettings.orientation).coerceAtLeast(0))
            onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onNothingSelected(parent: AdapterView<*>?) = Unit
                override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                    printSettings = printSettings.copy(orientation = orientationChoices[position])
                    preview.printSettings = printSettings
                    preview.invalidate(); requestDocumentPreview()
                    D0xDiagnostics.record("PRINT_ORIENTATION_PREVIEW_CHANGED", "orientation" to printSettings.orientation.name)
                }
            }
        }
        body.addView(orientationSpinner)
        body.addView(TextView(context).apply { text = "Output resolution" })
        val dpiChoices = listOf(150, 300, 600)
        val dpiSpinner = Spinner(context).apply {
            adapter = ArrayAdapter(context, android.R.layout.simple_spinner_dropdown_item, dpiChoices.map {
                if (it == 600) "600 DPI · 16-bit surface · high memory" else "$it DPI"
            })
            setSelection(dpiChoices.indexOf(printSettings.dpi).coerceAtLeast(0))
            onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onNothingSelected(parent: AdapterView<*>?) = Unit
                override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                    printSettings = printSettings.copy(dpi = dpiChoices[position])
                    D0xDiagnostics.record("PRINT_DPI_SELECTED", "dpi" to printSettings.dpi)
                }
            }
        }
        body.addView(dpiSpinner)
        val pageRange = EditText(context).apply {
            hint = "Page range (blank = all), e.g. 1-3,5"
            isSingleLine = true
            setText(printSettings.pageRange)
        }
        body.addView(pageRange)
        val includeGuidesToggle = CheckBox(context).apply {
            text = "Include notebook lines / grid / margin in export"
            isChecked = printSettings.includeNotebookGuides
        }
        body.addView(includeGuidesToggle)
        val paperBackgroundToggle = CheckBox(context).apply {
            text = "Use selected paper background colour"
            isChecked = printSettings.includePaperBackground
        }
        body.addView(paperBackgroundToggle)
        paperBackgroundToggle.setOnCheckedChangeListener { _, checked ->
            printSettings = printSettings.copy(includePaperBackground = checked)
            preview.printSettings = printSettings
            preview.invalidate(); requestDocumentPreview()
            D0xDiagnostics.record("PRINT_PAPER_BACKGROUND_CHANGED", "includePaperBackground" to checked)
        }
        includeGuidesToggle.setOnCheckedChangeListener { _, checked ->
            printSettings = printSettings.copy(includeNotebookGuides = checked)
            preview.printSettings = printSettings
            preview.invalidate(); requestDocumentPreview()
            D0xDiagnostics.record("PRINT_GUIDE_VISIBILITY_CHANGED", "includeGuides" to checked)
        }
        val pageNumbersToggle = CheckBox(context).apply {
            text = "Print page numbers"
            isChecked = printSettings.showPageNumbers
        }
        body.addView(pageNumbersToggle)
        pageNumbersToggle.setOnCheckedChangeListener { _, checked ->
            printSettings = printSettings.copy(showPageNumbers = checked)
            preview.printSettings = printSettings
            preview.invalidate(); requestDocumentPreview()
            D0xDiagnostics.record("PRINT_PAGE_NUMBERS_CHANGED", "enabled" to checked)
        }
        val printWarning = TextView(context).apply {
            text = "600 DPI retains full pixel dimensions but uses a 16-bit opaque page surface to halve bitmap memory. It remains the highest memory setting."
            textSize = 12f
            setTextColor(0xFF8A5A24.toInt())
        }
        body.addView(printWarning)

        section("MARGINS")
        fun addMarginControl(label: String, initial: Float, onChange: (Float) -> Unit) {
            val valueLabel = TextView(context).apply {
                text = "$label: ${"%.1f".format(Locale.ROOT, initial)} mm"
                textSize = 12f
            }
            body.addView(valueLabel)
            body.addView(SeekBar(context).apply {
                max = 90
                progress = ((initial - 5f) * 2f).toInt().coerceIn(0, 90)
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                        if (!fromUser) return
                        val value = 5f + progress / 2f
                        onChange(value)
                        valueLabel.text = "$label: ${"%.1f".format(Locale.ROOT, value)} mm"
                        preview.pageStyle = effectivePreviewStyle()
                        preview.invalidate(); requestDocumentPreview()
                    }
                    override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
                    override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
                })
            })
        }
        addMarginControl("Left margin", style.leftMarginMm) { style = style.copy(leftMarginMm = it) }
        addMarginControl("Right margin", style.rightMarginMm) { style = style.copy(rightMarginMm = it) }
        addMarginControl("Top margin", style.topMarginMm) { style = style.copy(topMarginMm = it) }
        addMarginControl("Bottom margin", style.bottomMarginMm) { style = style.copy(bottomMarginMm = it) }
        val marginToggle = CheckBox(context).apply {
            text = "Show left margin line"
            isChecked = style.showMarginLine
        }
        body.addView(marginToggle)
        marginToggle.setOnCheckedChangeListener { _, checked ->
            style = style.copy(showMarginLine = checked)
            D0xDiagnostics.record("MARGIN_LINE_VISIBILITY_CHANGED", "visible" to checked)
            preview.pageStyle = effectivePreviewStyle()
            preview.invalidate(); requestDocumentPreview()
        }

        section("HANDWRITING FONTS")
        body.addView(TextView(context).apply { text = "Latin font" })
        val latinChoices = listOf("Kalam handwriting", "Sans serif", "Serif", "Monospace")
        val latinSpinner = Spinner(context).apply {
            adapter = ArrayAdapter(context, android.R.layout.simple_spinner_dropdown_item, latinChoices)
            setSelection(latinChoices.indexOf(initialLatinChoice).let { if (it < 0) 0 else it })
        }
        body.addView(latinSpinner)
        body.addView(TextView(context).apply {
            text = "Hindi / Devanagari font"
            setPadding(0, 8, 0, 0)
        })
        val hindiChoices = listOf("Kalam handwriting", "System sans serif", "System serif", "Monospace")
        val hindiSpinner = Spinner(context).apply {
            adapter = ArrayAdapter(context, android.R.layout.simple_spinner_dropdown_item, hindiChoices)
            setSelection(hindiChoices.indexOf(initialHindiChoice).let { if (it < 0) 0 else it })
        }
        body.addView(hindiSpinner)

        fun currentPreviewFonts(): NotebookFontConfig {
            val latinChoice = latinSpinner.selectedItem?.toString() ?: initialLatinChoice
            val hindiChoice = hindiSpinner.selectedItem?.toString() ?: initialHindiChoice
            val latinFace = when (latinChoice) {
                "Sans serif" -> Typeface.create("sans-serif", Typeface.NORMAL)
                "Serif" -> Typeface.create("serif", Typeface.NORMAL)
                "Monospace" -> Typeface.create("monospace", Typeface.NORMAL)
                else -> kalamTypeface
            }
            val hindiFace = resolveHindiTypefaceChoice(hindiChoice, kalamTypeface)
            return NotebookFontConfig(latinFace, hindiFace, initialFonts.devanagariLocaleTag)
        }

        var previewRequestId = 0
        var previewDismissed = false
        var displayedPreviewBitmap: Bitmap? = null
        requestDocumentPreview = {
            val requestId = ++previewRequestId
            val effectiveStyle = effectivePreviewStyle()
            val fontConfig = currentPreviewFonts()
            val previewSettings = printSettings.copy(dpi = 150, pageRange = "")
            actualPreviewPlaceholder.text = if (initialDocument == null) {
                "Import a document to preview its rendered page."
            } else {
                "Updating document preview…"
            }
            actualPreviewPlaceholder.visibility = View.VISIBLE
            onPreviewRequested(effectiveStyle, fontConfig, previewSettings) { bitmap ->
                if (previewDismissed || requestId != previewRequestId) {
                    if (bitmap != null && bitmap !== displayedPreviewBitmap && !bitmap.isRecycled) bitmap.recycle()
                } else if (bitmap != null) {
                    val old = displayedPreviewBitmap
                    displayedPreviewBitmap = bitmap
                    actualPreviewImage.setImageBitmap(bitmap)
                    actualPreviewPlaceholder.visibility = View.GONE
                    if (old != null && old !== bitmap && !old.isRecycled) old.recycle()
                    D0xDiagnostics.record(
                        "SETTINGS_DOCUMENT_PREVIEW_UPDATED",
                        "requestId" to requestId,
                        "widthPx" to bitmap.width,
                        "heightPx" to bitmap.height,
                        "dpi" to 150,
                        "template" to effectiveStyle.template.name
                    )
                } else {
                    actualPreviewPlaceholder.text = if (initialDocument == null) {
                        "Import a document to see the actual notebook page."
                    } else {
                        "Preview unavailable. The current settings can still be saved."
                    }
                    actualPreviewPlaceholder.visibility = View.VISIBLE
                    D0xDiagnostics.record(
                        "SETTINGS_DOCUMENT_PREVIEW_EMPTY",
                        "requestId" to requestId,
                        "documentLoaded" to (initialDocument != null)
                    )
                }
            }
        }
        latinSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                requestDocumentPreview()
            }
        }
        hindiSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                requestDocumentPreview()
            }
        }

        val footer = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            setPadding(0, dp(8), 0, 0)
        }
        val cancel = Button(context).apply {
            text = "Cancel"
            isAllCaps = false
            setTextColor(0xFF304456.toInt())
            background = GradientDrawable().apply {
                setColor(0xFFFFFFFF.toInt())
                cornerRadius = dp(14).toFloat()
                setStroke(dp(1), 0xFFD9DDE0.toInt())
            }
            setPadding(dp(18), dp(10), dp(18), dp(10))
        }
        val save = Button(context).apply {
            text = "Save settings"
            isAllCaps = false
            setTypeface(Typeface.DEFAULT, Typeface.BOLD)
            setTextColor(Color.WHITE)
            background = GradientDrawable().apply {
                setColor(0xFF244F70.toInt())
                cornerRadius = dp(14).toFloat()
            }
            setPadding(dp(18), dp(10), dp(18), dp(10))
        }
        footer.addView(cancel, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, dp(48)
        ).apply { rightMargin = dp(8) })
        footer.addView(save, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, dp(48)
        ))
        root.addView(footer)

        dialog.setContentView(root)
        dialog.setOnShowListener {
            dialog.window?.setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT)
            requestDocumentPreview()
        }
        dialog.setOnDismissListener {
            previewDismissed = true
            previewRequestId++
            actualPreviewImage.setImageDrawable(null)
            val old = displayedPreviewBitmap
            displayedPreviewBitmap = null
            if (old != null && !old.isRecycled) old.recycle()
        }
        cancel.setOnClickListener { dialog.dismiss() }
        save.setOnClickListener {
            val latinChoice = latinSpinner.selectedItem?.toString() ?: latinChoices[0]
            val hindiChoice = hindiSpinner.selectedItem?.toString() ?: hindiChoices[0]
            val requestedPageRange = pageRange.text.toString().trim()
            runCatching { parsePageRange(requestedPageRange) }.onFailure {
                pageRange.error = it.message ?: "Invalid page range"
                return@setOnClickListener
            }
            printSettings = NotebookPrintSettings(
                paperSize = paperChoices.getOrElse(paperSpinner.selectedItemPosition) { NotebookPaperSize.A4 },
                orientation = orientationChoices.getOrElse(orientationSpinner.selectedItemPosition) { NotebookOrientation.PORTRAIT },
                dpi = dpiChoices.getOrElse(dpiSpinner.selectedItemPosition) { 300 },
                pageRange = requestedPageRange,
                contentScalePercent = printSettings.contentScalePercent,
                includeNotebookGuides = includeGuidesToggle.isChecked,
                includePaperBackground = paperBackgroundToggle.isChecked,
                showPageNumbers = pageNumbersToggle.isChecked
            )
            val latinFace = when (latinChoice) {
                "Sans serif" -> Typeface.create("sans-serif", Typeface.NORMAL)
                "Serif" -> Typeface.create("serif", Typeface.NORMAL)
                "Monospace" -> Typeface.create("monospace", Typeface.NORMAL)
                else -> kalamTypeface
            }
            val hindiFace = resolveHindiTypefaceChoice(hindiChoice, kalamTypeface)
            D0xDiagnostics.record(
                "NOTEBOOK_SETTINGS_SAVE_CONFIRMED",
                "template" to style.template.name,
                "autoSpacingEnabled" to style.autoSpacingEnabled,
                "ruledSpacingMm" to effectivePreviewStyle().ruledLineSpacingMm,
                "dotGridSpacingMm" to effectivePreviewStyle().dotGridSpacingMm,
                "paperSize" to printSettings.paperSize.name,
                "orientation" to printSettings.orientation.name,
                "dpi" to printSettings.dpi,
                "pageRange" to printSettings.pageRange,
                "contentScalePercent" to printSettings.contentScalePercent,
                "includeNotebookGuides" to printSettings.includeNotebookGuides,
                "includePaperBackground" to printSettings.includePaperBackground,
                "showPageNumbers" to printSettings.showPageNumbers,
                "showMarginLine" to style.showMarginLine,
                "latinFont" to latinChoice,
                "hindiFont" to hindiChoice
            )
            onApply(
                style,
                NotebookFontConfig(latinFace, hindiFace, initialFonts.devanagariLocaleTag),
                latinChoice,
                hindiChoice,
                printSettings
            )
            dialog.dismiss()
        }
        dialog.show()
        return dialog
    }

    private class PagePreviewView(
        context: Context,
        initialStyle: NotebookPageStyle,
        initialPrintSettings: NotebookPrintSettings
    ) : View(context) {
        var pageStyle: NotebookPageStyle = initialStyle
        var printSettings: NotebookPrintSettings = initialPrintSettings
        private val thin = Paint(Paint.ANTI_ALIAS_FLAG)
        private val major = Paint(Paint.ANTI_ALIAS_FLAG)
        private val margin = Paint(Paint.ANTI_ALIAS_FLAG)

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val pageHeight = (height - 16f).coerceAtLeast(1f)
            val pageWidth = pageHeight * printSettings.pageWidthMm / printSettings.pageHeightMm
            val pageLeft = (width - pageWidth) / 2f
            val page = android.graphics.RectF(pageLeft, 8f, pageLeft + pageWidth, 8f + pageHeight)
            val paper = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = if (printSettings.includePaperBackground) pageStyle.backgroundColor else Color.WHITE }
            canvas.drawRoundRect(page, 8f, 8f, paper)

            val scaleX = page.width() / printSettings.pageWidthMm
            val scaleY = page.height() / printSettings.pageHeightMm
            val contentScale = printSettings.contentScalePercent / 100f
            val left = page.left + pageStyle.leftMarginMm * scaleX * contentScale
            val right = page.right - pageStyle.rightMarginMm * scaleX * contentScale
            val top = page.top + pageStyle.topMarginMm * scaleY * contentScale
            val bottom = page.bottom - pageStyle.bottomMarginMm * scaleY * contentScale
            thin.color = pageStyle.guideColor
            thin.strokeWidth = 1f
            major.color = pageStyle.majorGuideColor
            major.strokeWidth = 1.6f

            if (printSettings.includeNotebookGuides) when (pageStyle.template) {
                NotebookPageTemplate.PLAIN -> Unit
                NotebookPageTemplate.RULED -> {
                    val step = (pageStyle.ruledLineSpacingMm * scaleY * contentScale).coerceAtLeast(1f)
                    var y = top
                    while (y <= bottom) { canvas.drawLine(left, y, right, y, thin); y += step }
                }
                NotebookPageTemplate.DOT_GRID -> {
                    val stepX = (pageStyle.dotGridSpacingMm * scaleX * contentScale).coerceAtLeast(1f)
                    val stepY = (pageStyle.dotGridSpacingMm * scaleY * contentScale).coerceAtLeast(1f)
                    val dots = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = pageStyle.guideColor }
                    var y = top
                    while (y <= bottom) {
                        var x = left
                        while (x <= right) { canvas.drawCircle(x, y, 1.1f, dots); x += stepX }
                        y += stepY
                    }
                }
            }
            if (pageStyle.showMarginLine && printSettings.includeNotebookGuides) {
                margin.color = pageStyle.marginColor
                margin.strokeWidth = 1.4f
                val marginX = left - 2.03f * scaleX
                canvas.drawLine(marginX, top, marginX, bottom, margin)
            }
            if (printSettings.showPageNumbers) {
                val pageNumberPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = resolveDefaultInkColor(if (printSettings.includePaperBackground) pageStyle.backgroundColor else Color.WHITE)
                    textSize = 8f
                    textAlign = Paint.Align.CENTER
                }
                canvas.drawText("1", page.centerX(), page.bottom - (7f * context.resources.displayMetrics.density), pageNumberPaint)
            }
        }
    }
}
