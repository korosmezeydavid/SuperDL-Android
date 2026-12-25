package com.superdl.launcher.sms

import android.app.Activity
import android.app.Dialog
import android.graphics.Color
import android.graphics.Typeface
import android.text.SpannableString
import android.text.style.BackgroundColorSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.WindowManager
import android.widget.TextView
import com.superdl.launcher.gestures.SwipeGestureListener

class SmsCodeDialog(activity: Activity, private val codes: List<String>, private val say: (String) -> Unit) :
    Dialog(activity, android.R.style.Theme_Material_NoActionBar_Fullscreen) {
    private var selected = 0
    private var index = -1
    private val code get() = codes[selected]
    private val label = TextView(activity).apply {
        gravity = Gravity.CENTER
        setBackgroundColor(Color.BLACK)
        setTextColor(Color.WHITE)
        typeface = Typeface.MONOSPACE
        setPadding(24, 24, 24, 24)
        maxLines = 1
        isSaveEnabled = false
        importantForAccessibility = android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO
        setAutoSizeTextTypeUniformWithConfiguration(4, 400, 1, TypedValue.COMPLEX_UNIT_SP)
    }

    init {
        window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        setContentView(label)
        val gestures = SwipeGestureListener(activity, { move(-1) }, { move(1) }, ::next, ::dismiss)
        label.setOnTouchListener { _, event -> gestures.detector.onTouchEvent(event); true }
        setOnKeyListener { _, key, event ->
            val action: () -> Unit = when (key) {
                KeyEvent.KEYCODE_DPAD_UP -> { -> move(-1) }
                KeyEvent.KEYCODE_DPAD_DOWN -> { -> move(1) }
                KeyEvent.KEYCODE_DPAD_RIGHT -> ::next
                KeyEvent.KEYCODE_DPAD_LEFT -> ::dismiss
                else -> return@setOnKeyListener false
            }
            if (event.action == KeyEvent.ACTION_DOWN) action()
            true
        }
        setOnShowListener { announce() }
    }

    private fun announce() {
        index = -1
        label.text = code
        val choice = if (codes.size > 1) "Kód ${selected + 1} per ${codes.size}. Jobbra következő kód." else "Kód. Jobbra ismétlés."
        say("$choice ${code.length} karakter. Le az első, fel az utolsó karakter. Balra vissza.")
    }

    private fun next() {
        if (codes.size == 1 && index >= 0) move(0)
        else {
            selected = (selected + 1) % codes.size
            announce()
        }
    }

    private fun move(delta: Int) {
        val target = if (index < 0 && delta < 0) code.lastIndex else index + delta
        if (target !in code.indices) {
            say(if (target < 0) "A kód eleje." else "A kód vége.")
            return
        }
        index = target
        label.text = SpannableString(code).apply {
            setSpan(BackgroundColorSpan(Color.rgb(0, 80, 160)), index, index + 1, 0)
        }
        say("${SmsCode.spoken(code[index])}. ${index + 1} per ${code.length}.")
    }
}
