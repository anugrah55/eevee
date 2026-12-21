package io.github.anugrah55.agent

/** Hides one-time codes and card numbers before any screen text leaves the phone. */
object Redact {
    private const val HIDDEN = "[hidden]"
    private val longNumber = Regex("""(?<![\d])(?:\d[ -]?){12,18}\d(?![\d])""")
    private val code = Regex("""(?<!\d)(?<!\d[.,:/])\d(?:[ -]?\d){3,7}(?!\d|[.,:/]\d)""")
    private val codeWords = Regex(
        """\b(otp|one[- ]?time|verification code|security code|passcode|cvv|cvc|upi pin|mpin|login code|2fa)\b""",
        RegexOption.IGNORE_CASE,
    )

    fun clean(text: String): String {
        if (text.none(Char::isDigit)) return text
        var out = longNumber.replace(text) { m -> if (luhn(m.value)) HIDDEN else m.value }
        if (codeWords.containsMatchIn(out)) out = code.replace(out, HIDDEN)
        return out
    }

    /** The checksum that real card numbers pass, so ordinary long numbers stay readable. */
    private fun luhn(raw: String): Boolean {
        val digits = raw.filter(Char::isDigit).map { it - '0' }
        return digits.reversed().mapIndexed { i, d ->
            if (i % 2 == 0) d else (d * 2).let { if (it > 9) it - 9 else it }
        }.sum() % 10 == 0
    }
}
