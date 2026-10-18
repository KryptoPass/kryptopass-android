package org.kryptopass.android.security

import com.nulabinc.zxcvbn.Zxcvbn
import kotlin.math.roundToInt

data class PasswordStrength(
    val score: Int,
    val guessesLog10: Double,
    val estimatedBits: Int,
)

object PasswordStrengthMeter {
    private const val LOG2_10 = 3.321928094887362

    private val zxcvbn = Zxcvbn()

    fun measure(password: CharSequence): PasswordStrength {
        val result = zxcvbn.measure(password)
        val bits = (result.guessesLog10 * LOG2_10).roundToInt().coerceAtLeast(0)
        return PasswordStrength(
            score = result.score.coerceIn(0, 4),
            guessesLog10 = result.guessesLog10,
            estimatedBits = bits,
        )
    }
}
