package com.superdl.launcher.sms

object SmsCode {
    private val marker = Regex(
        """(?iu)(?<![\p{L}\d])(?:[\p{L}]*k[oó]d(?:od|ja|jaid|om|hoz|unk)?|jelsz[oó](?:d|ja|m)?|pin|otp|password|passcode|code)(?![\p{L}\d])\s*(?:(?:az alábbi|a következő|is)\s*)?([:=–—-]?)\s*["„“«(]*"""
    )
    private val token = Regex("""[\p{L}\d_@#$%&*+!?/-]+(?:\.[\p{L}\d_@#$%&*+!?/-]+)*""")
    private val grouped = Regex("""(?:\d{3} \d{3}|\d{4} \d{4}|\d{2} \d{2} \d{2}|\d(?: \d){3,7})(?![ \d]*\d)""")
    private val words = setOf("érvényes", "érvényessége", "lejár", "percig", "az", "a", "itt", "megadása", "küldése", "használata", "titkos", "nincs", "is", "valid", "vagy", "és")

    fun find(body: String): List<String> = marker.findAll(body).mapNotNull { match ->
        val start = match.range.last + 1
        val value = (grouped.matchAt(body, start) ?: token.matchAt(body, start))?.value
            ?: return@mapNotNull null
        if (value.length !in 3..32 || value.lowercase() in words ||
            value.none { it.isLetterOrDigit() } || marker.matches(value) ||
            (value.all { it.isLetter() } && match.groupValues[1].isEmpty() && !value.all { it.isUpperCase() }) ||
            body.getOrNull(start + value.length)?.let { it !in " \n\r\t.,;:…)\"”»]" } == true
        ) null else value
    }.distinct().toList()

    fun number(address: String): String? {
        val number = address.filterNot { it in " ()-" }
        return number.takeIf { it.matches(Regex("""\+?[0-9]{3,15}""")) }
    }

    fun spoken(c: Char): String = when (c) {
        ' ' -> "szóköz"
        '-' -> "kötőjel"
        '_' -> "aláhúzás"
        '.' -> "pont"
        '@' -> "kukac"
        '#' -> "kettős kereszt"
        '$' -> "dollár"
        '%' -> "százalék"
        '&' -> "és jel"
        '*' -> "csillag"
        '+' -> "plusz"
        '/' -> "perjel"
        '!' -> "felkiáltójel"
        '?' -> "kérdőjel"
        else -> when {
            c.isUpperCase() -> "nagy $c"
            c.isLowerCase() -> "kis $c"
            else -> c.toString()
        }
    }
}
