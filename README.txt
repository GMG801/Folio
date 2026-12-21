Folio 2.3 | Build choices

The supplied Folio.apk is the portable build. It includes the deletion workflow and the previous Android fast-pen option. It does not contain TouchHelper. The source includes an additional BOOX build that requires the vendor libraries. This variant has not been compiled or tested on hardware.

DRAWING LIBRARY
Select Edit on a card, then Delete drawing and confirm. This permanently removes the device copy. Exported JSON files are independent. To remove a folder, select it, choose Edit folder and Delete folder. Its drawings are moved to Unfiled. Cancel leaves the item unchanged.

BOOX BUILD
Open FolioAndroid in Android Studio on a networked machine with Android SDK 35, JDK 17 and Gradle 8.9. In that folder run:
    gradle -Pboox :app:assembleDebug
Output: app/build/outputs/apk/debug/app-debug.apk
The debug package uses app.folio.sketch.debug and has separate storage. Export JSON before switching and import via Open JSON. Keep your local debug signing key stable to update that build.
Alternatively, the manual GitHub Actions workflow in .github/workflows/boox.yml expects the contents of FolioAndroid at the repository root. It is not running and nothing has been published. Hosted debug keys are ephemeral. Back up projects before changing builds.

The -Pboox switch includes app/src/boox and adds com.onyx.android.sdk:onyxsdk-pen:1.5.4 and onyxsdk-device:1.3.4 from the BOOX Maven repository. Without this property Gradle uses app/src/portable instead. buildapk.py builds only the portable APK. It cannot bundle AARs.

On supported BOOX hardware, select a plane, then Ink > Start BOOX pen. This mode is dedicated to solid freehand drawing, with a black hardware preview and the selected ink color applied after pen-up. The preview uses the vendor renderer. The app collects raw coordinates and sends the stroke to the active plane at pen-up. Done exits to normal tools. The SDK may report different pressure ranges or coordinates by model. Test alignment at all four corners, pen-up refresh, mirrored strokes, rapid hatching, palm rejection, background and resume, and rotation on the intended tablet before using it for work. Compare against the portable pen mode. The WebView simulation does not verify native behavior.
Developer reference: https://github.com/onyx-intl/OnyxAndroidDemo/blob/master/doc/Onyx-Pen-SDK.md

Fast pen on Android

Scene > E-ink mode and Ink > Fast pen (Android) are on by default. Choose Pen and solid ink. The Android activity requests unbuffered dispatch when a stylus touches down while Pen is enabled. Solid strokes use an incremental live layer, omit the moving length label and transfer the finished layer without replaying the whole stroke. Finger input still uses the normal path. Disable Fast pen if you see jitter or missing marks. Enable stylus-only drawing separately under Ink if your pen reports as a stylus.

The portable APK does not include the proprietary Onyx Pen SDK. It cannot force the BOOX hardware handwriting layer. If your firmware exposes Handwriting Optimization for Folio, compare a few test strokes with and without the setting before committing to it. Android hardware, camera and pen latency were not tested on a BOOX device.

Select strokes and open Edit for Linear pattern or Circular pattern. Use Preview to hide the controls, Settings to return, then Apply. The total count includes the original.

Folio 2.3 | Android preview

The main menu opens on launch. Choose New drawing, name it and choose a folder. Open JSON imports a backup as a separate drawing. Tap a drawing preview to open it. Menu returns to the library and refreshes the preview. Use Edit on a card to rename or move a drawing. Choose + Folder for a new folder, then select the folder and Edit folder to rename it or change its color. The search box filters the selected folder.

Drawings are saved on the device. The last previous autosave is copied into Recovered drawing when the old storage is accessible. Earlier JSON exports need to be imported. Back up with File > Save project before clearing storage, changing browser paths or reinstalling. Browser storage and Android storage are separate.

Labels toggles plane names on and off. They follow plane orientation and are hidden edge-on. Tap the plane name in the footer to rename a plane or view it normally. Plane labels do not appear in exports.

Android build notes

Folio.apk is a development build for Android 9 or later. Keep Android System WebView up to date. The APK runs Folio's HTML drawing engine inside an Android activity and includes the canvas, tools and assets offline. There is no gallery or network access in this build. The optional camera permission is for Scene > Camera overlay. Video recording and camera support depend on the WebView and device. There is no vendor-specific e-ink refresh driver.

Installation and data
Open the APK from Files and follow Android's installation prompts. If your device blocks this installation, use Folio.html in a browser instead. The app has separate storage. In the browser version choose File > Save project before switching. In Android, open File and choose the saved JSON document. Keep a JSON backup before uninstalling or switching builds. Device storage can fill up, especially with large references. Video exports are buffered in memory and may fail on low-memory devices.

Enable Ink > Stylus draws / Fingers navigate if the tablet reports the pen as a stylus. If the pen is reported as touch, turn this off. Try a short test line, undo, save a project and reopen it before starting a long sketch.

Android Studio project
The Java activity is the Android Studio equivalent of the packaged adapter. Open FolioAndroid in Android Studio. Use Android SDK 35, JDK 17 and Gradle 8.9. A Gradle wrapper binary is not included. With Gradle 8.9 installed, run gradle wrapper --gradle-version 8.9 in the project folder, then gradlew.bat assembleDebug on Windows or ./gradlew assembleDebug on macOS/Linux. The debug build installs as app.folio.sketch.debug alongside this APK. Your own release needs your own signing key. Keep it for subsequent updates.

Build provenance
Google's Android SDK was unavailable in the build environment. The distributed APK was assembled using the included Python packaging scripts directly, not compiled from Java. The Java source follows the same adapter design. To regenerate a separately signed APK from the same asset, run python buildapk.py and python verifyapk.py from the parent of FolioAndroid using Python 3.12 with cryptography installed. This creates a local .folio-signing directory. Keep that folder private and out of version control. The original private signing key is not distributed. A package signed with a different key cannot upgrade the original in place.

Checks completed on the packaged build include ZIP integrity, APK v2 signature and digest checks, binary manifest decoding, DEX structural checks and JavaScript syntax. Neither Android installation, execution, hardware compatibility nor the Android Studio build has been tested. Use the browser version if this preview does not work on your tablet.

Folio 1.9
For lower pen latency use Scene > E-ink mode and the Pen tool. Solid ink draws incrementally on a separate canvas. Patterned ink previews only the active stroke. Finger navigation, shapes, smooth curves and effects still use the main renderer. Actual display delay depends on your tablet.
Ink > Min. width sets the pressure floor for new strokes, initially 65% of brush width. Lift-off keeps the last contact pressure. Pressure changes are softened on the way down. Existing strokes retain their saved width samples.
Tap the plane name at bottom left and choose Rename next to any plane. Names are saved with the project. Names on canvas toggles the labels. The dark label marks the active plane. Labels are omitted from exports.
