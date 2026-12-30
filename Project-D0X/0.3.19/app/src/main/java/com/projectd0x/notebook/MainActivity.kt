package com.projectd0x.notebook

import androidx.activity.ComponentActivity
import android.app.AlertDialog
import android.content.Intent
import android.net.Uri
import android.graphics.Typeface
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.view.Gravity
import android.os.Bundle
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import android.os.SystemClock
import android.os.Debug
import android.view.ViewGroup
import android.widget.*
import android.graphics.drawable.BitmapDrawable
import androidx.activity.result.contract.ActivityResultContracts
import java.io.File
import java.io.FileOutputStream
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipInputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import org.json.JSONObject

class MainActivity : ComponentActivity() {
    private companion object {
        const val APP_VERSION = "0.3.19"
        const val MAX_IMPORT_BYTES = 64 * 1024 * 1024
        private val EXPORT_EXECUTOR = Executors.newSingleThreadExecutor { task ->
            Thread(task, "ProjectD0X-Export").apply { isDaemon = true }
        }
        private val PREVIEW_EXECUTOR = Executors.newSingleThreadExecutor { task ->
            Thread(task, "ProjectD0X-Preview").apply { isDaemon = true }
        }
        private val IMPORT_EXECUTOR = Executors.newSingleThreadExecutor { task ->
            Thread(task, "ProjectD0X-Import").apply { isDaemon = true }
        }
    }
    private var importInProgress = false
    private var importGeneration = 0
    @Volatile private var settingsPreviewGeneration = 0
    private var workspaceProgress: ProgressBar? = null
    private var documentPreviewPlaceholder: TextView? = null
    private var sourceDocument: NotebookDocument? = null
    private var sourceName = "No document selected"
    private lateinit var status: TextView
    private var documentSummary: TextView? = null
    private var pageStylePreview: PageStylePreviewView? = null
    private var documentPreviewView: ImageView? = null
    @Volatile private var previewGeneration = 0
    private lateinit var handwritingTypeface: Typeface
    private lateinit var notebookFonts: NotebookFontConfig
    private var notebookPageStyle = NotebookPageStyle.ruled()
    private var printSettings = NotebookPrintSettings()
    private var latinFontChoice = "Kalam handwriting"
    private var hindiFontChoice = "Kalam handwriting"
    private var exportInProgress = false

    private fun postExportStatus(message: String) {
        runOnUiThread {
            if (!isFinishing && !isDestroyed) {
                status.text = message
                workspaceProgress?.visibility = if (
                    message.startsWith("Rendering") || message.startsWith("Preparing") ||
                    message.startsWith("Saving")
                ) View.VISIBLE else View.GONE
            }
        }
    }

    private fun copyCompletedExport(tempFile: File, destination: Uri) {
        val output = contentResolver.openOutputStream(destination)
            ?: error("Cannot open export destination")
        output.use { target ->
            tempFile.inputStream().use { source -> source.copyTo(target) }
            target.flush()
        }
    }

    private val openDocument = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            D0xDiagnostics.record(
                "DOCUMENT_URI_SELECTED",
                "scheme" to uri.scheme,
                "displayName" to runCatching { queryName(uri) }.getOrDefault("unknown")
            )
            loadDocument(uri)
        } else D0xDiagnostics.record("DOCUMENT_PICKER_CANCELLED")
    }
    private val createPdf = registerForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")) { uri ->
        if (uri != null) {
            D0xDiagnostics.record("PDF_DESTINATION_SELECTED", "destination" to uri.lastPathSegment)
            exportPdf(uri)
        } else D0xDiagnostics.record("PDF_DESTINATION_PICKER_CANCELLED")
    }
    private val createImagesZip = registerForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        if (uri != null) {
            D0xDiagnostics.record("PNG_ZIP_DESTINATION_SELECTED", "destination" to uri.lastPathSegment)
            exportImagesZip(uri)
        } else D0xDiagnostics.record("PNG_ZIP_DESTINATION_PICKER_CANCELLED")
    }
    private val createDiagnosticBundle =
        registerForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
            if (uri != null) {
                runCatching {
                    val state = buildDiagnosticState()
                    contentResolver.openOutputStream(uri)?.use { output ->
                        D0xDiagnostics.exportBundle(this, output, state)
                    } ?: error("Cannot open diagnostic bundle destination")
                    status.text = "Complete diagnostic bundle exported."
                    D0xDiagnostics.record("DIAGNOSTIC_BUNDLE_EXPORT_SUCCESS", "destination" to uri.lastPathSegment)
                }.onFailure {
                    status.text = "Diagnostic export failed: " + it.message
                    D0xDiagnostics.recordFailure("DIAGNOSTIC_BUNDLE_EXPORT_ERROR", it)
                }
            } else D0xDiagnostics.record("DIAGNOSTIC_BUNDLE_EXPORT_CANCELLED")
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.statusBarColor = 0x00000000
        window.navigationBarColor = 0x00000000
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = true
            isAppearanceLightNavigationBars = true
        }
        D0xDiagnostics.initialize(this, APP_VERSION)
        log("APP_START", "Project D0X " + APP_VERSION + " started")
        handwritingTypeface = runCatching {
            Typeface.createFromAsset(assets, "kalam_regular.ttf")
        }.getOrElse {
            log("FONT_FALLBACK", it.message ?: "Unable to load bundled Kalam font")
            Typeface.create("sans-serif", Typeface.NORMAL)
        }
        notebookFonts = NotebookFontConfig.withKalamForBothScripts(handwritingTypeface)
        restoreUserSettings()
        buildScreen()
    }

    private fun buildScreen() {
        val density = resources.displayMetrics.density
        fun dp(value: Int) = (value * density).toInt()
        fun label(value: String) = TextView(this).apply {
            text = value
            textSize = 11f
            letterSpacing = 0.10f
            setTextColor(0xFF78828C.toInt())
            setTypeface(Typeface.DEFAULT, Typeface.BOLD)
        }
        fun heading(value: String, size: Float = 21f) = TextView(this).apply {
            text = value
            textSize = size
            setTextColor(0xFF202A34.toInt())
            setTypeface(Typeface.DEFAULT, Typeface.BOLD)
        }
        fun card(backgroundColor: Int = 0xFFFFFFFF.toInt()) = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(17), dp(18), dp(17))
            background = GradientDrawable().apply {
                setColor(backgroundColor)
                cornerRadius = dp(22).toFloat()
                setStroke(dp(1), 0xFFE5E1D9.toInt())
            }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(14) }
        }
        fun spacer(height: Int) = View(this).apply {
            layoutParams = LinearLayout.LayoutParams(1, dp(height))
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(18), dp(18), dp(28))
            setBackgroundColor(0xFFF3F0E8.toInt())
        }

        val brandRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val brandMark = TextView(this).apply {
            text = "D0X"
            textSize = 17f
            setTypeface(Typeface.DEFAULT, Typeface.BOLD)
            setTextColor(0xFFFFFFFF.toInt())
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                setColor(0xFF244F70.toInt())
                cornerRadius = dp(13).toFloat()
            }
        }
        brandRow.addView(brandMark, LinearLayout.LayoutParams(dp(54), dp(46)))
        val brandText = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(11), 0, 0, 0)
            addView(TextView(this@MainActivity).apply {
                text = "NOTEBOOK STUDIO"
                textSize = 11f
                letterSpacing = 0.15f
                setTextColor(0xFF405D73.toInt())
                setTypeface(Typeface.DEFAULT, Typeface.BOLD)
            })
            addView(TextView(this@MainActivity).apply {
                text = "Offline document workspace"
                textSize = 12f
                setTextColor(0xFF77818A.toInt())
            })
        }
        brandRow.addView(brandText, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val offlineBadge = TextView(this).apply {
            text = "OFFLINE"
            textSize = 10f
            letterSpacing = 0.06f
            setTextColor(0xFF2D6854.toInt())
            setPadding(dp(11), dp(8), dp(11), dp(8))
            background = GradientDrawable().apply {
                setColor(0xFFE1EEE6.toInt())
                cornerRadius = dp(30).toFloat()
            }
        }
        brandRow.addView(offlineBadge)
        root.addView(brandRow)
        root.addView(spacer(23))

        root.addView(heading("Make room for\nyour ideas.", 31f))
        root.addView(spacer(7))
        root.addView(TextView(this).apply {
            text = "Turn your documents into beautifully styled notebook pages."
            textSize = 14f
            setTextColor(0xFF64717D.toInt())
        })
        root.addView(spacer(20))

        val documentCard = card()
        documentCard.addView(label("YOUR DOCUMENT"))
        val documentSummaryView = heading("No document imported", 18f).apply {
            setPadding(0, dp(8), 0, dp(3))
        }
        documentSummary = documentSummaryView
        documentCard.addView(documentSummaryView)
        status = TextView(this).apply {
            text = "Import a DOCX, TXT or RTF document to begin."
            textSize = 12f
            setTextColor(0xFF77818A.toInt())
        }
        documentCard.addView(status)
        workspaceProgress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            isIndeterminate = true
            visibility = View.GONE
        }
        documentCard.addView(workspaceProgress, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(3)
        ).apply { topMargin = dp(10) })
        val documentPreviewImage = ImageView(this).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            setBackgroundColor(0xFFF5F2EA.toInt())
            contentDescription = "Live first-page notebook preview"
        }
        documentPreviewView = documentPreviewImage
        documentCard.addView(documentPreviewImage, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(270)
        ).apply { topMargin = dp(12) })
        val documentPreviewEmptyState = TextView(this).apply {
            text = "Your first page will appear here"
            gravity = Gravity.CENTER
            textSize = 12f
            setTextColor(0xFF8A949D.toInt())
            setPadding(dp(10), dp(8), dp(10), dp(8))
        }
        documentPreviewPlaceholder = documentPreviewEmptyState
        documentCard.addView(documentPreviewEmptyState)
        documentCard.addView(TextView(this).apply {
            text = "LIVE PREVIEW  ·  PRODUCTION RENDERER  ·  150 DPI THUMBNAIL"
            textSize = 9f
            letterSpacing = 0.07f
            setTextColor(0xFF82909A.toInt())
            setPadding(0, dp(9), 0, 0)
        })
        root.addView(documentCard)

        root.addView(actionButton("＋   Import a document", primary = true) {
            if (importInProgress) status.text = "An import is already in progress."
            else {
                log("IMPORT_PICKER", "Opening document picker")
                openDocument.launch(arrayOf(
                    "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
                    "application/vnd.google-apps.document",
                    "application/msword",
                    "text/plain",
                    "application/rtf",
                    "text/rtf",
                    "application/octet-stream"
                ))
            }
        })
        root.addView(spacer(5))

        val customizeRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val customize = actionButton("Customize notebook") { showNotebookSettings() }
        val export = actionButton("Export PDF") {
            if (sourceDocument == null) status.text = "Import a document first."
            else if (importInProgress) status.text = "Wait for the import to finish."
            else createPdf.launch(defaultPdfName())
        }
        customizeRow.addView(customize, LinearLayout.LayoutParams(0, dp(54), 1f).apply {
            rightMargin = dp(7)
        })
        customizeRow.addView(export, LinearLayout.LayoutParams(0, dp(54), 1f).apply {
            leftMargin = dp(7)
        })
        root.addView(customizeRow)
        root.addView(spacer(9))

        val pageCard = card(0xFFFAF8F3.toInt())
        pageCard.addView(label("PAPER & PRINT"))
        pageCard.addView(heading("Your page, your way.", 18f).apply {
            setPadding(0, dp(7), 0, dp(4))
        })
        pageStylePreview = PageStylePreviewView()
        pageCard.addView(pageStylePreview, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(205)
        ).apply { topMargin = dp(8) })
        pageCard.addView(TextView(this).apply {
            text = "${notebookPageStyle.template.name.replace('_', ' ')}  ·  " +
                "${printSettings.paperSize.label}  ·  ${printSettings.dpi} DPI"
            textSize = 12f
            setTextColor(0xFF6B7883.toInt())
            setPadding(0, dp(8), 0, 0)
        })
        root.addView(pageCard)

        val exportCard = card()
        exportCard.addView(label("MORE WAYS TO EXPORT"))
        exportCard.addView(actionButton("Export pages as PNG archive") {
            if (sourceDocument == null) status.text = "Import a document first."
            else if (importInProgress) status.text = "Wait for the import to finish."
            else createImagesZip.launch(defaultPngZipName())
        })
        root.addView(exportCard)

        val supportCard = card(0xFFF8F6F0.toInt())
        supportCard.addView(label("SUPPORT & DIAGNOSTICS"))
        supportCard.addView(actionButton("Diagnostic centre") { showDiagnosticCenter() })
        supportCard.addView(actionButton("Export diagnostic bundle") { exportDiagnostics() })
        supportCard.addView(actionButton("Clear current document") {
            if (exportInProgress || importInProgress) {
                status.text = "Finish the current operation before clearing the document."
                D0xDiagnostics.record("DOCUMENT_CLEAR_BLOCKED_DURING_OPERATION")
            } else {
                releaseDocument()
                sourceName = "No document selected"
                status.text = "Document cleared. The source file was not modified."
                refreshWorkspaceSurface()
                log("DOCUMENT_CLEARED", "In-memory document cleared")
            }
        })
        root.addView(supportCard)

        root.addView(TextView(this).apply {
            text = "PROJECT D0X  $APP_VERSION  ·  KALAM + DEVANAGARI  ·  LOCAL PROCESSING"
            textSize = 9f
            letterSpacing = 0.07f
            gravity = Gravity.CENTER
            setTextColor(0xFF89929A.toInt())
            setPadding(0, dp(6), 0, dp(9))
        })

        val scrollView = ScrollView(this).apply {
            isFillViewport = true
            addView(root)
        }
        val basePaddingLeft = scrollView.paddingLeft
        val basePaddingTop = scrollView.paddingTop
        val basePaddingRight = scrollView.paddingRight
        val basePaddingBottom = scrollView.paddingBottom
        ViewCompat.setOnApplyWindowInsetsListener(scrollView) { view, windowInsets ->
            val safeInsets = windowInsets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            view.setPadding(
                basePaddingLeft + safeInsets.left,
                basePaddingTop + safeInsets.top,
                basePaddingRight + safeInsets.right,
                basePaddingBottom + safeInsets.bottom
            )
            windowInsets
        }
        setContentView(scrollView)
        ViewCompat.requestApplyInsets(scrollView)
        refreshWorkspaceSurface()
    }

    private fun refreshWorkspaceSurface() {
        val document = sourceDocument
        documentSummary?.text = if (document == null) "No document imported" else sourceName
        pageStylePreview?.pageStyle = effectiveNotebookPageStyle(notebookPageStyle, document)
        pageStylePreview?.printSettings = printSettings
        pageStylePreview?.invalidate()

        documentPreviewPlaceholder?.visibility = if (document == null) View.VISIBLE else View.GONE
        val view = documentPreviewView ?: return
        val generation = ++previewGeneration
        if (document == null) {
            val old = (view.drawable as? BitmapDrawable)?.bitmap
            view.setImageDrawable(null)
            if (old != null && !old.isRecycled) old.recycle()
            return
        }
        val fonts = notebookFonts
        val style = notebookPageStyle
        val previewPrintSettings = printSettings.copy(dpi = 150, pageRange = "")
        D0xDiagnostics.record(
            "DOCUMENT_PREVIEW_REQUESTED",
            "generation" to generation,
            "sourceName" to sourceName,
            "dpi" to 150
        )
        PREVIEW_EXECUTOR.execute {
            if (generation != previewGeneration) {
                D0xDiagnostics.record(
                    "DOCUMENT_PREVIEW_SKIPPED_STALE",
                    "generation" to generation,
                    "currentGeneration" to previewGeneration
                )
                return@execute
            }
            val rendered = runCatching {
                NotebookRenderer.renderFirstPagePreview(
                    document, fonts, style, previewPrintSettings, maxPreviewWidthPx = 520
                )
            }.getOrElse {
                D0xDiagnostics.recordFailure(
                    "DOCUMENT_PREVIEW_RENDER_FAILED",
                    it,
                    "sourceName" to sourceName,
                    "generation" to generation
                )
                null
            }
            runOnUiThread {
                val target = documentPreviewView
                if (target == null || generation != previewGeneration || isFinishing || isDestroyed) {
                    rendered?.recycle()
                } else if (rendered != null) {
                    val old = (target.drawable as? BitmapDrawable)?.bitmap
                    target.setImageBitmap(rendered)
                    documentPreviewPlaceholder?.visibility = View.GONE
                    if (old != null && old !== rendered && !old.isRecycled) old.recycle()
                    D0xDiagnostics.record(
                        "DOCUMENT_PREVIEW_UPDATED",
                        "generation" to generation,
                        "widthPx" to rendered.width,
                        "heightPx" to rendered.height,
                        "dpi" to 150
                    )
                } else {
                    documentPreviewPlaceholder?.visibility = View.VISIBLE
                    documentPreviewPlaceholder?.text = "Preview could not be rendered. Check diagnostics."
                }
            }
        }
    }

    private fun requestSettingsPreview(
        style: NotebookPageStyle,
        fonts: NotebookFontConfig,
        settings: NotebookPrintSettings,
        onReady: (Bitmap?) -> Unit
    ) {
        val document = sourceDocument
        val generation = ++settingsPreviewGeneration
        if (document == null) {
            onReady(null)
            return
        }
        val previewSettings = settings.copy(dpi = 150, pageRange = "")
        D0xDiagnostics.record(
            "SETTINGS_DOCUMENT_PREVIEW_REQUESTED",
            "generation" to generation,
            "template" to style.template.name,
            "dpi" to 150
        )
        PREVIEW_EXECUTOR.execute {
            if (generation != settingsPreviewGeneration) {
                D0xDiagnostics.record(
                    "SETTINGS_PREVIEW_SKIPPED_STALE",
                    "generation" to generation,
                    "currentGeneration" to settingsPreviewGeneration
                )
                return@execute
            }
            val bitmap = runCatching {
                NotebookRenderer.renderFirstPagePreview(
                    document, fonts, style, previewSettings, maxPreviewWidthPx = 560
                )
            }.getOrElse {
                D0xDiagnostics.recordFailure("SETTINGS_DOCUMENT_PREVIEW_FAILED", it, "generation" to generation)
                null
            }
            runOnUiThread {
                if (generation != settingsPreviewGeneration || isFinishing || isDestroyed) {
                    bitmap?.recycle()
                } else {
                    onReady(bitmap)
                }
            }
        }
    }

    private inner class PageStylePreviewView : View(this@MainActivity) {
        var pageStyle: NotebookPageStyle = notebookPageStyle
        var printSettings: NotebookPrintSettings = this@MainActivity.printSettings
        private val paperPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val guidePaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val marginPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG)

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val pageRatio = printSettings.pageWidthMm / printSettings.pageHeightMm
            val maxHeight = height * 0.94f
            val pageHeight = minOf(maxHeight, width / pageRatio)
            val pageWidth = pageHeight * pageRatio
            val left = (width - pageWidth) / 2f
            val top = (height - pageHeight) / 2f
            val page = RectF(left, top, left + pageWidth, top + pageHeight)
            paperPaint.color = if (printSettings.includePaperBackground) pageStyle.backgroundColor else 0xFFFFFFFF.toInt()
            canvas.drawRoundRect(page, dp(6).toFloat(), dp(6).toFloat(), paperPaint)

            val scaleX = pageWidth / printSettings.pageWidthMm
            val scaleY = pageHeight / printSettings.pageHeightMm
            val contentScale = printSettings.contentScalePercent / 100f
            val contentLeft = left + pageStyle.leftMarginMm * scaleX * contentScale
            val contentRight = left + pageWidth - pageStyle.rightMarginMm * scaleX * contentScale
            val contentTop = top + pageStyle.topMarginMm * scaleY * contentScale
            val contentBottom = top + pageHeight - pageStyle.bottomMarginMm * scaleY * contentScale
            guidePaint.color = pageStyle.guideColor
            guidePaint.strokeWidth = 1f
            if (printSettings.includeNotebookGuides) when (pageStyle.template) {
                NotebookPageTemplate.PLAIN -> Unit
                NotebookPageTemplate.RULED -> {
                    val pitch = pageStyle.ruledLineSpacingMm * scaleY * contentScale
                    var y = contentTop
                    while (y < contentBottom) {
                        canvas.drawLine(contentLeft, y, contentRight, y, guidePaint)
                        y += pitch.coerceAtLeast(1f)
                    }
                }
                NotebookPageTemplate.DOT_GRID -> {
                    val pitchX = pageStyle.dotGridSpacingMm * scaleX * contentScale
                    val pitchY = pageStyle.dotGridSpacingMm * scaleY * contentScale
                    var y = contentTop
                    while (y < contentBottom) {
                        var x = contentLeft
                        while (x < contentRight) {
                            canvas.drawCircle(x, y, 1.2f, guidePaint)
                            x += pitchX.coerceAtLeast(1f)
                        }
                        y += pitchY.coerceAtLeast(1f)
                    }
                }
            }
            if (pageStyle.showMarginLine && printSettings.includeNotebookGuides) {
                marginPaint.color = pageStyle.marginColor
                marginPaint.strokeWidth = 1.3f
                canvas.drawLine(contentLeft - 2f * scaleX, contentTop, contentLeft - 2f * scaleX, contentBottom, marginPaint)
            }
            textPaint.color = resolveDefaultInkColor(if (printSettings.includePaperBackground) pageStyle.backgroundColor else 0xFFFFFFFF.toInt())
            textPaint.strokeWidth = 1.4f
            textPaint.strokeCap = Paint.Cap.ROUND
            val linePitch = when (pageStyle.template) {
                NotebookPageTemplate.RULED -> pageStyle.ruledLineSpacingMm * scaleY
                NotebookPageTemplate.DOT_GRID -> pageStyle.dotGridSpacingMm * scaleY
                NotebookPageTemplate.PLAIN -> 10f
            }.coerceAtLeast(7f)
            val sampleStart = contentTop + linePitch * 1.1f
            for (i in 0..6) {
                val y = sampleStart + i * linePitch
                if (y < contentBottom) {
                    val end = contentLeft + (contentRight - contentLeft) * (0.48f + (i % 3) * 0.16f)
                    canvas.drawLine(contentLeft, y, end, y, textPaint)
                }
            }
            if (printSettings.showPageNumbers) {
                textPaint.textSize = 9f
                textPaint.textAlign = Paint.Align.CENTER
                canvas.drawText("1", page.centerX(), contentBottom + 16f, textPaint)
                textPaint.textAlign = Paint.Align.LEFT
            }
        }

        private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
    }

    private fun restoreUserSettings() {
        val prefs = getSharedPreferences("project_d0x_settings", MODE_PRIVATE)
        val savedTemplate = prefs.getString("page_template", "RULED")
        val template = migrateNotebookPageTemplate(savedTemplate)
        if (savedTemplate != template.name) {
            prefs.edit().putString("page_template", template.name).apply()
        }
        notebookPageStyle = runCatching {
            NotebookPageStyle(
                template = template,
                backgroundColor = prefs.getInt("page_color", 0xFFFFFEF9.toInt()),
                guideColor = prefs.getInt("guide_color", 0xFFB1CADE.toInt()),
                majorGuideColor = prefs.getInt("major_guide_color", 0xFF8FAFC8.toInt()),
                marginColor = prefs.getInt("margin_color", 0xFFDA8E8E.toInt()),
                guideThicknessPx = prefs.getFloat("guide_thickness", 2.2f),
                majorGuideThicknessPx = prefs.getFloat("major_guide_thickness", 3f),
                marginThicknessPx = prefs.getFloat("margin_thickness", 2.4f),
                textLineSpacingMm = prefs.getFloat("text_spacing", 8f),
                autoSpacingEnabled = prefs.getBoolean("auto_spacing_enabled", true),
                ruledLineSpacingMm = prefs.getFloat("ruled_spacing", 8f),
                dotGridSpacingMm = prefs.getFloat("dot_spacing", 5f),
                dotRadiusPx = prefs.getFloat("dot_radius", 1.8f),
                leftMarginMm = prefs.getFloat("left_margin", 22f),
                topMarginMm = prefs.getFloat("top_margin", 25f),
                rightMarginMm = prefs.getFloat("right_margin", 22f),
                bottomMarginMm = prefs.getFloat("bottom_margin", 22f),
                showMarginLine = prefs.getBoolean("show_margin", true)
            )
        }.getOrDefault(NotebookPageStyle.ruled())
        printSettings = NotebookPrintSettings(
            paperSize = runCatching { NotebookPaperSize.valueOf(prefs.getString("paper_size", "A4") ?: "A4") }
                .getOrDefault(NotebookPaperSize.A4),
            orientation = runCatching { NotebookOrientation.valueOf(prefs.getString("paper_orientation", "PORTRAIT") ?: "PORTRAIT") }
                .getOrDefault(NotebookOrientation.PORTRAIT),
            dpi = prefs.getInt("print_dpi", 300).takeIf { it in setOf(150, 300, 600) } ?: 300,
            pageRange = prefs.getString("page_range", "") ?: "",
            includeNotebookGuides = prefs.getBoolean("include_guides", true),
            includePaperBackground = prefs.getBoolean("include_paper_background", true),
            showPageNumbers = prefs.getBoolean("page_numbers", false),
            contentScalePercent = prefs.getInt("content_scale_percent", 100).coerceIn(50, 150)
        )
        latinFontChoice = prefs.getString("latin_font", latinFontChoice) ?: latinFontChoice
        hindiFontChoice = prefs.getString("hindi_font", hindiFontChoice) ?: hindiFontChoice
        val latinFace = when (latinFontChoice) {
            "Sans serif" -> Typeface.create("sans-serif", Typeface.NORMAL)
            "Serif" -> Typeface.create("serif", Typeface.NORMAL)
            "Monospace" -> Typeface.create("monospace", Typeface.NORMAL)
            else -> handwritingTypeface
        }
        val hindiFace = resolveHindiTypefaceChoice(hindiFontChoice, handwritingTypeface)
        notebookFonts = NotebookFontConfig(latinFace, hindiFace, "hi-IN")
        D0xDiagnostics.record(
            "PAGE_STYLE_RESTORED",
            "template" to notebookPageStyle.template.name,
            "backgroundArgb" to notebookPageStyle.backgroundColor,
            "guideArgb" to notebookPageStyle.guideColor,
            "majorGuideArgb" to notebookPageStyle.majorGuideColor,
            "marginArgb" to notebookPageStyle.marginColor,
            "ruledSpacingMm" to notebookPageStyle.ruledLineSpacingMm,
            "dotGridSpacingMm" to notebookPageStyle.dotGridSpacingMm,
            "leftMarginMm" to notebookPageStyle.leftMarginMm,
            "topMarginMm" to notebookPageStyle.topMarginMm,
            "rightMarginMm" to notebookPageStyle.rightMarginMm,
            "bottomMarginMm" to notebookPageStyle.bottomMarginMm,
            "showMarginLine" to notebookPageStyle.showMarginLine,
            "latinFontChoice" to latinFontChoice,
            "hindiFontChoice" to hindiFontChoice
        )
    }

    private fun persistUserSettings(
        style: NotebookPageStyle,
        latinChoice: String,
        hindiChoice: String,
        print: NotebookPrintSettings
    ) {
        getSharedPreferences("project_d0x_settings", MODE_PRIVATE).edit()
            .putString("page_template", style.template.name)
            .putInt("page_color", style.backgroundColor)
            .putInt("guide_color", style.guideColor)
            .putInt("major_guide_color", style.majorGuideColor)
            .putInt("margin_color", style.marginColor)
            .putFloat("guide_thickness", style.guideThicknessPx)
            .putFloat("major_guide_thickness", style.majorGuideThicknessPx)
            .putFloat("margin_thickness", style.marginThicknessPx)
            .putFloat("text_spacing", style.textLineSpacingMm)
            .putBoolean("auto_spacing_enabled", style.autoSpacingEnabled)
            .putFloat("ruled_spacing", style.ruledLineSpacingMm)
            .putFloat("dot_spacing", style.dotGridSpacingMm)
            .putFloat("dot_radius", style.dotRadiusPx)
            .putFloat("left_margin", style.leftMarginMm)
            .putFloat("top_margin", style.topMarginMm)
            .putFloat("right_margin", style.rightMarginMm)
            .putFloat("bottom_margin", style.bottomMarginMm)
            .putBoolean("show_margin", style.showMarginLine)
            .putString("latin_font", latinChoice)
            .putString("hindi_font", hindiChoice)
            .putString("paper_size", print.paperSize.name)
            .putString("paper_orientation", print.orientation.name)
            .putInt("print_dpi", print.dpi)
            .putString("page_range", print.pageRange)
            .putBoolean("include_guides", print.includeNotebookGuides)
            .putBoolean("include_paper_background", print.includePaperBackground)
            .putBoolean("page_numbers", print.showPageNumbers)
            .putInt("content_scale_percent", print.contentScalePercent)
            .apply()
    }

    private fun showNotebookSettings() {
        NotebookSettingsDialog.show(
            context = this,
            initialStyle = notebookPageStyle,
            initialFonts = notebookFonts,
            kalamTypeface = handwritingTypeface,
            initialLatinChoice = latinFontChoice,
            initialHindiChoice = hindiFontChoice,
            initialDocument = sourceDocument,
            initialPrintSettings = printSettings,
            onPreviewRequested = { style, fonts, settings, onReady ->
                requestSettingsPreview(style, fonts, settings, onReady)
            }
        ) { style, fonts, latinChoice, hindiChoice, newPrintSettings ->
            notebookPageStyle = style
            notebookFonts = fonts
            latinFontChoice = latinChoice
            hindiFontChoice = hindiChoice
            printSettings = newPrintSettings
            persistUserSettings(style, latinChoice, hindiChoice, newPrintSettings)
            status.text = "Notebook settings saved: ${style.template.name.lowercase().replace('_', ' ')}."
            D0xDiagnostics.record(
                "PAGE_STYLE_APPLIED",
                "template" to style.template.name,
                "backgroundArgb" to style.backgroundColor,
                "guideArgb" to style.guideColor,
                "majorGuideArgb" to style.majorGuideColor,
                "marginArgb" to style.marginColor,
                "autoSpacingEnabled" to style.autoSpacingEnabled,
                "ruledSpacingMm" to effectiveNotebookPageStyle(style, sourceDocument).ruledLineSpacingMm,
                "dotGridSpacingMm" to effectiveNotebookPageStyle(style, sourceDocument).dotGridSpacingMm,
                "textSpacingMm" to style.textLineSpacingMm,
                "leftMarginMm" to style.leftMarginMm,
                "topMarginMm" to style.topMarginMm,
                "rightMarginMm" to style.rightMarginMm,
                "bottomMarginMm" to style.bottomMarginMm,
                "showMarginLine" to style.showMarginLine,
                "latinFontChoice" to latinChoice,
                "hindiFontChoice" to hindiChoice,
                "latinTypeface" to fonts.latinTypeface.toString(),
                "hindiTypeface" to fonts.devanagariTypeface.toString(),
                "paperSize" to newPrintSettings.paperSize.name,
                "orientation" to newPrintSettings.orientation.name,
                "dpi" to newPrintSettings.dpi,
                "pageRange" to newPrintSettings.pageRange
            )
            log("NOTEBOOK_SETTINGS_SAVED", "template=" + style.template.name +
                " pageColor=" + style.backgroundColor + " guideColor=" + style.guideColor)
            refreshWorkspaceSurface()
        }
    }

    private fun actionButton(label: String, primary: Boolean = false, action: () -> Unit) = Button(this).apply {
        text = label
        isAllCaps = false
        textSize = if (primary) 15f else 13.5f
        letterSpacing = 0.01f
        setTypeface(Typeface.DEFAULT, if (primary) Typeface.BOLD else Typeface.NORMAL)
        setTextColor(if (primary) 0xFFFFFFFF.toInt() else 0xFF2B4052.toInt())
        minHeight = (54 * resources.displayMetrics.density).toInt()
        setPadding(18, 12, 18, 12)
        background = GradientDrawable().apply {
            cornerRadius = 16f * resources.displayMetrics.density
            setColor(if (primary) 0xFF244F70.toInt() else 0xFFFFFFFF.toInt())
            if (!primary) setStroke((resources.displayMetrics.density).toInt().coerceAtLeast(1), 0xFFE0DDD6.toInt())
        }
        setOnClickListener { action() }
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = (7 * resources.displayMetrics.density).toInt() }
    }

    private fun loadDocument(uri: Uri) {
        if (exportInProgress) {
            status.text = "A PDF/PNG export is in progress. Finish it before replacing the document."
            D0xDiagnostics.record("DOCUMENT_REPLACEMENT_BLOCKED_DURING_EXPORT")
            return
        }
        if (importInProgress) {
            status.text = "An import is already running. Please let it finish."
            D0xDiagnostics.record("DOCUMENT_IMPORT_DUPLICATE_BLOCKED")
            return
        }

        importInProgress = true
        val generation = ++importGeneration
        workspaceProgress?.visibility = View.VISIBLE
        status.text = "Importing document… the workspace remains available."
        D0xDiagnostics.record(
            "DOCUMENT_IMPORT_START",
            "generation" to generation,
            "uriScheme" to uri.scheme
        )

        IMPORT_EXECUTOR.execute {
            var importedDocument: NotebookDocument? = null
            var importedName = "document"
            var importedBytes = 0
            try {
                importedName = queryName(uri)
                val name = importedName
                val bytes = contentResolver.openInputStream(uri)?.use { input ->
                    val output = ByteArrayOutputStream()
                    val buffer = ByteArray(16 * 1024)
                    var total = 0
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        total += count
                        require(total <= MAX_IMPORT_BYTES) {
                            "File exceeds the 64 MB import limit. Use a smaller DOCX/TXT/RTF file."
                        }
                        output.write(buffer, 0, count)
                    }
                    output.toByteArray()
                } ?: error("Unable to open document")
                importedBytes = bytes.size
                val mime = contentResolver.getType(uri).orEmpty().lowercase(Locale.ROOT)
                val isZip = bytes.size >= 4 &&
                    bytes[0] == 'P'.code.toByte() && bytes[1] == 'K'.code.toByte()
                val isDocxPackage = isZip && containsDocxDocumentXml(bytes)
                val isRtf = name.endsWith(".rtf", true) || mime.contains("rtf") ||
                    String(bytes, 0, minOf(bytes.size, 6), Charsets.US_ASCII).startsWith("{\\rtf")
                D0xDiagnostics.record(
                    "IMPORT_PACKAGE_INSPECTED",
                    "generation" to generation,
                    "fileName" to name,
                    "mimeType" to mime,
                    "sizeBytes" to bytes.size,
                    "isZip" to isZip,
                    "isDocxPackage" to isDocxPackage,
                    "isRtf" to isRtf
                )
                importedDocument = when {
                    name.endsWith(".doc", true) && !name.endsWith(".docx", true) ->
                        error("Legacy .doc files are not supported yet. Save or export the file as .docx first.")
                    name.endsWith(".docx", true) || mime.contains("wordprocessingml") || isDocxPackage ->
                        DocumentImport.readDocx(bytes)
                    isRtf -> DocumentImport.readRtf(String(bytes, Charsets.ISO_8859_1))
                    mime.startsWith("text/") || name.endsWith(".txt", true) ->
                        DocumentImport.readPlainText(String(bytes, Charsets.UTF_8).removePrefix("\uFEFF"))
                    else -> error("Unsupported or unrecognized file. Use DOCX, TXT or RTF; Google Docs should be exported as DOCX.")
                }
                val document = requireNotNull(importedDocument)
                D0xDiagnostics.record(
                    "IMPORT_DOCUMENT_SUMMARY",
                    "generation" to generation,
                    "fileName" to name,
                    "characterCount" to document.characterCount,
                    "blockCount" to document.blocks.size,
                    "paragraphCount" to document.blocks.count { it is ParagraphBlock },
                    "tableCount" to document.blocks.count { it is TableBlock },
                    "imageCount" to document.blocks.count { it is ImageBlock },
                    "pageBreakCount" to document.blocks.count { it is PageBreakBlock },
                    "blockTypes" to document.blocks.map { it.javaClass.simpleName }
                )
                document.blocks.forEachIndexed { index, block ->
                    when (block) {
                        is ParagraphBlock -> D0xDiagnostics.record(
                            "IMPORT_PARAGRAPH",
                            "blockIndex" to index,
                            "characterCount" to block.text.length,
                            "alignment" to block.alignment.name,
                            "role" to block.role.name,
                            "formatRangeCount" to block.formats.size,
                            "formatRanges" to block.formats.map { range ->
                                mapOf(
                                    "start" to range.start,
                                    "endExclusive" to range.endExclusive,
                                    "bold" to range.bold,
                                    "italic" to range.italic,
                                    "underline" to range.underline,
                                    "underlineStyle" to range.underlineStyle,
                                    "strikethrough" to range.strikethrough,
                                    "textColorArgb" to range.textColor,
                                    "highlightColorArgb" to range.highlightColor,
                                    "fontFamily" to range.fontFamily,
                                    "fontSizePt" to range.fontSizePt
                                )
                            },
                            "devanagariRangeCount" to findDevanagariRanges(block.text).size
                        )
                        is TableBlock -> D0xDiagnostics.record(
                            "IMPORT_TABLE",
                            "blockIndex" to index,
                            "rowCount" to block.rows.size,
                            "columnCounts" to block.rows.map { it.size },
                            "cellStyleCount" to block.cellStyles.size,
                            "cellImageCount" to block.cellImages.size
                        )
                        is ImageBlock -> D0xDiagnostics.record(
                            "IMPORT_IMAGE",
                            "blockIndex" to index,
                            "widthPx" to block.bitmap.width,
                            "heightPx" to block.bitmap.height
                        )
                        is PageBreakBlock -> D0xDiagnostics.record(
                            "IMPORT_PAGE_BREAK",
                            "blockIndex" to index,
                            "source" to block.source
                        )
                    }
                }

                runOnUiThread {
                    if (generation != importGeneration || isFinishing || isDestroyed) {
                        recycleDocumentBitmaps(document, "stale_import_result")
                        D0xDiagnostics.record(
                            "DOCUMENT_IMPORT_RESULT_DISCARDED",
                            "generation" to generation,
                            "currentGeneration" to importGeneration,
                            "activityFinishing" to isFinishing,
                            "activityDestroyed" to isDestroyed
                        )
                        if (generation == importGeneration) {
                            importInProgress = false
                            workspaceProgress?.visibility = View.GONE
                        }
                    } else {
                        releaseDocument()
                        sourceDocument = document
                        sourceName = name
                        importInProgress = false
                        workspaceProgress?.visibility = View.GONE
                        status.text = "Ready · ${document.characterCount} characters · ${document.blocks.size} content blocks"
                        refreshWorkspaceSurface()
                        D0xDiagnostics.record(
                            "DOCUMENT_IMPORT_COMPLETE",
                            "generation" to generation,
                            "fileName" to name,
                            "sizeBytes" to importedBytes,
                            "characterCount" to document.characterCount,
                            "blockCount" to document.blocks.size
                        )
                        log("IMPORT_SUCCESS", "name=$name bytes=$importedBytes chars=${document.characterCount} blocks=${document.blocks.size}")
                    }
                }
            } catch (error: Exception) {
                importedDocument?.let { recycleDocumentBitmaps(it, "failed_import") }
                importedDocument = null
                val failedName = importedName
                D0xDiagnostics.recordFailure(
                    "IMPORT_ERROR",
                    error,
                    "generation" to generation,
                    "fileName" to failedName,
                    "sizeBytes" to importedBytes
                )
                runOnUiThread {
                    if (generation == importGeneration) {
                        importInProgress = false
                        workspaceProgress?.visibility = View.GONE
                        status.text = "Import failed: ${error.message ?: error.javaClass.simpleName}"
                        log("IMPORT_ERROR", error.stackTraceToString())
                    }
                }
            }
        }
    }

    private fun recycleDocumentBitmaps(document: NotebookDocument, reason: String) {
        var recycledCount = 0
        document.blocks.forEach { block ->
            when (block) {
                is ImageBlock -> if (!block.bitmap.isRecycled) {
                    block.bitmap.recycle()
                    recycledCount++
                }
                is TableBlock -> block.cellImages.values.forEach { image ->
                    if (!image.bitmap.isRecycled) {
                        image.bitmap.recycle()
                        recycledCount++
                    }
                }
                else -> Unit
            }
        }
        D0xDiagnostics.record(
            "DOCUMENT_BITMAPS_RECYCLED",
            "reason" to reason,
            "recycledBitmapCount" to recycledCount,
            "blockCount" to document.blocks.size
        )
    }

    private fun containsDocxDocumentXml(bytes: ByteArray): Boolean {
        return runCatching {
            ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
                var found = false
                while (true) {
                    val entry = zip.nextEntry ?: break
                    if (entry.name == "word/document.xml") found = true
                    zip.closeEntry()
                    if (found) break
                }
                found
            }
        }.getOrDefault(false)
    }

    private fun releaseDocument() {
        val old = sourceDocument
        sourceDocument = null
        previewGeneration++
        settingsPreviewGeneration++
        D0xDiagnostics.record(
            "DOCUMENT_RELEASE_QUEUED",
            "hadDocument" to (old != null),
            "sourceName" to sourceName,
            "blockCount" to old?.blocks?.size,
            "queuedBehindPreviewWork" to true
        )
        // Preview and settings-preview rendering use this same single-thread
        // executor. Queue recycling behind all preview work so ImageBlocks and
        // table-cell images cannot be recycled while StaticLayout is drawing.
        if (old != null) {
            PREVIEW_EXECUTOR.execute {
                recycleDocumentBitmaps(old, "replaced_or_cleared_document")
            }
        }
    }

    private fun queryName(uri: Uri): String {
        var name = uri.lastPathSegment ?: "document.txt"
        contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) name = it.getString(0) ?: name
        }
        return name
    }

    private fun defaultPdfName(): String =
        sourceName.substringBeforeLast('.', sourceName).ifBlank { "notebook" } + "-notebook.pdf"

    private fun defaultPngZipName(): String =
        sourceName.substringBeforeLast('.', sourceName).ifBlank { "notebook" } + "-pages-png.zip"

    private fun exportPdf(uri: Uri) {
        if (importInProgress) {
            status.text = "Wait for the current import to finish."
            return
        }
        val document = sourceDocument ?: run {
            status.text = "Import a document first."
            return
        }
        if (exportInProgress) {
            status.text = "An export is already running."
            return
        }
        exportInProgress = true
        val exportStart = SystemClock.elapsedRealtime()
        val exportName = sourceName
        val exportFonts = notebookFonts
        val exportStyle = notebookPageStyle
        val exportPrintSettings = printSettings
        D0xDiagnostics.record(
            "PDF_EXPORT_START",
            "sourceName" to exportName,
            "characterCount" to document.characterCount,
            "blockCount" to document.blocks.size,
            "template" to exportStyle.template.name,
            "automaticSpacing" to exportStyle.autoSpacingEnabled,
            "paperSize" to exportPrintSettings.paperSize.name,
            "orientation" to exportPrintSettings.orientation.name,
            "dpi" to exportPrintSettings.dpi,
            "pageRange" to exportPrintSettings.pageRange,
            "includeNotebookGuides" to exportPrintSettings.includeNotebookGuides,
            "includePaperBackground" to exportPrintSettings.includePaperBackground,
            "showPageNumbers" to exportPrintSettings.showPageNumbers,
            "contentScalePercent" to exportPrintSettings.contentScalePercent,
            "destination" to uri.lastPathSegment,
            "backgroundThread" to true,
            "streamingPages" to true
        )
        status.text = "Preparing PDF export..."
        workspaceProgress?.visibility = View.VISIBLE
        EXPORT_EXECUTOR.execute {
            var temporaryFile: File? = null
            var pageCount = 0
            try {
                temporaryFile = File.createTempFile("d0x-export-", ".pdf", cacheDir)
                FileOutputStream(temporaryFile).use { output ->
                    pageCount = NotebookRenderer.renderToPdf(
                        document,
                        exportFonts,
                        exportStyle,
                        output,
                        exportPrintSettings
                    ) { completedPages ->
                        postExportStatus("Rendering PDF page $completedPages...")
                        D0xDiagnostics.record(
                            "PDF_EXPORT_PROGRESS",
                            "completedPages" to completedPages,
                            "sourceName" to exportName
                        )
                    }
                }
                postExportStatus("Saving PDF...")
                copyCompletedExport(temporaryFile, uri)
                D0xDiagnostics.record(
                    "PDF_EXPORT_COMPLETE",
                    "pageCount" to pageCount,
                    "elapsedMs" to (SystemClock.elapsedRealtime() - exportStart),
                    "sourceName" to exportName,
                    "streamedPageBitmaps" to true,
                    "temporaryFileBytes" to temporaryFile.length()
                )
                log("PDF_EXPORT_SUCCESS", "pages=$pageCount source=$exportName dpi=${exportPrintSettings.dpi} paper=${exportPrintSettings.paperSize} orientation=${exportPrintSettings.orientation}")
                postExportStatus("Exported $pageCount notebook PDF pages.")
            } catch (e: Exception) {
                D0xDiagnostics.recordFailure(
                    "PDF_EXPORT_ERROR",
                    e,
                    "elapsedMs" to (SystemClock.elapsedRealtime() - exportStart),
                    "sourceName" to exportName,
                    "completedPages" to pageCount
                )
                log("PDF_EXPORT_ERROR", e.stackTraceToString())
                postExportStatus("PDF export failed: " + (e.message ?: e.javaClass.simpleName))
            } finally {
                temporaryFile?.delete()
                runOnUiThread {
                    if (isFinishing || isDestroyed) {
                        // onDestroy defers releasing source image bitmaps while
                        // a worker still consumes the immutable export snapshot.
                        releaseDocument()
                    } else {
                        exportInProgress = false
                    }
                }
            }
        }
    }

    private fun exportImagesZip(uri: Uri) {
        if (importInProgress) {
            status.text = "Wait for the current import to finish."
            return
        }
        val document = sourceDocument ?: run {
            status.text = "Import a document first."
            return
        }
        if (exportInProgress) {
            status.text = "An export is already running."
            return
        }
        exportInProgress = true
        val exportStart = SystemClock.elapsedRealtime()
        val exportName = sourceName
        val exportFonts = notebookFonts
        val exportStyle = notebookPageStyle
        val exportPrintSettings = printSettings
        D0xDiagnostics.record(
            "PNG_ZIP_EXPORT_START",
            "sourceName" to exportName,
            "template" to exportStyle.template.name,
            "paperSize" to exportPrintSettings.paperSize.name,
            "orientation" to exportPrintSettings.orientation.name,
            "dpi" to exportPrintSettings.dpi,
            "pageRange" to exportPrintSettings.pageRange,
            "includeNotebookGuides" to exportPrintSettings.includeNotebookGuides,
            "showPageNumbers" to exportPrintSettings.showPageNumbers,
            "contentScalePercent" to exportPrintSettings.contentScalePercent,
            "destination" to uri.lastPathSegment,
            "backgroundThread" to true,
            "streamingPages" to true
        )
        status.text = "Preparing PNG export..."
        workspaceProgress?.visibility = View.VISIBLE
        EXPORT_EXECUTOR.execute {
            var temporaryFile: File? = null
            var pageCount = 0
            try {
                temporaryFile = File.createTempFile("d0x-pages-", ".zip", cacheDir)
                FileOutputStream(temporaryFile).use { output ->
                    pageCount = NotebookRenderer.renderToPngZip(
                        document,
                        exportFonts,
                        exportStyle,
                        output,
                        exportPrintSettings
                    ) { completedPages ->
                        postExportStatus("Rendering PNG page $completedPages...")
                        D0xDiagnostics.record(
                            "PNG_ZIP_EXPORT_PROGRESS",
                            "completedPages" to completedPages,
                            "sourceName" to exportName
                        )
                    }
                }
                postExportStatus("Saving PNG archive...")
                copyCompletedExport(temporaryFile, uri)
                D0xDiagnostics.record(
                    "PNG_ZIP_EXPORT_COMPLETE",
                    "pageCount" to pageCount,
                    "elapsedMs" to (SystemClock.elapsedRealtime() - exportStart),
                    "sourceName" to exportName,
                    "streamedPageBitmaps" to true,
                    "archiveBytes" to temporaryFile.length()
                )
                log("PNG_ZIP_EXPORT_SUCCESS", "pages=$pageCount source=$exportName dpi=${exportPrintSettings.dpi} paper=${exportPrintSettings.paperSize} orientation=${exportPrintSettings.orientation}")
                postExportStatus("Exported $pageCount full-resolution PNG pages.")
            } catch (e: Exception) {
                D0xDiagnostics.recordFailure(
                    "PNG_ZIP_EXPORT_ERROR",
                    e,
                    "elapsedMs" to (SystemClock.elapsedRealtime() - exportStart),
                    "completedPages" to pageCount
                )
                log("PNG_ZIP_EXPORT_ERROR", e.stackTraceToString())
                postExportStatus("PNG export failed: " + (e.message ?: e.javaClass.simpleName))
            } finally {
                temporaryFile?.delete()
                runOnUiThread {
                    if (isFinishing || isDestroyed) {
                        // onDestroy defers releasing source image bitmaps while
                        // a worker still consumes the immutable export snapshot.
                        releaseDocument()
                    } else {
                        exportInProgress = false
                    }
                }
            }
        }
    }

    private fun buildDiagnosticState(): JSONObject {
        val document = sourceDocument
        return JSONObject().apply {
            put("appVersion", APP_VERSION)
            put("sourceName", sourceName)
            put("documentLoaded", document != null)
            put("importInProgress", importInProgress)
            put("exportInProgress", exportInProgress)
            put("operations", JSONObject().apply {
                put("importInProgress", importInProgress)
                put("exportInProgress", exportInProgress)
                put("homePreviewGeneration", previewGeneration)
                put("settingsPreviewGeneration", settingsPreviewGeneration)
            })
            put("homePreviewGeneration", previewGeneration)
            put("settingsPreviewGeneration", settingsPreviewGeneration)
            put("characterCount", document?.characterCount ?: 0)
            put("blockCount", document?.blocks?.size ?: 0)
            put("blockTypes", org.json.JSONArray(document?.blocks?.map { it.javaClass.simpleName } ?: emptyList<String>()))
            put("pageStyle", JSONObject().apply {
                put("template", notebookPageStyle.template.name)
                put("autoSpacingEnabled", notebookPageStyle.autoSpacingEnabled)
                put("effectiveRuledSpacingMm", effectiveNotebookPageStyle(notebookPageStyle, document).ruledLineSpacingMm)
                put("effectiveDotGridSpacingMm", effectiveNotebookPageStyle(notebookPageStyle, document).dotGridSpacingMm)
                document?.let { doc ->
                    val profile = calculateDocumentSpacingProfile(doc)
                    put("dominantBodyFontSizePt", profile.dominantBodyFontSizePt)
                    put("devanagariCharacterShare", profile.devanagariCharacterShare)
                }
                put("backgroundArgb", notebookPageStyle.backgroundColor)
                put("guideArgb", notebookPageStyle.guideColor)
                put("majorGuideArgb", notebookPageStyle.majorGuideColor)
                put("marginArgb", notebookPageStyle.marginColor)
                put("ruledSpacingMm", notebookPageStyle.ruledLineSpacingMm)
                put("dotGridSpacingMm", notebookPageStyle.dotGridSpacingMm)
                put("textSpacingMm", notebookPageStyle.textLineSpacingMm)
                put("leftMarginMm", notebookPageStyle.leftMarginMm)
                put("topMarginMm", notebookPageStyle.topMarginMm)
                put("rightMarginMm", notebookPageStyle.rightMarginMm)
                put("bottomMarginMm", notebookPageStyle.bottomMarginMm)
                put("showMarginLine", notebookPageStyle.showMarginLine)
                put("guideThicknessPx", notebookPageStyle.guideThicknessPx)
                put("majorGuideThicknessPx", notebookPageStyle.majorGuideThicknessPx)
                put("marginThicknessPx", notebookPageStyle.marginThicknessPx)
                put("dotRadiusPx", notebookPageStyle.dotRadiusPx)
            })
            put("printSettings", JSONObject().apply {
                put("paperSize", printSettings.paperSize.name)
                put("orientation", printSettings.orientation.name)
                put("dpi", printSettings.dpi)
                put("pageRange", printSettings.pageRange)
                put("includeNotebookGuides", printSettings.includeNotebookGuides)
                put("includePaperBackground", printSettings.includePaperBackground)
                put("showPageNumbers", printSettings.showPageNumbers)
                put("contentScalePercent", printSettings.contentScalePercent)
                put("pageWidthMm", printSettings.pageWidthMm)
                put("pageHeightMm", printSettings.pageHeightMm)
            })
            put("fonts", JSONObject().apply {
                put("latinChoice", latinFontChoice)
                put("hindiChoice", hindiFontChoice)
                put("latinTypeface", notebookFonts.latinTypeface.toString())
                put("hindiTypeface", notebookFonts.devanagariTypeface.toString())
                put("devanagariLocale", notebookFonts.devanagariLocaleTag)
            })
        }
    }

    private fun showDiagnosticCenter() {
        D0xDiagnostics.record(
            "DIAGNOSTIC_CENTRE_OPENED",
            "documentLoaded" to (sourceDocument != null),
            "sourceName" to sourceName
        )
        val message = buildString {
            append(D0xDiagnostics.summary())
            append("\n\nCURRENT DOCUMENT\n")
            val document = sourceDocument
            append("Name: ").append(sourceName).append('\n')
            append("Loaded: ").append(document != null).append('\n')
            append("Characters: ").append(document?.characterCount ?: 0).append('\n')
            append("Blocks: ").append(document?.blocks?.size ?: 0).append('\n')
            append("Template: ").append(notebookPageStyle.template.name).append('\n')
            append("\nRECENT EVENTS\n")
            append(D0xDiagnostics.recentEvents(24))
        }
        AlertDialog.Builder(this)
            .setTitle("Project D0X diagnostic centre")
            .setMessage(message)
            .setPositiveButton("Export full bundle") { _, _ -> exportDiagnostics() }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun exportDiagnostics() {
        D0xDiagnostics.record(
            "DIAGNOSTIC_BUNDLE_EXPORT_REQUESTED",
            "sourceName" to sourceName,
            "documentLoaded" to (sourceDocument != null)
        )
        createDiagnosticBundle.launch("Project-D0X-diagnostics.zip")
    }

    override fun onDestroy() {
        D0xDiagnostics.record(
            "APP_DESTROY",
            "changingConfigurations" to isChangingConfigurations,
            "exportInProgress" to exportInProgress
        )
        importGeneration++
        importInProgress = false
        if (!exportInProgress) {
            releaseDocument()
        } else {
            D0xDiagnostics.record("DOCUMENT_RELEASE_DEFERRED_UNTIL_EXPORT_FINISH")
        }
        super.onDestroy()
    }

    private fun log(event: String, message: String) {
        D0xDiagnostics.record(event, "message" to message)
    }
}
