package com.beatwall.lyrics.spotify

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.graphics.ColorUtils
import kotlinx.coroutines.launch

/**
 * BeatWall v31.3.0 — Floating Album-Tinted Frosted Glass "More Moods" Sheet.
 * Launched from the widget's "More" orb so all 9 secondary moods + Love / Radio / Sleep Fade
 * remain 1 tap away without crowding the home screen widget.
 */
class MoodMoreSheetActivity : Activity() {

    private var vibeLabelTvRef: TextView? = null

    private data class ExtraOrbSpec(
        val preset: MoodPreset,
        val label: String,
        val icon: WidgetOrbRenderer.OrbIcon,
        val colorA: Int,
        val colorB: Int
    )

    private val extraOrbs = listOf(
        ExtraOrbSpec(MoodPreset.VEDIC_MANTRAS, "Vedic", WidgetOrbRenderer.OrbIcon.VEDIC, 0xFF991B1B.toInt(), 0xFFD97706.toInt()),
        ExtraOrbSpec(MoodPreset.MASHUPS, "Mashups", WidgetOrbRenderer.OrbIcon.MASHUPS, 0xFFEA580C.toInt(), 0xFFBE123C.toInt()),
        ExtraOrbSpec(MoodPreset.DJ_EDM, "DJ & Bass", WidgetOrbRenderer.OrbIcon.DJ_EDM, 0xFF9333EA.toInt(), 0xFFDB2777.toInt()),
        ExtraOrbSpec(MoodPreset.CLASSICAL, "Classical", WidgetOrbRenderer.OrbIcon.CLASSICAL, 0xFF6366F1.toInt(), 0xFF4338CA.toInt()),
        ExtraOrbSpec(MoodPreset.UNPLUGGED, "Unplugged", WidgetOrbRenderer.OrbIcon.UNPLUGGED, 0xFF0D9488.toInt(), 0xFF065F46.toInt()),
        ExtraOrbSpec(MoodPreset.SOOTHING, "Calm", WidgetOrbRenderer.OrbIcon.SOOTHING, 0xFF4F46E5.toInt(), 0xFF1E1B4B.toInt()),
        ExtraOrbSpec(MoodPreset.HINDI, "Hindi", WidgetOrbRenderer.OrbIcon.HINDI, 0xFF0284C7.toInt(), 0xFF1D4ED8.toInt()),
        ExtraOrbSpec(MoodPreset.SOUTH_FOLK, "South", WidgetOrbRenderer.OrbIcon.SOUTH_FOLK, 0xFFE11D48.toInt(), 0xFF9F1239.toInt()),
        ExtraOrbSpec(MoodPreset.ENGLISH, "English", WidgetOrbRenderer.OrbIcon.ENGLISH, 0xFF7C3AED.toInt(), 0xFF3730A3.toInt()),
        ExtraOrbSpec(MoodPreset.ENERGETIC, "Power Mix", WidgetOrbRenderer.OrbIcon.ENERGETIC, 0xFFDC2626.toInt(), 0xFFEA580C.toInt())
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        suppressTransitions()

        val d = resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()

        val activeMoodId = SpotifyPrefsStore.getActiveMoodId(this)
        val liveAccent = SpotifyPrefsStore.getNowPlayingWidgetAccent(this)
        val cardFill = if (liveAccent != 0) {
            ColorUtils.setAlphaComponent(ColorUtils.blendARGB(Color.rgb(16, 17, 22), liveAccent, 0.22f), 232)
        } else {
            Color.argb(234, 17, 19, 27)
        }
        val cardStroke = if (liveAccent != 0) {
            ColorUtils.setAlphaComponent(ColorUtils.blendARGB(liveAccent, Color.WHITE, 0.65f), 78)
        } else {
            Color.argb(66, 255, 255, 255)
        }

        val root = FrameLayout(this).apply {
            setBackgroundColor(Color.parseColor("#88000000"))
            setOnClickListener { finishCleanly() }
        }

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(16), dp(18), dp(16))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(26).toFloat()
                setColor(cardFill)
                setStroke(dp(1), cardStroke)
            }
            isClickable = true
        }

        // Header
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val titleTv = TextView(this).apply {
            text = "More Moods"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val closeTv = TextView(this).apply {
            text = "✕"
            setTextColor(Color.parseColor("#A1A1AA"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setPadding(dp(10), dp(2), dp(4), dp(2))
            setOnClickListener { finishCleanly() }
        }
        header.addView(titleTv)
        header.addView(closeTv)
        card.addView(header)

        // BeatWall v31.5 — 1-Tap "Why This Mix?" AI DJ Note Pill
        val aiReason = SpotifyPrefsStore.getLastAiCurateReason(this)
        if (aiReason.isNotBlank()) {
            val aiPreset = SpotifyPrefsStore.getLastAiCuratePreset(this).ifBlank { "AI DJ" }
            val aiNoteTv = TextView(this).apply {
                text = "✦ $aiPreset · $aiReason"
                setTextColor(Color.parseColor("#E0E7FF"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                setPadding(dp(12), dp(8), dp(12), dp(8))
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = dp(14).toFloat()
                    setColor(Color.argb(36, 129, 140, 248))
                    setStroke(dp(1), Color.argb(58, 165, 180, 252))
                }
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(10) }
                setOnClickListener {
                    AlertDialog.Builder(this@MoodMoreSheetActivity, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                        .setTitle("✦ Why This Mix? ($aiPreset)")
                        .setMessage(aiReason)
                        .setPositiveButton("Got it", null)
                        .show()
                }
            }
            card.addView(aiNoteTv)
        }

        // Dynamic 3-Column Circular Orb Grid (supports 10 secondary moods cleanly)
        val orbSizePx = dp(54)
        val orbRows = extraOrbs.chunked(3)
        for ((rowIdx, rowSpecs) in orbRows.withIndex()) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = if (rowIdx == 0) dp(14) else dp(10) }
            }
            for (spec in rowSpecs) {
                val isSelected = activeMoodId == spec.preset.id
                val cell = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER_HORIZONTAL
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    setOnClickListener { launchMood(spec.preset) }
                }
                val iv = ImageView(this).apply {
                    layoutParams = LinearLayout.LayoutParams(orbSizePx, orbSizePx)
                    scaleType = ImageView.ScaleType.FIT_CENTER
                    setImageBitmap(
                        WidgetOrbRenderer.renderMoodOrb(
                            icon = spec.icon,
                            primaryColor = spec.colorA,
                            secondaryColor = spec.colorB,
                            isActive = isSelected,
                            sizePx = 136
                        )
                    )
                }
                val tv = TextView(this).apply {
                    text = spec.label
                    setTextColor(if (isSelected) Color.WHITE else Color.parseColor("#E4E4E7"))
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                    typeface = if (isSelected) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                    gravity = Gravity.CENTER
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = dp(5) }
                }
                cell.addView(iv)
                cell.addView(tv)
                row.addView(cell)
            }
            card.addView(row)
        }

        // Subtle Utility Action Pill Row (Love · Radio ∞ · Sleep Fade ☾)
        val nowTitle = SpotifyPrefsStore.getNowPlayingWidgetTitle(this)
        val nowArtist = SpotifyPrefsStore.getNowPlayingWidgetArtist(this)
        val isLoved = !nowTitle.isNullOrBlank() && SpotifyPrefsStore.isTrackLoved(this, nowTitle, nowArtist)
        val sleepMins = SleepFadeController.getRemainingMinutes(this)

        val utilRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(18) }
        }

        fun makeUtilPill(textStr: String, accentText: Int, onClick: () -> Unit): TextView {
            return TextView(this).apply {
                text = textStr
                setTextColor(accentText)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                gravity = Gravity.CENTER
                maxLines = 1
                setPadding(dp(10), dp(9), dp(10), dp(9))
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = dp(999).toFloat()
                    setColor(Color.argb(38, 255, 255, 255))
                    setStroke(dp(1), Color.argb(46, 255, 255, 255))
                }
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginStart = dp(4)
                    marginEnd = dp(4)
                }
                setOnClickListener { onClick() }
            }
        }

        utilRow.addView(
            makeUtilPill(
                if (isLoved) "♥ Loved" else "♡ Love",
                if (isLoved) Color.parseColor("#FDA4AF") else Color.parseColor("#F4F4F5")
            ) {
                sendBroadcast(Intent(this, MoodDialWidgetProvider::class.java).apply {
                    action = MoodDialWidgetProvider.ACTION_LOVE_TRACK
                })
                finishCleanly()
            }
        )
        utilRow.addView(
            makeUtilPill("∞ Radio", Color.parseColor("#F4F4F5")) {
                sendBroadcast(Intent(this, MoodDialWidgetProvider::class.java).apply {
                    action = MoodDialWidgetProvider.ACTION_MORE_LIKE_THIS
                })
                finishCleanly()
            }
        )
        utilRow.addView(
            makeUtilPill(
                if (sleepMins > 0) "☾ ${sleepMins}m" else "☾ Sleep",
                if (sleepMins > 0) Color.parseColor("#A5B4FC") else Color.parseColor("#F4F4F5")
            ) {
                SleepFadeController.toggle30Min(applicationContext)
                finishCleanly()
            }
        )
        card.addView(utilRow)

        // BeatWall v31.5 — 1-Tap "✦ My Vibe" Custom Mood Pill (tap = roll, long-press / edit = customize)
        val savedVibe = SpotifyPrefsStore.getCustomVibeQuery(this)
        val vibeRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(10), dp(10), dp(10))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(999).toFloat()
                setColor(Color.argb(42, 168, 85, 247))
                setStroke(dp(1), Color.argb(68, 216, 180, 254))
            }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(10)
                marginStart = dp(4)
                marginEnd = dp(4)
            }
        }
        val vibeLabelTv = TextView(this).apply {
            text = if (savedVibe.isNotBlank()) "✦ My Vibe: $savedVibe" else "✦ My Vibe  ·  Tap to set custom mood"
            setTextColor(Color.parseColor("#F5F3FF"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener {
                val q = SpotifyPrefsStore.getCustomVibeQuery(this@MoodMoreSheetActivity)
                if (q.isNotBlank()) {
                    launchCustomVibe(q)
                } else {
                    showEditCustomVibeDialog()
                }
            }
            setOnLongClickListener {
                showEditCustomVibeDialog()
                true
            }
        }
        val vibeEditTv = TextView(this).apply {
            text = "✎"
            setTextColor(Color.parseColor("#DDD6FE"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setPadding(dp(10), dp(2), dp(6), dp(2))
            setOnClickListener { showEditCustomVibeDialog() }
        }
        vibeLabelTvRef = vibeLabelTv
        vibeRow.addView(vibeLabelTv)
        vibeRow.addView(vibeEditTv)
        card.addView(vibeRow)

        val cardLp = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.CENTER
        ).apply {
            marginStart = dp(20)
            marginEnd = dp(20)
        }
        root.addView(card, cardLp)
        setContentView(root)
    }

    private fun launchMood(preset: MoodPreset) {
        val appCtx = applicationContext
        val mainHandler = Handler(Looper.getMainLooper())
        DriveDiagnosticsLog.record(appCtx, "WIDGET_TAP", "src=widget_more preset=${preset.shortLabel}", channel = DiagChannel.BRAIN)
        SpotifyPrefsStore.refreshPhoneOrBudsRouteContext(appCtx)
        SpotifyPrefsStore.setActiveMoodId(appCtx, preset.id)
        MoodDialWidgetProvider.refreshAllWidgets(appCtx, statusOverride = "Rolling ${preset.shortLabel}…")

        SpotifyMoodEngine.appIoScope.launch {
            try {
                val res = SpotifyMoodEngine.triggerMood(appCtx, preset)
                if (res.message != "Switched to newer mood") {
                    mainHandler.post { Toast.makeText(appCtx, res.message, Toast.LENGTH_LONG).show() }
                    MoodDialWidgetProvider.refreshAllWidgets(appCtx)
                }
            } catch (_: Throwable) {
                mainHandler.post { Toast.makeText(appCtx, "Couldn't roll ${preset.shortLabel} — tap again", Toast.LENGTH_SHORT).show() }
                MoodDialWidgetProvider.refreshAllWidgets(appCtx)
            }
        }
        finishCleanly()
    }

    private fun showEditCustomVibeDialog() {
        val d = resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()
        val current = SpotifyPrefsStore.getCustomVibeQuery(this)
        val input = EditText(this).apply {
            setText(current)
            hint = "e.g. 90s Odia rain songs, no remixes"
            setTextColor(Color.WHITE)
            setHintTextColor(Color.parseColor("#9CA3AF"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(12).toFloat()
                setColor(Color.argb(60, 255, 255, 255))
                setStroke(dp(1), Color.argb(90, 216, 180, 254))
            }
            setSingleLine(true)
            setSelection(text.length)
            isFocusable = true
            isFocusableInTouchMode = true
        }
        val wrap = FrameLayout(this).apply {
            setPadding(dp(20), dp(10), dp(20), dp(4))
            addView(input)
        }
        val dialog = AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("✦ Customize My Vibe")
            .setMessage("1-tap custom AI DJ mood inside More Moods (long-press anytime to edit).")
            .setView(wrap)
            .setPositiveButton("Save & Play") { _, _ ->
                val q = input.text?.toString().orEmpty().trim()
                if (q.isNotBlank()) {
                    SpotifyPrefsStore.setCustomVibeQuery(this, q)
                    vibeLabelTvRef?.text = "✦ My Vibe: $q"
                    launchCustomVibe(q)
                }
            }
            .setNeutralButton("Clear") { _, _ ->
                SpotifyPrefsStore.setCustomVibeQuery(this, "")
                vibeLabelTvRef?.text = "✦ My Vibe  ·  Tap to set custom mood"
                Toast.makeText(this, "My Vibe cleared", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("Cancel", null)
            .create()
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
        dialog.show()
        input.requestFocus()
    }

    private fun launchCustomVibe(query: String) {
        val appCtx = applicationContext
        val mainHandler = Handler(Looper.getMainLooper())
        DriveDiagnosticsLog.record(appCtx, "WIDGET_TAP", "src=my_vibe q='${query.take(36)}'", channel = DiagChannel.BRAIN)
        SpotifyPrefsStore.refreshPhoneOrBudsRouteContext(appCtx)
        MoodDialWidgetProvider.refreshAllWidgets(appCtx, statusOverride = "Rolling My Vibe…")

        SpotifyMoodEngine.appIoScope.launch {
            try {
                val res = SpotifyMoodEngine.triggerCustomSearch(appCtx, query)
                mainHandler.post { Toast.makeText(appCtx, res.message, Toast.LENGTH_LONG).show() }
                MoodDialWidgetProvider.refreshAllWidgets(appCtx)
            } catch (_: Throwable) {
                mainHandler.post { Toast.makeText(appCtx, "Couldn't roll My Vibe — tap again", Toast.LENGTH_SHORT).show() }
                MoodDialWidgetProvider.refreshAllWidgets(appCtx)
            }
        }
        finishCleanly()
    }

    private fun finishCleanly() {
        finish()
        suppressTransitions()
    }

    @Suppress("DEPRECATION")
    private fun suppressTransitions() {
        if (Build.VERSION.SDK_INT >= 34) {
            overrideActivityTransition(OVERRIDE_TRANSITION_OPEN, 0, 0)
            overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0)
        } else {
            overridePendingTransition(0, 0)
        }
    }
}
