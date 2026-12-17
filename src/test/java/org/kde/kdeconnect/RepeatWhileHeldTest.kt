/*
 * SPDX-License-Identifier: GPL-2.0-only OR GPL-3.0-only OR LicenseRef-KDE-Accepted-GPL
 */
package org.kde.kdeconnect

import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.kde.kdeconnect.plugins.mousepad.repeatWhileHeld
import org.robolectric.Shadows.shadowOf
import java.time.Duration

@RunWith(AndroidJUnit4::class)
class RepeatWhileHeldTest {
    private lateinit var view: View
    private var fired = 0

    @Before
    fun setUp() {
        view = View(ApplicationProvider.getApplicationContext())
        view.repeatWhileHeld(Handler(Looper.getMainLooper())) { fired++ }
    }

    private fun touch(action: Int) {
        val now = 0L
        val event = MotionEvent.obtain(now, now, action, 10f, 10f, 0)
        view.dispatchTouchEvent(event)
        event.recycle()
    }

    private fun idle(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    @Test
    fun aTapStepsOnce() {
        touch(MotionEvent.ACTION_DOWN)
        idle(100)
        touch(MotionEvent.ACTION_UP)
        idle(1000)
        assertEquals(1, fired)
    }

    @Test
    fun holdingKeepsStepping() {
        touch(MotionEvent.ACTION_DOWN)
        idle(400 + 150 * 2 + 50) // the press, then at 400, 550 and 700 ms
        touch(MotionEvent.ACTION_UP)
        idle(1000)
        assertEquals(4, fired)
    }

    @Test
    fun talkBackAndKeyboardsClick() {
        view.performClick()
        assertEquals(1, fired)
    }
}
