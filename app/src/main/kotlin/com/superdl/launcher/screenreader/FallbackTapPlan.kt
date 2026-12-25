package com.superdl.launcher.screenreader

/** A befecskendezett érintés az érintéses felfedezésen is áthaladhat. */
internal data class FallbackTapPlan(val passthrough: Boolean, val strokes: List<Stroke>) {
    data class Stroke(val startMs: Long, val durationMs: Long)

    val timeoutMs: Long get() = strokes.last().let { it.startMs + it.durationMs + 1_500L }

    companion object {
        fun create(exploring: Boolean, supportsPassthrough: Boolean, holdMs: Long, tapTimeoutMs: Long): FallbackTapPlan {
            val tap = tapTimeoutMs.coerceAtLeast(1L)
            val hold = holdMs.coerceAtLeast(tap)
            // API 30-tól kizárólag a cél kis területét engedjük át, egy érintésre.
            // Előtte a TalkBack mintájára a felfedezés aktiváló dupla koppintása kell.
            return if (exploring && !supportsPassthrough) {
                FallbackTapPlan(false, listOf(Stroke(0L, tap), Stroke(tap + 60L, hold)))
            } else {
                val passthrough = exploring && supportsPassthrough
                FallbackTapPlan(passthrough, listOf(Stroke(if (passthrough) 80L else 0L, hold)))
            }
        }
    }
}

/** A késői callback ne zárhasson le újabb koppintást, és ne legyen dupla küldés. */
internal class FallbackTapSession {
    private var generation = 0L
    private var active: Long? = null
    val pending: Boolean get() = active != null

    fun begin(): Long? {
        if (pending) return null
        return (++generation).also { active = it }
    }

    fun finish(token: Long): Boolean {
        if (active != token) return false
        active = null
        return true
    }

    fun cancel() { active = null; generation++ }
}
