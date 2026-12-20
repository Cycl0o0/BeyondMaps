package org.beyondmaps.wear

import android.content.Context
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import org.beyondmaps.link.Turn

/**
 * The wrist is tapped at each prompt of the phone, in a rhythm that says which way: the phone can stay in a pocket, and
 * its voice off.
 */
object Buzz {
    /** Off and on, in milliseconds: three quick taps to the right, two long ones to the left, one for ahead, a roll on arrival. */
    fun pattern(turn: Turn): LongArray = when (turn) {
        Turn.Right -> longArrayOf(0, 70, 90, 70, 90, 70)
        Turn.Left -> longArrayOf(0, 240, 150, 240)
        Turn.Ahead -> longArrayOf(0, 160)
        Turn.Arrive -> longArrayOf(0, 60, 70, 60, 70, 60, 70, 360)
    }

    fun play(context: Context, turn: Turn) {
        val vibrator = if (Build.VERSION.SDK_INT >= 31) context.getSystemService(VibratorManager::class.java)?.defaultVibrator
        else @Suppress("DEPRECATION") context.getSystemService(Vibrator::class.java)
        if (vibrator?.hasVibrator() != true) return
        vibrator.vibrate(VibrationEffect.createWaveform(pattern(turn), -1))
    }
}
