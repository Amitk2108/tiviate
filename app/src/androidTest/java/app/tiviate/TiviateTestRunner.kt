package app.tiviate

import android.app.Application
import android.os.Bundle
import androidx.test.runner.AndroidJUnitRunner
import app.tiviate.data.GuideStyle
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

    override fun callApplicationOnCreate(app: Application) {
        super.callApplicationOnCreate(app)
        // An installed test APK counts as an update: after each "pm clear" every test would open on What's New.
        // Marked seen here; Release0928Test sets it lower itself to see the dialog.
        kotlinx.coroutines.runBlocking { (app as TiviateApp).graph.settings.update { it.copy(seenVersionCode = BuildConfig.VERSION_CODE, guideStyle = if (cable) GuideStyle.CABLE else it.guideStyle) } }
    }
}
