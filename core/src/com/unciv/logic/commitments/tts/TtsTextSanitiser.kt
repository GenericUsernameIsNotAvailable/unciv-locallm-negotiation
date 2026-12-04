package com.unciv.logic.commitments.tts

/**
 * Prepares leader dialogue text for neural TTS synthesis:
 * - Strips markdown, emojis, and stage-direction artefacts while preserving supported paralinguistic cues.
 * - Normalises repeated punctuation (!!! -> !, ??? -> ?) and expands common Unciv abbreviations.
 * - Merges bare 1-2 word fragments with adjacent sentences and caps chunks under 500 characters.
 */
object TtsTextSanitiser {
    const val MAX_CHUNK_CHARS = 480

    private val allowedCues = setOf("[laugh]", "[chuckle]", "[sigh]", "[cough]", "[gasp]")
    private val boldMarkdown = Regex("""\*\*([^*]+)\*\*""")
    private val stageDirectionAsterisks = Regex("""\*[^*]{1,80}\*""")
    private val parentheticalStage = Regex("""\([^)]{1,80}\)""")
    private val anyBracketTag = Regex("""\[[^\]]{1,40}\]""")
    private val markdownFormatting = Regex("""[*_`#>]""")
    private val repeatedBang = Regex("""!{2,}""")
    private val repeatedQuestion = Regex("""\?{2,}""")
    private val repeatedDots = Regex("""\.{2,}""")
    private val whitespace = Regex("""\s+""")
    private val sentenceBoundary = Regex("""(?<=[.!?])\s+""")

    private val abbreviations: List<Pair<Regex, String>> = listOf(
        Regex("""\bGPT\b""") to "gold per turn",
        Regex("""\bDoW\b""") to "declaration of war",
        Regex("""\bDoF\b""") to "declaration of friendship",
        Regex("""\bNAP\b""") to "non-aggression pact",
        Regex("""\bCS\b""") to "city-state"
    )

    fun sanitise(raw: String, keepParalinguisticCues: Boolean = true): String {
        if (raw.isBlank()) return ""
        var text = raw
            .replace(boldMarkdown, "$1")
            .replace(stageDirectionAsterisks, " ")
            .replace(parentheticalStage, " ")

        text = anyBracketTag.replace(text) { m ->
            val lower = m.value.lowercase()
            if (keepParalinguisticCues && lower in allowedCues) lower else " "
        }

        text = text.replace(markdownFormatting, "")
        text = stripEmojisAndControlChars(text)

        for ((pattern, expansion) in abbreviations) {
            text = pattern.replace(text, expansion)
        }

        text = text
            .replace(repeatedBang, "!")
            .replace(repeatedQuestion, "?")
            .replace(repeatedDots, ".")
            .replace(whitespace, " ")
            .trim()

        return text
    }

    /**
     * Splits sanitised dialogue into Chatterbox-safe chunks:
     * - Merges bare 1-2 word fragments with the next/previous sentence to prevent synthesis artefacts.
     * - Splits overly long passages cleanly at clause/word boundaries so every chunk stays <= [MAX_CHUNK_CHARS].
     */
    fun chunkForSynthesis(raw: String, keepParalinguisticCues: Boolean = true): List<String> {
        val clean = sanitise(raw, keepParalinguisticCues)
        if (clean.isEmpty()) return emptyList()

        val rawSentences = clean.split(sentenceBoundary).map { it.trim() }.filter { it.isNotEmpty() }
        if (rawSentences.isEmpty()) return emptyList()

        // Merge bare 1-2 word fragments with adjacent sentences
        val merged = ArrayList<String>()
        var i = 0
        while (i < rawSentences.size) {
            val s = rawSentences[i]
            val words = wordCountIgnoringCues(s)
            if (words <= 2 && i + 1 < rawSentences.size) {
                val combined = "$s ${rawSentences[i + 1]}"
                if (combined.length <= MAX_CHUNK_CHARS) {
                    merged += combined
                    i += 2
                    continue
                }
            }
            if (words <= 2 && merged.isNotEmpty()) {
                val prev = merged.last()
                if (prev.length + 1 + s.length <= MAX_CHUNK_CHARS) {
                    merged[merged.lastIndex] = "$prev $s"
                    i++
                    continue
                }
            }
            merged += s
            i++
        }

        val out = ArrayList<String>()
        for (sentence in merged) {
            if (sentence.length <= MAX_CHUNK_CHARS) {
                out += sentence
            } else {
                splitOverlong(sentence, out)
            }
        }
        return out
    }

    private fun splitOverlong(text: String, dest: MutableList<String>) {
        var remaining = text.trim()
        while (remaining.length > MAX_CHUNK_CHARS) {
            val window = remaining.substring(0, MAX_CHUNK_CHARS)
            val cutAt = window.lastIndexOfAny(charArrayOf(';', ',', ' ')).takeIf { it > 40 } ?: MAX_CHUNK_CHARS
            dest += remaining.substring(0, cutAt).trim()
            remaining = remaining.substring(cutAt).trim().trimStart(',', ';').trim()
        }
        if (remaining.isNotEmpty()) dest += remaining
    }

    private fun wordCountIgnoringCues(s: String): Int {
        val stripped = anyBracketTag.replace(s, " ").trim()
        if (stripped.isEmpty()) return 0
        return stripped.split(whitespace).count { token -> token.any { it.isLetterOrDigit() } }
    }

    private fun stripEmojisAndControlChars(input: String): String {
        val sb = StringBuilder(input.length)
        var i = 0
        while (i < input.length) {
            val cp = input.codePointAt(i)
            val charCount = Character.charCount(cp)
            val isEmojiRange = (cp in 0x1F300..0x1FAFF) || (cp in 0x2600..0x27BF) || (cp in 0xFE00..0xFE0F)
            val isControl = cp < 0x20 && cp != 0x0A && cp != 0x0D && cp != 0x09
            if (!isEmojiRange && !isControl) {
                sb.appendCodePoint(cp)
            } else {
                sb.append(' ')
            }
            i += charCount
        }
        return sb.toString()
    }
}
