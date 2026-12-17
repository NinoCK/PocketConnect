/*
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */

package org.kde.kdeconnect.plugins.mousepad

import android.annotation.SuppressLint
import android.os.Handler
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View

/**
 * PocketConnect: fires on press and keeps firing while held, like a remote's volume buttons. TalkBack
 * and keyboards click instead of touching, and a click fires once.
 */
@SuppressLint("ClickableViewAccessibility")
fun View.repeatWhileHeld(handler: Handler, action: () -> Unit) {
    val button = this
    val repeat = object : Runnable {
        override fun run() {
            button.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            action()
            handler.postDelayed(this, REPEAT_MS)
        }
    }
    var fromTouch = false // The click that ends a touch: the press already fired
    setOnTouchListener { v, e ->
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                v.isPressed = true
                v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                action()
                handler.postDelayed(repeat, FIRST_REPEAT_MS)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                v.isPressed = false
                handler.removeCallbacks(repeat)
                if (e.actionMasked == MotionEvent.ACTION_UP) {
                    fromTouch = true
                    v.performClick()
                    fromTouch = false
                }
            }
        }
        true
    }
    setOnClickListener { if (!fromTouch) action() }
}

private const val FIRST_REPEAT_MS = 400L
private const val REPEAT_MS = 150L
