package com.brakebol.engine.voice

/**
 * Priorities of everything BrakeBol says. Higher number = more important. A HAZARD warning pre-empts anything
 * lower that is speaking or waiting; nothing ever interrupts a hazard warning.
 */
enum class VoicePriority(val rank: Int, val maxAgeMs: Long) {
    /** After-ride questions, end-of-ride summary – never stale. */
    INFO(0, Long.MAX_VALUE),
    /** "शाबाश, गति सही है" – pointless a few seconds later. */
    CONFIRMATION(1, 6_000),
    /** Ride start, break reminder. */
    NOTICE(2, 30_000),
    /** Gentle cautions (crossing / unverified spots below the trigger speed). */
    CAUTION(3, 8_000),
    /** Hazard warnings (WARN / STRONG). */
    HAZARD(4, 10_000),
}

/** One thing to say. [key] de-duplicates (the same hazard is never queued twice). [earcon] = short beep first. */
data class Utterance(
    val text: String,
    val priority: VoicePriority,
    val key: String = text,
    val earcon: Boolean = false,
    val createdMs: Long = 0,
    val id: Long = 0,
)

/** What the voice manager must do after an [VoiceQueue.offer]. */
sealed interface VoiceAction {
    /** Nothing to do now (queued behind the current utterance, or dropped as duplicate). */
    data object None : VoiceAction
    /** Stop the utterance that is playing now (it was pre-empted), then call [VoiceQueue.next]. */
    data class Interrupt(val interrupted: Utterance) : VoiceAction
    /** Nothing is playing: call [VoiceQueue.next] and speak it. */
    data object Start : VoiceAction
}

/**
 * Pure (no Android) utterance queue used by the app's single voice manager, so speech never overlaps:
 * - one utterance at a time; [next] hands out the most important, oldest first within a priority;
 * - a HAZARD offer pre-empts a lower-priority utterance that is speaking and drops waiting lower-priority items
 *   that would be stale by the time the hazard is done (confirmations, cautions); INFO items wait instead;
 * - a hazard never interrupts another hazard – it is queued and plays right after;
 * - stale items (older than their priority's max age) are discarded instead of spoken late;
 * - duplicates (same key already queued or playing) are ignored.
 * Not thread-safe; the caller serialises access.
 */
class VoiceQueue {
    private val waiting = ArrayList<Utterance>()
    var current: Utterance? = null
        private set
    private var seq = 0L

    val size: Int get() = waiting.size
    fun pending(): List<Utterance> = waiting.toList()

    fun offer(u0: Utterance, nowMs: Long): VoiceAction {
        val u = u0.copy(createdMs = if (u0.createdMs == 0L) nowMs else u0.createdMs, id = ++seq)
        if (current?.key == u.key || waiting.any { it.key == u.key }) return VoiceAction.None
        val cur = current
        if (u.priority == VoicePriority.HAZARD) {
            waiting.removeAll { it.priority == VoicePriority.CONFIRMATION || it.priority == VoicePriority.CAUTION }
        }
        waiting += u
        return when {
            cur == null -> VoiceAction.Start
            u.priority == VoicePriority.HAZARD && cur.priority.rank < VoicePriority.HAZARD.rank -> {
                current = null
                // an interrupted INFO line (e.g. the summary) is said again afterwards; anything else is dropped
                if (cur.priority == VoicePriority.INFO) waiting += cur.copy(id = ++seq)
                VoiceAction.Interrupt(cur)
            }
            else -> VoiceAction.None
        }
    }

    /** Takes the next utterance to speak (or null), discarding stale ones. Marks it as current. */
    fun next(nowMs: Long): Utterance? {
        waiting.removeAll { nowMs - it.createdMs > it.priority.maxAgeMs }
        val best = waiting.sortedWith(compareByDescending<Utterance> { it.priority.rank }.thenBy { it.id }).firstOrNull()
        if (best != null) waiting.remove(best)
        current = best
        return best
    }

    /** The current utterance finished (or failed / timed out). */
    fun done(id: Long) { if (current?.id == id) current = null }

    fun clear() { waiting.clear(); current = null }

    /** Drops everything below [rank] (e.g. stop the after-ride questions when the rider starts moving). */
    fun dropBelow(priority: VoicePriority) { waiting.removeAll { it.priority.rank < priority.rank } }
}
