package com.example.miyoushecheckin

internal data class Recovery(val value: Int, val left: Long) {
    companion object {
        fun at(game: String, initial: Int, cap: Int, seconds: Long, elapsed: Long): Recovery {
            if (initial >= cap) return Recovery(initial, 0)
            val step = if (game == "genshin") 480L else 360L
            val total = (cap - initial) * step
            // 官方回满秒数包含第一点已经过去的时间；无有效时间则按完整周期估算。
            val duration = if (seconds in (total - step + 1)..total) seconds else total
            val left = (duration - elapsed.coerceAtLeast(0)).coerceAtLeast(0)
            return Recovery(cap - ((left + step - 1) / step).toInt(), left)
        }
    }
}
