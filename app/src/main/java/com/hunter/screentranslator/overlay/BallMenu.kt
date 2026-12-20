package com.hunter.screentranslator.overlay

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.content.res.ColorStateList
import android.view.Gravity
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.hunter.screentranslator.R
import kotlin.math.roundToInt

internal class BallMenu(context: Context, dismiss: () -> Unit, select: (Action) -> Unit) : FrameLayout(context) {
    constructor(context: Context) : this(context, {}, {})

    enum class Action(val label: Int, val icon: Int) {
        DRAFT(R.string.v2_draft, R.drawable.ic_edit),
        REGION(R.string.ball_menu_region, R.drawable.ic_translate),
        INPUT(R.string.ball_menu_input, R.drawable.ic_edit),
        LIVE(R.string.ball_menu_live, R.drawable.ic_bolt),
        IMAGE(R.string.ball_menu_image, R.drawable.ic_image),
        CAMERA(R.string.ball_menu_camera, R.drawable.ic_camera),
        VOICE(R.string.ball_menu_voice, R.drawable.ic_mic),
        IMMERSIVE(R.string.immersive_title, R.drawable.ic_translate)
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).roundToInt()
    private fun rounded(color: String, radius: Int) = GradientDrawable().apply {
        cornerRadius = dp(radius).toFloat()
        setColor(Color.parseColor(color))
    }

    val params = WindowManager.LayoutParams(
        LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT
    ).apply { windowAnimations = 0 }

    init {
        setBackgroundColor(0x55000000)
        setOnClickListener { dismiss() }
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded("#17212D", 22)
            elevation = dp(10).toFloat()
            setPadding(dp(10), dp(4), dp(10), dp(10))
            isClickable = true
        }
        val width = minOf(dp(336), resources.displayMetrics.widthPixels - dp(20))
        val scroll = android.widget.ScrollView(context).apply { addView(card) }
        addView(scroll, LayoutParams(width, LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        val header = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
        card.addView(header, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, dp(48)))
        header.addView(TextView(context).apply {
            setText(R.string.ball_menu_title)
            setTextColor(Color.WHITE)
            setPadding(dp(8), 0, 0, 0)
            textSize = 16f
            setTypeface(null, Typeface.BOLD)
        }, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        header.addView(TextView(context).apply {
            text = "×"
            textSize = 22f
            gravity = Gravity.CENTER
            contentDescription = context.getString(android.R.string.cancel)
            setTextColor(Color.LTGRAY)
            setOnClickListener { dismiss() }
        }, dp(48), dp(48))
        val actions = LinearLayout(context)
        card.addView(actions)
        for (choice in listOf(Action.IMMERSIVE, Action.DRAFT)) {
            actions.addView(TextView(context).apply {
            setText(choice.label)
            setTextColor(Color.parseColor("#102A26"))
            textSize = 16f
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
            background = RippleDrawable(ColorStateList.valueOf(0x33000000), rounded("#80E4C4", 14), null)
            setOnClickListener { dismiss(); select(choice) }
        }, LinearLayout.LayoutParams(0, dp(48), 1f).apply {
            setMargins(dp(4), 0, dp(4), dp(4))
        })
        }
        card.addView(TextView(context).apply {
            setText(R.string.immersive_menu_note)
            setTextColor(Color.parseColor("#C1D4DC"))
            textSize = 12f
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, dp(4))
        }, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        for (group in Action.entries.filterNot { it == Action.IMMERSIVE || it == Action.DRAFT }.chunked(3)) {
            val row = LinearLayout(context)
            card.addView(row, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, dp(84)))
            for (action in group) {
                row.addView(TextView(context).apply {
                    setText(action.label)
                    textSize = 13f
                    setTextColor(Color.WHITE)
                    gravity = Gravity.CENTER
                    setPadding(0, dp(12), 0, dp(10))
                    compoundDrawablePadding = dp(6)
                    val icon = androidx.appcompat.content.res.AppCompatResources.getDrawable(context, action.icon)?.mutate()
                    icon?.setTint(Color.parseColor("#80E4C4"))
                    setCompoundDrawablesWithIntrinsicBounds(null, icon, null, null)
                    background = RippleDrawable(ColorStateList.valueOf(0x33FFFFFF), rounded("#263444", 14), null)
                    setOnClickListener { dismiss(); select(action) }
                }, LinearLayout.LayoutParams(0, LayoutParams.MATCH_PARENT, 1f).apply {
                    setMargins(dp(3), dp(3), dp(3), dp(3))
                })
            }
        }
    }
}
