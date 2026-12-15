package com.psl.lab

import android.app.Activity
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.speech.tts.TextToSpeech
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.util.Locale

/** Tiny programmatic-UI helpers (iQOO-style black + yellow theme) to keep the prototype dependency-free. */
object Ui {
    const val BG = 0xFF000000.toInt()
    const val FG = 0xFFF5F5F5.toInt()
    const val DIM = 0xFFA0A0A0.toInt()
    const val ACCENT = 0xFFFFD100.toInt()
    const val ACCENT_PRESSED = 0xFFC9A400.toInt()
    const val ON_ACCENT = 0xFF000000.toInt()
    const val DISABLED = 0xFF2A2A2A.toInt()
    const val DISABLED_FG = 0xFF7A7A7A.toInt()
    const val WARN = 0xFFFF8F00.toInt()

    fun page(a: Activity, title: String): LinearLayout {
        val col = LinearLayout(a).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(a, 16), dp(a, 24), dp(a, 16), dp(a, 24))
        }
        col.addView(text(a, title, 22f, ACCENT, bold = true))
        col.addView(View(a).apply { setBackgroundColor(ACCENT) },
            LinearLayout.LayoutParams(dp(a, 48), dp(a, 3)).apply { bottomMargin = dp(a, 12) })
        a.setContentView(ScrollView(a).apply { setBackgroundColor(BG); addView(col) })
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

    private fun rounded(a: Activity, color: Int) = GradientDrawable().apply {
        setColor(color); cornerRadius = dp(a, 12).toFloat()
    }

    private fun margins(a: Activity, lp: LinearLayout.LayoutParams) = lp.apply { setMargins(dp(a, 3), dp(a, 4), dp(a, 3), dp(a, 4)) }

    /** Yellow rounded button with black text; dark grey when disabled. */
    fun button(a: Activity, label: String, onClick: () -> Unit) = Button(a).apply {
        text = label
        isAllCaps = false
        typeface = Typeface.DEFAULT_BOLD
        stateListAnimator = null
        background = StateListDrawable().apply {
            addState(intArrayOf(-android.R.attr.state_enabled), rounded(a, DISABLED))
            addState(intArrayOf(android.R.attr.state_pressed), rounded(a, ACCENT_PRESSED))
            addState(intArrayOf(), rounded(a, ACCENT))
        }
        setTextColor(ColorStateList(arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf()), intArrayOf(DISABLED_FG, ON_ACCENT)))
        setPadding(dp(a, 12), dp(a, 12), dp(a, 12), dp(a, 12))
        setOnClickListener { onClick() }
        layoutParams = margins(a, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    const val CARD = 0xFF161616.toInt()
    const val OK = 0xFF4CD964.toInt()

    /** Dark rounded card; [tappable] cards get a yellow outline. */
    fun card(a: Activity, tappable: Boolean = false, enabled: Boolean = true) = LinearLayout(a).apply {
        orientation = LinearLayout.VERTICAL
        background = GradientDrawable().apply {
            setColor(CARD); cornerRadius = dp(a, 16).toFloat()
            if (tappable) setStroke(dp(a, 1), if (enabled) ACCENT else DISABLED)
        }
        setPadding(dp(a, 16), dp(a, 12), dp(a, 16), dp(a, 12))
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            .apply { setMargins(0, dp(a, 6), 0, dp(a, 6)) }
    }

    fun section(a: Activity, title: String) =
        text(a, title.uppercase(), 12f, ACCENT, bold = true).apply {
            letterSpacing = 0.12f
            setPadding(dp(a, 4), dp(a, 18), 0, dp(a, 2))
        }

    /** One status line: coloured mark, label, and a dim detail on the right. */
    fun statusRow(a: Activity, ok: Boolean, label: String, detail: String = "") = LinearLayout(a).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = android.view.Gravity.CENTER_VERTICAL
        addView(text(a, if (ok) "✓" else "✗", 15f, if (ok) OK else WARN, bold = true).apply { minWidth = dp(a, 22) })
        addView(text(a, label, 14f).apply { setTextIsSelectable(false) }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        if (detail.isNotEmpty()) addView(text(a, detail, 12f, DIM, mono = true).apply { setTextIsSelectable(false) })
    }

    /** "▸ Title" toggle that shows or hides the returned body; keeps secondary controls out of the way. */
    fun collapsible(a: Activity, parent: LinearLayout, title: String): LinearLayout {
        val body = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE }
        val header = text(a, "▸ $title", 14f, DIM, bold = true).apply {
            setTextIsSelectable(false)
            setPadding(dp(a, 4), dp(a, 14), 0, dp(a, 10))
            setOnClickListener {
                val open = body.visibility != View.VISIBLE
                body.visibility = if (open) View.VISIBLE else View.GONE
                text = (if (open) "▾ " else "▸ ") + title
            }
        }
        parent.addView(header)
        parent.addView(body)
        return body
    }

    fun row(a: Activity, vararg views: View) = LinearLayout(a).apply {
        orientation = LinearLayout.HORIZONTAL
        views.forEach { addView(it, margins(a, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))) }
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
}
