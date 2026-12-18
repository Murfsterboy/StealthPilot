package com.stealthpilot

import android.app.Activity
import android.content.Context
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.Button
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView

/** Tiny helpers for building the screens in code (no layout XML). */
fun Context.dp(v: Number) = (v.toFloat() * resources.displayMetrics.density).toInt()

class Ui(val ctx: Context, val root: LinearLayout) {
    fun header(text: String) = TextView(ctx).apply {
        this.text = text
        textSize = 18f
        setTypeface(typeface, Typeface.BOLD)
        setPadding(0, ctx.dp(20), 0, ctx.dp(6))
        root.addView(this)
    }

    fun text(text: CharSequence, size: Float = 15f, alpha: Float = 1f) = TextView(ctx).apply {
        this.text = text
        textSize = size
        this.alpha = alpha
        setPadding(0, ctx.dp(2), 0, ctx.dp(2))
        root.addView(this)
    }

    fun button(text: String, onClick: () -> Unit) = Button(ctx).apply {
        this.text = text
        isAllCaps = false
        setOnClickListener { onClick() }
        root.addView(this, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }

    fun check(text: String, checked: Boolean, onChange: (Boolean) -> Unit) = CheckBox(ctx).apply {
        this.text = text
        isChecked = checked
        setOnCheckedChangeListener { _, c -> onChange(c) }
        root.addView(this)
    }

    fun switch(text: String, checked: Boolean, onChange: (Boolean) -> Unit) = Switch(ctx).apply {
        this.text = text
        textSize = 16f
        isChecked = checked
        setPadding(0, ctx.dp(8), 0, ctx.dp(8))
        setOnCheckedChangeListener { _, c -> onChange(c) }
        root.addView(this, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }

    fun add(v: View, height: Int = WRAP_CONTENT) = v.also {
        root.addView(it, LinearLayout.LayoutParams(MATCH_PARENT, height))
    }

    fun row(build: Ui.() -> Unit): LinearLayout {
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        root.addView(row, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        Ui(ctx, row).build()
        return row
    }

    fun space(h: Int = 12) = View(ctx).also { root.addView(it, LinearLayout.LayoutParams(1, ctx.dp(h))) }
}

/** Sets a scrolling page as the activity's content and returns its column. */
fun Activity.page(): LinearLayout {
    val col = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(20), dp(12), dp(20), dp(32))
    }
    val scroll = ScrollView(this).apply {
        isFillViewport = true
        addView(col)
        fitsSystemWindows = true
    }
    setContentView(scroll)
    return col
}
