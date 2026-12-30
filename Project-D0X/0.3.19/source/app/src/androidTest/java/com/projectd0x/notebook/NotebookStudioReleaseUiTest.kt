package com.projectd0x.notebook

import android.content.Intent
import android.app.Dialog
import android.graphics.Typeface
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import android.widget.ScrollView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

@RunWith(AndroidJUnit4::class)
class NotebookStudioReleaseUiTest {
    private fun collectText(view: View, output: MutableList<String>) {
        if (view is TextView) output += view.text?.toString().orEmpty()
        if (view is ViewGroup) {
            for (index in 0 until view.childCount) collectText(view.getChildAt(index), output)
        }
    }

    @Test
    fun homeScreenShowsReleaseIdentityAndPrimaryWorkflows() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val activity = instrumentation.startActivitySync(
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
        try {
            instrumentation.waitForIdleSync()
            val labels = ArrayList<String>()
            collectText(activity.findViewById(android.R.id.content), labels)
            val allText = labels.joinToString("\n")
            assertTrue("Release identity must be current", allText.contains("PROJECT D0X  0.3.19"))
            assertTrue("Notebook Studio branding must be present", allText.contains("NOTEBOOK STUDIO"))
            assertTrue("Document import must be prominent", allText.contains("Import a document"))
            assertTrue("Real first-page preview must be labelled", allText.contains("LIVE PREVIEW"))
            assertTrue("Notebook customisation must be reachable", allText.contains("Customize notebook"))
            assertTrue("PDF export must be reachable", allText.contains("Export PDF"))
            assertTrue("PNG archive export must remain available", allText.contains("Export pages as PNG archive"))
        } finally {
            instrumentation.runOnMainSync { activity.finish() }
        }
    }

    @Test
    fun homeScreenKeepsContentInsideSystemBarAndCutoutSafeAreas() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val activity = instrumentation.startActivitySync(
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
        try {
            instrumentation.waitForIdleSync()
            val content = activity.findViewById<ViewGroup>(android.R.id.content)
            val scroll = content.getChildAt(0) as? ScrollView
                ?: throw AssertionError("Notebook Studio must use its scroll container as the content root")
            val rootInsets = ViewCompat.getRootWindowInsets(scroll)
                ?: throw AssertionError("Root window insets must be available to the home screen")
            val safe = rootInsets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            assertTrue("Top content must clear the status bar", scroll.paddingTop >= safe.top)
            assertTrue("Bottom content must clear the navigation bar", scroll.paddingBottom >= safe.bottom)
            assertTrue("Left content must clear display cutouts", scroll.paddingLeft >= safe.left)
            assertTrue("Right content must clear display cutouts", scroll.paddingRight >= safe.right)
        } finally {
            instrumentation.runOnMainSync { activity.finish() }
        }
    }

    @Test
    fun settingsDialogRequestsAnActualDocumentPreview() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val activity = instrumentation.startActivitySync(
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
        val previewRequests = AtomicInteger(0)
        val settingsDialog = AtomicReference<Dialog?>(null)
        try {
            instrumentation.runOnMainSync {
                val kalam = Typeface.create("sans-serif", Typeface.NORMAL)
                settingsDialog.set(NotebookSettingsDialog.show(
                    context = activity,
                    initialStyle = NotebookPageStyle.ruled(),
                    initialFonts = NotebookFontConfig.withKalamForLatin(kalam),
                    kalamTypeface = kalam,
                    initialLatinChoice = "Kalam handwriting",
                    initialHindiChoice = "System sans serif",
                    initialDocument = null,
                    initialPrintSettings = NotebookPrintSettings(),
                    onPreviewRequested = { _, _, _, onReady ->
                        previewRequests.incrementAndGet()
                        onReady(null)
                    },
                    onApply = { _, _, _, _, _ -> }
                ))
            }
            instrumentation.waitForIdleSync()
            assertTrue("Opening settings must request the production-renderer preview", previewRequests.get() >= 1)
        } finally {
            instrumentation.runOnMainSync {
                settingsDialog.getAndSet(null)?.dismiss()
                activity.finish()
            }
        }
    }
}
