package com.psl.lab

import android.app.Activity
import android.graphics.Color
import android.graphics.Typeface
import android.speech.tts.TextToSpeech
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.util.Locale

/** Tiny programmatic-UI helpers (dark theme) to keep the prototype dependency-free. */
object Ui {
    const val FG = 0xFFE6EDF3.toInt()
    const val DIM = 0xFF9AA7B4.toInt()
    const val ACCENT = 0xFF4FC3F7.toInt()
    const val WARN = 0xFFFFB74D.toInt()

    fun page(a: Activity, title: String): LinearLayout {
        val col = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(a, 16), dp(a, 24), dp(a, 16), dp(a, 24))
        }
        col.addView(text(a, title, 22f, ACCENT, bold = true))
        a.setContentView(ScrollView(a).apply { addView(col) })
        return col
    }

    fun text(a: Activity, s: String = "", size: Float = 15f, color: Int = FG, bold: Boolean = false, mono: Boolean = false) =
        TextView(a).apply {
            text = s
            textSize = size
            setTextColor(color)
            setPadding(0, dp(a, 6), 0, dp(a, 6))
            typeface = when {
                mono -> Typeface.MONOSPACE
                bold -> Typeface.DEFAULT_BOLD
                else -> Typeface.DEFAULT
            }
            setTextIsSelectable(true)
        }

    fun button(a: Activity, label: String, onClick: () -> Unit) = Button(a).apply {
        text = label
        isAllCaps = false
        setOnClickListener { onClick() }
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
    }

    fun row(a: Activity, vararg views: android.view.View) = LinearLayout(a).apply {
        orientation = LinearLayout.HORIZONTAL
        views.forEach { addView(it, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)) }
    }

    fun dp(a: Activity, v: Int) = (v * a.resources.displayMetrics.density).toInt()

    /**
     * Sets English on a freshly initialised TTS engine. Returns false (and tells the student) when no
     * offline voice is available; instructions are always mirrored on screen, so the flow still works.
     */
    fun initVoice(a: Activity, tts: TextToSpeech?, status: Int): Boolean {
        val ok = status == TextToSpeech.SUCCESS &&
            (tts?.setLanguage(Locale.ENGLISH) ?: TextToSpeech.LANG_NOT_SUPPORTED) >= TextToSpeech.LANG_AVAILABLE
        if (!ok) Toast.makeText(a, "Voice not available on this phone. Instructions are shown as text only.", Toast.LENGTH_LONG).show()
        return ok
    }

    @Suppress("unused") val BG = Color.parseColor("#101418")
}
