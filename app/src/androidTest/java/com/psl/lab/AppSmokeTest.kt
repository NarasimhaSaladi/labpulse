package com.psl.lab

import android.app.Activity
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.psl.lab.ai.ModelConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Opens every screen on a real device/emulator and checks it renders without crashing. */
@RunWith(AndroidJUnit4::class)
class AppSmokeTest {

    private fun texts(v: View): List<String> = when (v) {
        is TextView -> listOf(v.text.toString())
        is ViewGroup -> (0 until v.childCount).flatMap { texts(v.getChildAt(it)) }
        else -> emptyList()
    }

    private fun <A : Activity> screenText(cls: Class<A>): String {
        ActivityScenario.launch(cls).use { s ->
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()
            assertEquals(Lifecycle.State.RESUMED, s.state)
            var all = ""
            s.onActivity { all = texts(it.window.decorView).joinToString("\n") }
            return all
        }
    }

    @Test fun homeShowsVersionDeviceCheckAndModelStatus() {
        val t = screenText(MainActivity::class.java)
        assertTrue(t, t.contains("Version "))
        assertTrue(t, t.contains("Gyroscope", ignoreCase = true))
        assertTrue(t, t.contains("AI model"))
    }

    @Test fun aiBenchShowsStoragePanel() {
        val t = screenText(AiBenchActivity::class.java)
        assertTrue(t, t.contains("Models on this phone"))
        assertTrue(t, t.contains("/files/models"))
    }

    @Test fun experimentScreensOpen() {
        screenText(PendulumActivity::class.java)
        screenText(FrictionActivity::class.java)
    }

    @Test fun bundledModelListParsesOnDevice() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val c = ModelConfig.parse(ctx.assets.open(ModelConfig.FILE_NAME).bufferedReader().use { it.readText() }, "assets")
        assertTrue(c.models.size >= 2)
    }
}
