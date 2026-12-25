package com.superdl.launcher.screenreader

/** Egyszeri, csak olvasható szövegpillanatkép; Androidtól független szabályokkal. */
internal object ScreenTextSnapshot {
    data class Node(val text: String? = null, val visible: Boolean = true,
                    val sensitive: Boolean = false, val children: List<Node> = emptyList())
    data class Result(val lines: List<String>, val truncated: Boolean) {
        val text: String get() = lines.joinToString("\n")
    }
    private data class Safe(val parts: List<String>, val sensitive: Boolean)

    fun capture(root: Node, maxLines: Int = 500, maxChars: Int = 64_000): Result {
        require(maxLines > 0 && maxChars > 0)
        var visited = 0
        var truncated = false
        fun visit(node: Node, depth: Int): Safe {
            if (depth > 40 || ++visited > 1_500) {
                truncated = true
                // Ismeretlen leszármazott tartalma lehet jelszó: a fölötte
                // aggregált feliratot ilyenkor sem másoljuk ki.
                return Safe(emptyList(), true)
            }
            if (node.sensitive) return Safe(emptyList(), true)
            val children = node.children.map { visit(it, depth + 1) }
            val sensitive = children.any { it.sensitive }
            val own = node.text?.trim()?.takeIf { node.visible && !sensitive && it.isNotBlank() }
            return Safe(listOfNotNull(own) + children.flatMap { it.parts }, sensitive)
        }
        val parts = visit(root, 0).parts
        val lines = mutableListOf<String>()
        var length = 0
        outer@ for (part in parts) {
            for (raw in part.lineSequence()) {
                val line = raw.trim().replace(Regex("[\\t ]+"), " ")
                if (line.isBlank() || lines.lastOrNull() == line) continue
                val remaining = maxChars - length - if (lines.isEmpty()) 0 else 1
                if (lines.size >= maxLines || remaining <= 0) {
                    truncated = true
                    break@outer
                }
                var end = minOf(line.length, remaining)
                if (end < line.length && end > 0 && line[end - 1].isHighSurrogate()) end--
                if (end > 0) {
                    val value = line.substring(0, end)
                    length += value.length + if (lines.isEmpty()) 0 else 1
                    lines += value
                }
                if (end < line.length) { truncated = true; break@outer }
            }
        }
        return Result(lines, truncated)
    }
}
