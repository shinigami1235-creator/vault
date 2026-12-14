package com.gideon.vault

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView

object Ui {
    const val BG = 0xFF101214.toInt()
    const val CARD = 0xFF1B1E22.toInt()
    const val TEXT = 0xFFECEFF1.toInt()
    const val DIM = 0xFF8A949E.toInt()
    const val ACCENT = 0xFF5FB3A1.toInt()
    const val DANGER = 0xFFE57373.toInt()

    fun Context.dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    fun secure(a: Activity) {
        a.window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
        a.window.statusBarColor = BG
        a.window.navigationBarColor = BG
    }

    fun text(ctx: Context, s: String, size: Float = 15f, color: Int = TEXT, bold: Boolean = false) = TextView(ctx).apply {
        text = s
        textSize = size
        setTextColor(color)
        if (bold) typeface = Typeface.DEFAULT_BOLD
    }

    fun rounded(color: Int, radius: Float, stroke: Int = 0, strokeColor: Int = 0) = GradientDrawable().apply {
        setColor(color); cornerRadius = radius
        if (stroke > 0) setStroke(stroke, strokeColor)
    }

    fun button(ctx: Context, s: String, primary: Boolean = false, onClick: () -> Unit) = Button(ctx).apply {
        text = s
        isAllCaps = false
        textSize = 15f
        setTextColor(if (primary) BG else TEXT)
        background = rounded(if (primary) ACCENT else CARD, ctx.dp(10).toFloat())
        stateListAnimator = null
        setPadding(ctx.dp(16), 0, ctx.dp(16), 0)
        minHeight = ctx.dp(46)
        setOnClickListener { onClick() }
    }

    fun flatButton(ctx: Context, s: String, onClick: () -> Unit) = TextView(ctx).apply {
        text = s
        textSize = 15f
        setTextColor(ACCENT)
        gravity = Gravity.CENTER
        setPadding(ctx.dp(14), ctx.dp(12), ctx.dp(14), ctx.dp(12))
        setOnClickListener { onClick() }
    }

    fun password(ctx: Context, hint: String) = EditText(ctx).apply {
        this.hint = hint
        setHintTextColor(DIM)
        setTextColor(TEXT)
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        background = rounded(CARD, ctx.dp(10).toFloat())
        setPadding(ctx.dp(14), ctx.dp(12), ctx.dp(14), ctx.dp(12))
    }

    fun column(ctx: Context, pad: Int = 20) = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(ctx.dp(pad), ctx.dp(pad), ctx.dp(pad), ctx.dp(pad))
    }

    fun gap(ctx: Context, h: Int) = View(ctx).apply { layoutParams = LinearLayout.LayoutParams(1, ctx.dp(h)) }

    fun dialog(ctx: Context) = AlertDialog.Builder(ctx, android.R.style.Theme_Material_Dialog_Alert)

    fun size(bytes: Long): String = when {
        bytes >= 1L shl 30 -> "%.1f GB".format(bytes / (1L shl 30).toDouble())
        bytes >= 1L shl 20 -> "%.1f MB".format(bytes / (1L shl 20).toDouble())
        bytes >= 1L shl 10 -> "%.0f KB".format(bytes / (1L shl 10).toDouble())
        else -> "$bytes B"
    }

    fun wait(ms: Long): String {
        val s = (ms + 999) / 1000
        return if (s >= 60) "${s / 60} min ${s % 60} s" else "$s s"
    }

    val transparent = Color.TRANSPARENT
}
