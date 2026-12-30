package app.tiviate

import android.os.Bundle
import androidx.test.runner.AndroidJUnitRunner
import app.tiviate.data.GuideStyle
import app.tiviate.data.Reports
import app.tiviate.ui.FormFactor
import app.tiviate.ui.forcedFormFactor

/**
 * The TV tests also run on a phone emulator: they get the TV layout (landscape, remote keys) unless the
 * run asks for the phone screens with -Pandroid.testInstrumentationRunnerArguments.phone=true.
 */
class TiviateTestRunner : AndroidJUnitRunner() {
    private var cable = false

    override fun onCreate(arguments: Bundle) {
        if (arguments.getString("phone") != "true") forcedFormFactor = FormFactor.TV
        // -Pandroid.testInstrumentationRunnerArguments.cable=true runs the tests in the classic cable box guide style.
        cable = arguments.getString("cable") == "true"
        super.onCreate(arguments)
    }

    override fun onStart() {
        // An installed test APK counts as an update: after each "pm clear" every test would open on What's New.
        // Marked seen here; Release0928Test sets it lower itself to see the dialog. Done on this (instrumentation) thread before
        // the tests, not in callApplicationOnCreate: a cold debug build took over 10 s there and Android killed the app at start.
        waitForIdleSync() // the main thread first finishes the app's own onCreate (which makes the graph)
        val app = targetContext.applicationContext as TiviateApp
        kotlinx.coroutines.runBlocking { app.graph.settings.update { it.copy(seenVersionCode = BuildConfig.VERSION_CODE, guideStyle = if (cable) GuideStyle.CABLE else it.guideStyle) } }
        Reports.noticed(app) // Release161Test shows it itself
        super.onStart()
    }
}
