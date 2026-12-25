package com.brakebol.engine

import kotlin.math.roundToInt

/** Hindi voice messages. The first four and the rain/fog/break lines are verbatim from the spec. */
object Messages {
    const val SHARP_CURVE = "आगे तीखा मोड़ है, अभी से धीरे ब्रेक लगाएं"
    const val SPEED_BREAKER = "आगे स्पीड ब्रेकर है, गति धीमी करें"
    const val BAD_ROAD = "आगे सड़क खराब है, धीरे चलें"
    const val CROSSING = "आगे लोग सड़क पार करते हैं, धीरे चलें"
    /** Not in the spec's list – added so poor-lighting spots have their own line. */
    const val POOR_LIGHTING = "आगे रोशनी कम है, धीरे चलें"
    const val RAIN = "बारिश है, ध्यान से चलें"
    const val FOG = "कोहरा है, ध्यान से चलें"
    const val BREAK = "थोड़ा आराम कर लें"

    // ---- v2.1 voice assistant lines (additions, not in the spec) ----
    const val RIDE_START = "राइड शुरू, सुरक्षित चलें"
    const val CONFIRM_SAFE = "शाबाश, गति सही है"
    const val RIDE_END_NO_ALERTS = "राइड पूरी हुई। आज कोई चेतावनी नहीं आई"
    /** Prefix of the report card's alternate wording (variant 1). The spec sentence follows unchanged. */
    const val ALT_PREFIX = "सावधान!"

    /** Number of wording variants the report card can switch between. */
    const val WORDING_VARIANTS = 2

    fun base(type: HazardType): String = when (type) {
        HazardType.SHARP_CURVE -> SHARP_CURVE
        HazardType.SPEED_BREAKER -> SPEED_BREAKER
        HazardType.POTHOLE, HazardType.BROKEN_ROAD -> BAD_ROAD
        HazardType.CROSSING -> CROSSING
        HazardType.POOR_LIGHTING -> POOR_LIGHTING
    }

    /**
     * The warning sentence. Variant 0 is the spec text. Variant 1 ("new wording" from the report card's
     * *Change the alert* step) adds an attention word in front and the safe speed after – the spec sentence itself
     * stays intact inside it. Rain/fog suffixes are added in both.
     */
    fun forHazard(type: HazardType, rain: Boolean, fog: Boolean, variant: Int = 0, safeKmh: Double? = null): String {
        val parts = mutableListOf<String>()
        if (variant == 1) {
            parts += "$ALT_PREFIX ${base(type)}"
            if (safeKmh != null) parts += "गति ${safeKmh.roundToInt()} से कम रखें"
        } else parts += base(type)
        if (rain) parts += RAIN
        if (fog) parts += FOG
        return parts.joinToString("। ")
    }

    /**
     * Optional distance-aware phrasing: "200 मीटर बाद, " + the unchanged warning. Distance is rounded down to 50 m
     * (never overstating the room left) and only used from 50 m up.
     */
    fun withDistance(message: String, distanceM: Double): String {
        val r = (distanceM / 50).toInt() * 50
        return if (r < 50) message else "$r मीटर बाद, $message"
    }

    /** End-of-ride spoken summary: "आज आपने 6 में से 5 जगह गति कम की". */
    fun rideSummary(alertedPasses: Int, slowedPasses: Int): String =
        if (alertedPasses <= 0) RIDE_END_NO_ALERTS else "राइड पूरी हुई। आज आपने $alertedPasses में से $slowedPasses जगह गति कम की"

    /** Hands-free after-ride question for one spot (asked only when stationary). */
    fun voteQuestion(type: HazardType, index: Int, total: Int): String =
        "जगह $index, ${type.hindi}। क्या यह जगह खतरनाक थी? हाँ या नहीं बोलें"

    const val REASON_QUESTION = "क्या वजह थी? मोड़, ब्रेकर, गड्ढा, खराब सड़क, अंधेरा या क्रॉसिंग"
    const val VOTE_START = "राइड के बाद कुछ सवाल। जवाब देने के लिए बोलें, या स्क्रीन पर बटन दबाएं"
    const val VOTE_THANKS = "धन्यवाद, आपके जवाब सेव हो गए"
    const val VOTE_NOT_UNDERSTOOD = "समझ नहीं आया, फिर से बोलें"
    const val VOTE_SKIPPED = "ठीक है, यह जगह छोड़ दी"
}
