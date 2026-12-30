package com.projectd0x.notebook

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONObject
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipInputStream

@RunWith(AndroidJUnit4::class)
class D0xDiagnosticsTest {
    @Test
    fun exportsStructuredEventsEnvironmentAndCurrentState() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        D0xDiagnostics.initialize(context, "diagnostic-test")
        D0xDiagnostics.record(
            "DIAGNOSTIC_TEST_EVENT",
            "pageIndex" to 3,
            "alignment" to "JUSTIFY",
            "tableCell" to "2,1"
        )

        val output = ByteArrayOutputStream()
        D0xDiagnostics.exportBundle(
            context,
            output,
            JSONObject().put("selectedTemplate", "DOT_GRID")
        )

        val entries = LinkedHashMap<String, String>()
        ZipInputStream(ByteArrayInputStream(output.toByteArray())).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                entries[entry.name] = zip.readBytes().toString(Charsets.UTF_8)
                zip.closeEntry()
            }
        }

        assertTrue(entries.containsKey("events.jsonl"))
        assertTrue(entries.containsKey("device-environment.json"))
        assertTrue(entries.containsKey("current-app-state.json"))
        assertTrue(entries.containsKey("bundle-index.json"))
        assertTrue(entries["events.jsonl"].orEmpty().contains("DIAGNOSTIC_TEST_EVENT"))
        assertTrue(entries["events.jsonl"].orEmpty().contains("JUSTIFY"))
        assertTrue(entries["current-app-state.json"].orEmpty().contains("DOT_GRID"))
        val bundleIndex = JSONObject(entries["bundle-index.json"].orEmpty())
        assertTrue("Diagnostic bundle schema must identify the streaming snapshot format", bundleIndex.optInt("schemaVersion") >= 2)
        assertTrue("Diagnostic export must stream logs without whole-file copies",
            bundleIndex.optString("diagnosticZipMemoryMode").contains("streamed directly"))
        assertTrue("Diagnostic event count must be positive", bundleIndex.optInt("eventCount") > 0)
        assertTrue("Snapshot boundary must be present", bundleIndex.optLong("snapshotSequence") > 0L)
        assertTrue(entries["device-environment.json"].orEmpty().contains("sdkInt"))
        assertTrue(entries["device-environment.json"].orEmpty().contains("nativeHeapAllocatedBytes"))
        assertTrue(entries["device-environment.json"].orEmpty().contains("processPssKb"))
    }
}
