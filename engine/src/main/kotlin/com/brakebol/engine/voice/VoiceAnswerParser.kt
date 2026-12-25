package com.brakebol.engine.voice

import com.brakebol.engine.VoteReason

enum class AnswerKind { YES, NO, SKIP, UNKNOWN }

data class VoiceAnswer(val kind: AnswerKind, val reason: VoteReason? = null, val heard: String = "")

/**
 * Turns speech-recogniser text (Hindi, Hinglish or English; several alternatives) into a vote answer.
 * Pure Kotlin so it is unit tested. Rules:
 * - "पता नहीं / मालूम नहीं / छोड़ो / skip / अगला" → SKIP (checked first, they contain "नहीं");
 * - any "नहीं / नही / ना / no / nahi" → NO (negation wins: "खतरनाक नहीं" is NO);
 * - "हाँ / हां / हा / जी / yes / haan / खतरनाक / risky" → YES; a reason word alone also means YES;
 * - reason words: मोड़ → sharp curve, ब्रेकर → speed breaker, गड्ढा → pothole, खराब सड़क / टूटी → broken road,
 *   अंधेरा / रोशनी → poor lighting, क्रॉसिंग / पार → crossing.
 * Devanagari is normalised first (nukta removed, chandrabindu = anusvara, so हाँ = हां and मोड़ = मोड).
 */
object VoiceAnswerParser {
    fun normalize(s: String): String {
        val sb = StringBuilder()
        for (ch in s.lowercase()) {
            when (ch) {
                '\u093C' -> {} // nukta
                '\u0901' -> sb.append('\u0902') // chandrabindu → anusvara
                '\u095C' -> sb.append('\u0921') // ड़ → ड
                '\u095D' -> sb.append('\u0922') // ढ़ → ढ
                '\u0958' -> sb.append('\u0915'); '\u0959' -> sb.append('\u0916'); '\u095A' -> sb.append('\u0917')
                '\u095B' -> sb.append('\u091C'); '\u095E' -> sb.append('\u092B')
                '\u0964', '\u0965', ',', '.', '!', '?', ';', ':', '-', '"', '\'' -> sb.append(' ')
                else -> sb.append(ch)
            }
        }
        return sb.toString().replace(Regex("\\s+"), " ").trim()
    }

    private val SKIP_PHRASES = listOf("पता नहीं", "पता नही", "मालूम नहीं", "मालूम नही", "छोडो", "छोड दो", "छोड़ो", "अगला",
        "skip", "next", "don't know", "dont know", "pata nahi", "chhodo", "chodo", "आगे बढो")
    private val NO_TOKENS = setOf("नहीं", "नही", "ना", "नो", "नहीं।", "no", "nope", "nahi", "nahin", "nai", "na", "not")
    private val YES_TOKENS = setOf("हां", "हा", "हान", "जी", "हांजी", "yes", "yeah", "yep", "haan", "han", "ha", "haa",
        "ji", "ok", "ओके", "सही", "बिल्कुल", "बिलकुल", "खतरनाक", "risky", "dangerous", "था", "थी", "है")

    private val REASONS: List<Pair<VoteReason, List<String>>> = listOf(
        VoteReason.SPEED_BREAKER to listOf("ब्रेकर", "ब्रेक़र", "बम्प", "बंप", "breaker", "bump", "speed break"),
        VoteReason.POTHOLE to listOf("गड्ढ", "गड्ड", "गढ्ढ", "गड्ड", "गढ", "pothole", "gaddha", "gadha", "khadda", "खड्ड"),
        VoteReason.BROKEN_ROAD to listOf("खराब", "टूटी", "टूटा", "उबड", "broken", "kharab", "bad road", "rough"),
        VoteReason.POOR_LIGHTING to listOf("अंधेर", "अंधार", "रोशनी", "रौशनी", "लाइट", "बत्ती", "dark", "light", "andher"),
        VoteReason.CROSSING to listOf("क्रॉसिंग", "क्रोसिंग", "क्रासिंग", "क्रॉस", "पार", "पैदल", "लोग", "ज़ेबरा", "जेबरा",
            "crossing", "cross", "zebra", "pedestrian"),
        VoteReason.SHARP_CURVE to listOf("मोड", "मुड", "घुमाव", "टर्न", "curve", "turn", "mod", "bend"),
    )

    fun reasonIn(text: String): VoteReason? {
        val t = normalize(text)
        for ((r, words) in REASONS) if (words.any { t.contains(normalize(it)) }) return r
        return null
    }

    /** Answer to "was this spot risky?" from one recogniser string. */
    fun parseOne(raw: String): VoiceAnswer {
        val t = normalize(raw)
        if (t.isEmpty()) return VoiceAnswer(AnswerKind.UNKNOWN, heard = raw)
        if (SKIP_PHRASES.any { t.contains(normalize(it)) }) return VoiceAnswer(AnswerKind.SKIP, heard = raw)
        val tokens = t.split(' ')
        val reason = reasonIn(t)
        if (tokens.any { it in NO_TOKENS }) return VoiceAnswer(AnswerKind.NO, heard = raw)
        if (tokens.any { it in YES_TOKENS } || t.startsWith("हां") || reason != null) return VoiceAnswer(AnswerKind.YES, reason, raw)
        return VoiceAnswer(AnswerKind.UNKNOWN, heard = raw)
    }

    /** Best answer among the recogniser's alternatives (most confident first): the first one that is understood. */
    fun parseYesNo(alternatives: List<String>): VoiceAnswer =
        alternatives.asSequence().map { parseOne(it) }.firstOrNull { it.kind != AnswerKind.UNKNOWN }
            ?: VoiceAnswer(AnswerKind.UNKNOWN, heard = alternatives.firstOrNull() ?: "")

    /** Answer to "what was the reason?": a reason, SKIP, or UNKNOWN. */
    fun parseReason(alternatives: List<String>): VoiceAnswer {
        for (a in alternatives) {
            val t = normalize(a)
            if (SKIP_PHRASES.any { t.contains(normalize(it)) }) return VoiceAnswer(AnswerKind.SKIP, heard = a)
            reasonIn(t)?.let { return VoiceAnswer(AnswerKind.YES, it, a) }
        }
        return VoiceAnswer(AnswerKind.UNKNOWN, heard = alternatives.firstOrNull() ?: "")
    }
}
