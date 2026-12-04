package com.qurancompanion.engine.session

import com.qurancompanion.engine.align.CandidateMistake
import com.qurancompanion.engine.recognition.Token
import com.qurancompanion.engine.reference.QuranReference
import com.qurancompanion.engine.reference.WordPosition
import com.qurancompanion.engine.tracking.UpdateKind

/**
 * Diagnostics emitted by [RecitationSessionController] when a listener is set
 * ([RecitationSessionController.trace]). Used by the debug panel / "QC-Debug" log and the JVM
 * mistake-corpus harness. Contains recognizer match keys and word ids only, never audio.
 */
sealed interface TraceEvent {
    val timeMs: Long

    /** A stable recognition event and what the tracker did with it. */
    data class Stable(
        override val timeMs: Long, val tokens: List<Token>, val updates: List<UpdateKind>,
        val confirmedWordId: Int?, val trackingConfidence: Double,
        /** Reference words matched by this event (all updates). */
        val matchedWords: Set<Int> = emptySet(),
    ) : TraceEvent

    /** A candidate mistake entered the self-correction window. */
    data class Held(override val timeMs: Long, val mistake: CandidateMistake) : TraceEvent

    /** A held mistake was dropped before it could be surfaced. */
    data class Discarded(override val timeMs: Long, val mistake: CandidateMistake, val reason: String) : TraceEvent

    /** Feedback-policy verdict for a promoted mistake: [suppressedBy] null = surfaced. */
    data class Decision(override val timeMs: Long, val mistake: CandidateMistake, val suppressedBy: String?) : TraceEvent

    /** Result of trying to make a MISTAKE offer: [offer] null = not offered, see [reason]. */
    data class MistakeOffer(override val timeMs: Long, val wordId: Int, val offer: LukmaOffer?, val reason: String?) : TraceEvent

    /** A pending offer went away without the user's answer. */
    data class OfferWithdrawn(override val timeMs: Long, val offer: LukmaOffer, val reason: String) : TraceEvent
}

/** Last candidate mistake and what happened to it (debug panel). */
data class MistakeDebug(val mistake: CandidateMistake, val status: String, val timeMs: Long, val position: WordPosition? = null)

/** Small debug summary published in [SessionUiState.debug] (always on; a few strings). */
data class SessionDebug(
    /** Last stable recognizer tokens (match keys as the recognizer produced them), oldest first. */
    val recentStable: List<String> = emptyList(),
    val lastMistake: MistakeDebug? = null,
)

private fun QuranReference.at(id: Int?): String =
    if (id == null || id !in 0 until wordCount) "-" else word(id).let { "${it.surah}:${it.ayah}:${it.wordIndex}" }

fun CandidateMistake.describe(ref: QuranReference): String =
    "$type @${ref.at(wordId)} heard=${recognized ?: "-"} conf=${"%.2f".format(confidence)}" + if (nearPause) " nearPause" else ""

/** One log line (QC-Debug / harness). Word positions as surah:ayah:word; tokens are recognizer match keys. */
fun TraceEvent.format(ref: QuranReference): String = when (this) {
    is TraceEvent.Stable -> "STABLE [${tokens.joinToString(" ") { it.text }}] ${updates.joinToString(",").ifEmpty { "(pending)" }} " +
        "confirmed=${ref.at(confirmedWordId)} tc=${"%.2f".format(trackingConfidence)}"
    is TraceEvent.Held -> "HELD ${mistake.describe(ref)}"
    is TraceEvent.Discarded -> "DISCARDED ${mistake.describe(ref)}: $reason"
    is TraceEvent.Decision -> "DECISION ${mistake.describe(ref)} -> ${suppressedBy?.let { "suppressed: $it" } ?: "SURFACED"}"
    is TraceEvent.MistakeOffer -> if (offer != null) "OFFER MISTAKE @${ref.at(wordId)}" else "NO OFFER @${ref.at(wordId)}: $reason"
    is TraceEvent.OfferWithdrawn -> "OFFER WITHDRAWN ${offer.reason} @${ref.at(offer.mistakeWordId ?: offer.nextWordId)}: $reason"
}
