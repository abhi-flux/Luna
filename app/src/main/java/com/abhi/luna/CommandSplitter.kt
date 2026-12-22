package com.abhi.luna

// Cuts one spoken sentence into separate commands, so each one is simple for the AI.
//   "open chatgpt and then call my dad"  ->  ["open chatgpt", "call my dad"]
//   "call mom and dad"                   ->  ["call mom and dad"]   (not a new command)
//   "turn on wifi and bluetooth"         ->  ["turn on wifi and bluetooth"]
object CommandSplitter {

    // A plain "and" / "also" only starts a new command when a command word follows it.
    private val verbs = setOf(
        "open", "launch", "start", "call", "dial", "turn", "switch", "set", "play", "pause",
        "resume", "skip", "send", "text", "message", "take", "lock", "go", "remind", "add",
        "create", "schedule", "increase", "decrease", "raise", "lower", "mute", "unmute",
        "enable", "disable", "what", "what's", "who", "tell", "show", "search", "put"
    )

    fun split(text: String): List<String> {
        val words = text.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        val lower = words.map { it.lowercase().trim(',', '.', '?', '!') }
        val segments = mutableListOf(mutableListOf<String>())

        var i = 0
        while (i < words.size) {
            val w = lower[i]
            var skip = 0
            var strong = false // "then" / "after that" always start a new command
            if (w == "and" && lower.getOrNull(i + 1) == "then") { skip = 2; strong = true }
            else if (w == "then") { skip = 1; strong = true }
            else if (w == "after" && lower.getOrNull(i + 1) == "that") { skip = 2; strong = true }
            else if ((w == "and" && lower.getOrNull(i + 1) == "also")) skip = 2
            else if (w == "and" || w == "also" || w == "plus") skip = 1

            if (skip > 0) {
                val next = lower.getOrNull(i + skip)
                val canCut = next != null && segments.last().isNotEmpty() && (strong || next in verbs)
                if (canCut) {
                    segments.add(mutableListOf())
                    i += skip
                    continue
                }
            }
            segments.last().add(words[i])
            i++
        }
        return segments.map { it.joinToString(" ") }.filter { it.isNotBlank() }
    }
}
