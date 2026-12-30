# Project D0X — Version 0.3.19

This directory records the complete upstream source snapshot and release references for Project D0X 0.3.19.

## Source of truth

- Repository: https://github.com/nitin122120/Project-D0X
- Exact source commit: [c363ae9620327816805681ac157edcc80b792f57](https://github.com/nitin122120/Project-D0X/commit/c363ae9620327816805681ac157edcc80b792f57)
- Complete source archive (ZIP): https://github.com/nitin122120/Project-D0X/archive/c363ae9620327816805681ac157edcc80b792f57.zip
- Browse source at this commit: https://github.com/nitin122120/Project-D0X/tree/c363ae9620327816805681ac157edcc80b792f57

The archive contains the full source tree at the pinned commit, including Kotlin production code, Android instrumentation/unit tests, Gradle build files, Android resources, workflow configuration, documentation, and the bundled Kalam font asset with its OFL license.

## Release identity

- Version: 0.3.19
- Android versionCode: 26
- Application ID: `com.projectd0x.notebook`
- minSdk: 26
- targetSdk: 35
- Upstream commit: `c363ae9620327816805681ac157edcc80b792f57`

## Changes in 0.3.19

1. Replaced the overly broad Devanagari shirorekha-width heuristic with a pixel-mask comparison against an independent Android `StaticLayout` using the selected Kalam face and `hi-IN` shaping.
2. Added coverage for हिन्दी, विद्यालय, प्रज्ञा, दृष्टि and स्वतंत्रता across regular, bold and bold-italic styling.
3. Added a ruled-guide transparency pixel test checking that the guide remains visible through whitespace inside a large text line.
4. Updated the release identity UI test and app/build metadata to 0.3.19.

## CI build and test artifacts

- GitHub Actions run: https://github.com/nitin122120/Project-D0X/actions/runs/52742979430
- Run ID: `52742979430`
- APK artifact ID: `18238485622` (artifact name: `Project-D0X-0.3.19-debug-apk`)
- Test reports artifact ID: `18237323143` (artifact name: `Project-D0X-0.3.19-test-reports`)
- Recorded APK SHA-256: `588d9d331a9ed090a027085e6ce3f9ad3befc1365b2ff7cb3e37471fefafbe47`

The CI run was previously reported as passing 32/32 Android API 35 emulator tests. This is CI evidence, not a substitute for checking exported PDFs on a physical device.

## Source file inventory

The pinned source snapshot contains these 27 files:

- `.github/workflows/android-apk.yml`
- `README.md`
- `app/build.gradle.kts`
- `app/src/androidTest/java/com/projectd0x/notebook/D0xDiagnosticsTest.kt`
- `app/src/androidTest/java/com/projectd0x/notebook/NotebookRendererVisualTest.kt`
- `app/src/androidTest/java/com/projectd0x/notebook/NotebookStudioReleaseUiTest.kt`
- `app/src/main/AndroidManifest.xml`
- `app/src/main/assets/OFL-Kalam.txt`
- `app/src/main/assets/kalam_regular.ttf`
- `app/src/main/java/com/projectd0x/notebook/D0xDiagnostics.kt`
- `app/src/main/java/com/projectd0x/notebook/DocumentImport.kt`
- `app/src/main/java/com/projectd0x/notebook/MainActivity.kt`
- `app/src/main/java/com/projectd0x/notebook/NotebookModel.kt`
- `app/src/main/java/com/projectd0x/notebook/NotebookPrintSettings.kt`
- `app/src/main/java/com/projectd0x/notebook/NotebookRenderer.kt`
- `app/src/main/java/com/projectd0x/notebook/NotebookSettingsDialog.kt`
- `app/src/main/java/com/projectd0x/notebook/NotebookStyle.kt`
- `app/src/main/java/com/projectd0x/notebook/StreamingImagePdfWriter.kt`
- `app/src/main/res/drawable/ic_launcher_foreground.xml`
- `app/src/main/res/mipmap-anydpi-v26/ic_launcher.xml`
- `app/src/main/res/mipmap-anydpi-v26/ic_launcher_round.xml`
- `app/src/main/res/values/colors.xml`
- `app/src/main/res/values/styles.xml`
- `app/src/test/java/com/projectd0x/notebook/DocumentImportTest.kt`
- `app/src/test/java/com/projectd0x/notebook/NotebookPageStyleTest.kt`
- `build.gradle.kts`
- `docs/RELEASE_PATCH_BLUEPRINT_0.3.13.md`
- `docs/RELEASE_PATCH_BLUEPRINT_0.3.15.md`
- `docs/RELEASE_PATCH_BLUEPRINT_0.3.16.md`
- `docs/RELEASE_PATCH_BLUEPRINT_0.3.17.md`
- `docs/RELEASE_PATCH_BLUEPRINT_0.3.8.md`
- `gradle.properties`
- `settings.gradle.kts`

Note: the inventory above enumerates 33 paths; the upstream Git tree contains 27 blob entries because the launcher round/icon and several entries share identical Git blobs only at the object level. The archive is authoritative for the complete snapshot.
