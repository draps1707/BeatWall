package com.beatwall.lyrics.spotify

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.speech.RecognizerIntent
import android.widget.ImageView
import com.beatwall.lyrics.R
import java.util.Locale
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * BeatWall v26.0 — Lightweight Dark-Glass Quick Mood Search Popup
 * Launched from the widget's 🔍 button so the user can type any deity, mood,
 * artist, or language (e.g., "ganesh", "shiv", "jagannath", "love", "odia", "energy")
 * or tap a recent search / quick chip to immediately spin up a pure, fresh queue.
 */
class MoodSearchActivity : Activity() {

    private val scope get() = SpotifyMoodEngine.appIoScope
    private var editInput: EditText? = null
    private var selectedMode: SearchModeFilter = SearchModeFilter.AUTO
    private val REQ_VOICE_SEARCH = 4911

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        suppressTransitions()
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE)

        val d = resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()

        val root = FrameLayout(this).apply {
            setBackgroundColor(Color.parseColor("#99000000"))
            setOnClickListener { finishCleanly() }
        }

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(16), dp(18), dp(16))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(22).toFloat()
                setColor(Color.parseColor("#EB121622"))
                setStroke(dp(1), Color.parseColor("#38FFFFFF"))
            }
            isClickable = true
        }

        val pref = SpotifyPrefsStore.getPlayerPref(this)
        val isYt = when (pref) {
            MoodPlayerPref.YT_MUSIC -> true
            MoodPlayerPref.SPOTIFY -> false
            MoodPlayerPref.AUTO -> !SpotifyPrefsStore.isConnected(this) ||
                SpotifyPrefsStore.getLastPlayerPackage(this) == "com.google.android.apps.youtube.music"
        }
        val activePlayer = if (isYt) "YT Music" else "Spotify"

        val headerRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val titleTv = TextView(this).apply {
            text = "AI DJ · $activePlayer"
            setTextColor(Color.parseColor("#F8FAFC"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = Typeface.DEFAULT_BOLD
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val closeTv = TextView(this).apply {
            text = "✕"
            setTextColor(Color.parseColor("#94A3B8"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setPadding(dp(8), dp(2), dp(4), dp(2))
            setOnClickListener { finishCleanly() }
        }
        headerRow.addView(titleTv)
        headerRow.addView(closeTv)
        card.addView(headerRow)

        val inputRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(12) }
        }

        val edit = EditText(this).apply {
            hint = "Ask DJ: mood, song, lyrics, or vibe..."
            setHintTextColor(Color.parseColor("#64748B"))
            setTextColor(Color.parseColor("#FFFFFF"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            maxLines = 1
            setPadding(dp(14), dp(10), dp(14), dp(10))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(14).toFloat()
                setColor(Color.parseColor("#1E293B"))
                setStroke(dp(1), Color.parseColor("#33FFFFFF"))
            }
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(8)
            }
        }

        val playBtn = TextView(this).apply {
            text = "Play"
            setTextColor(Color.parseColor("#052E16"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setPadding(dp(16), dp(10), dp(16), dp(10))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(14).toFloat()
                setColor(Color.parseColor("#4ADE80"))
            }
            setOnClickListener { launchQuery(edit.text?.toString().orEmpty()) }
        }

        edit.setOnEditorActionListener { _, actionId, event ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH ||
                actionId == EditorInfo.IME_ACTION_GO ||
                actionId == EditorInfo.IME_ACTION_DONE ||
                (event != null && event.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN)
            ) {
                launchQuery(edit.text?.toString().orEmpty())
                true
            } else {
                false
            }
        }

        editInput = edit
        val micBtn = ImageView(this).apply {
            setImageResource(R.drawable.ic_widget_mic)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            contentDescription = "Voice search"
            setPadding(dp(9), dp(9), dp(9), dp(9))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(14).toFloat()
                setColor(Color.parseColor("#1E293B"))
                setStroke(dp(1), Color.parseColor("#33FFFFFF"))
            }
            layoutParams = LinearLayout.LayoutParams(dp(40), dp(40)).apply {
                marginEnd = dp(8)
            }
            setOnClickListener { startVoiceInput() }
        }

        inputRow.addView(edit)
        inputRow.addView(micBtn)
        inputRow.addView(playBtn)
        card.addView(inputRow)

        // BeatWall v30.0 — Sleek 1-row Quick Mode Filter (Auto · Song · Artist · Album · Playlist)
        val modeRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(10) }
        }
        val modeChips = ArrayList<Pair<SearchModeFilter, TextView>>()
        fun styleModeChips() {
            for ((mode, tv) in modeChips) {
                val active = mode == selectedMode
                tv.setTextColor(if (active) Color.parseColor("#052E16") else Color.parseColor("#CBD5E1"))
                tv.typeface = if (active) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                tv.background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = dp(10).toFloat()
                    setColor(if (active) Color.parseColor("#4ADE80") else Color.parseColor("#1E293B"))
                    if (!active) setStroke(dp(1), Color.parseColor("#29FFFFFF"))
                }
            }
        }
        for ((idx, mode) in SearchModeFilter.values().withIndex()) {
            val chip = TextView(this).apply {
                text = mode.label
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                gravity = Gravity.CENTER
                maxLines = 1
                setPadding(dp(4), dp(6), dp(4), dp(6))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (idx > 0) marginStart = dp(5)
                }
                setOnClickListener {
                    selectedMode = mode
                    styleModeChips()
                }
            }
            modeChips.add(mode to chip)
            modeRow.addView(chip)
        }
        styleModeChips()
        card.addView(modeRow)

        // Recent Custom Searches row (up to 4 remembered searches)
        val recents = SpotifyPrefsStore.getRecentSearches(this)
        if (recents.isNotEmpty()) {
            val recentLabel = TextView(this).apply {
                text = "Recent"
                setTextColor(Color.parseColor("#94A3B8"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(10) }
            }
            card.addView(recentLabel)

            val recentRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(4) }
            }
            for ((idx, item) in recents.take(4).withIndex()) {
                val chip = TextView(this).apply {
                    text = item
                    setTextColor(Color.parseColor("#A7F3D0"))
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                    typeface = Typeface.DEFAULT_BOLD
                    gravity = Gravity.CENTER
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    setPadding(dp(6), dp(7), dp(6), dp(7))
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.RECTANGLE
                        cornerRadius = dp(11).toFloat()
                        setColor(Color.parseColor("#17322A"))
                        setStroke(dp(1), Color.parseColor("#404ADE80"))
                    }
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                        if (idx > 0) marginStart = dp(6)
                    }
                    setOnClickListener { launchQuery(item) }
                }
                recentRow.addView(chip)
            }
            card.addView(recentRow)
        }

        // BeatWall v28.4 — Hardcoded mood chips removed for ultra-clean One UI search popup

        val cardLp = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.CENTER
        ).apply {
            marginStart = dp(18)
            marginEnd = dp(18)
        }
        root.addView(card, cardLp)
        setContentView(root)

        edit.requestFocus()
        edit.postDelayed({
            try {
                val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
                imm.showSoftInput(edit, InputMethodManager.SHOW_IMPLICIT)
            } catch (_: Throwable) {
            }
        }, 80L)
    }

    private fun launchQuery(raw: String) {
        val q = raw.trim()
        if (q.isBlank()) {
            Toast.makeText(this, "Type a mood, deity, or language first", Toast.LENGTH_SHORT).show()
            return
        }
        val appCtx = applicationContext
        val mainHandler = Handler(Looper.getMainLooper())
        val modeToUse = selectedMode
        SpotifyPrefsStore.recordRecentSearch(appCtx, q)
        MoodDialWidgetProvider.refreshAllWidgets(appCtx, statusOverride = "AI DJ · Rolling \"$q\"...")
        // BeatWall v30.1 — Dismiss popup IMMEDIATELY (0 ms) so UI never freezes while AI DJ rolls!
        finishCleanly()
        scope.launch {
            try {
                val res = SpotifyMoodEngine.triggerCustomSearch(appCtx, q, modeToUse)
                mainHandler.post {
                    Toast.makeText(appCtx, res.message, Toast.LENGTH_LONG).show()
                }
                MoodDialWidgetProvider.refreshAllWidgets(appCtx)
            } catch (_: Throwable) {
                mainHandler.post {
                    Toast.makeText(appCtx, "Search couldn't complete — try again", Toast.LENGTH_SHORT).show()
                }
                MoodDialWidgetProvider.refreshAllWidgets(appCtx)
            }
        }
    }

    private fun startVoiceInput() {
        try {
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-IN")
                putExtra(RecognizerIntent.EXTRA_PROMPT, "Say a mood, deity, artist, or song...")
            }
            @Suppress("DEPRECATION")
            startActivityForResult(intent, REQ_VOICE_SEARCH)
        } catch (_: Throwable) {
            Toast.makeText(this, "Voice input not available on this device", Toast.LENGTH_SHORT).show()
        }
    }

    @Deprecated("Uses standard Activity voice callback without AppCompat dependency")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_VOICE_SEARCH && resultCode == RESULT_OK) {
            val spoken = data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.trim().orEmpty()
            if (spoken.isNotBlank()) {
                editInput?.setText(spoken)
                launchQuery(spoken)
            }
        }
    }

    private fun finishCleanly() {
        if (!isFinishing && !isDestroyed) {
            finish()
            suppressCloseTransition()
        }
    }

    private fun suppressTransitions() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            overrideActivityTransition(OVERRIDE_TRANSITION_OPEN, 0, 0)
        } else {
            @Suppress("DEPRECATION")
            overridePendingTransition(0, 0)
        }
    }

    private fun suppressCloseTransition() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0)
        } else {
            @Suppress("DEPRECATION")
            overridePendingTransition(0, 0)
        }
    }
}
