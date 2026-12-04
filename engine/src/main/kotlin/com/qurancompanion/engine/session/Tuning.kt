package com.qurancompanion.engine.session

/**
 * The feedback-timing / alert thresholds, in one place (defaults of [FeedbackConfig],
 * [SelfCorrectionConfig] and the classifier's context rule). Tuned on the spliced real-audio mistake
 * corpus (tools/mistake_corpus, :asr MistakeCorpusTest) and checked against the 30-clip correct
 * recitation e2e and the synthetic FalseAlertTest — see docs/ENGINE.md "Tuning" and docs/STATUS.md.
 */
object Tuning {
    // Feedback policy, Recitation mode. Abdou's word confidence (min letter posterior) and the
    // context factor put real deletions/substitutions mostly in 0.75–1.0; recognizer slips that
    // survive the isolation rule below stay < 0.75 on the corpus.
    const val RECITATION_THRESHOLD = 0.75
    const val MEMORIZATION_THRESHOLD = 0.75
    const val PAUSE_POINT_PENALTY = 0.10

    // Self-correction window, counted from the moment the mistake is committed (which is already
    // ~2–4 s after it was said: ASR stability + the tracker needing words after it). A correction
    // that comes right after the wrong word is in the same commit and never held; restarts from an
    // earlier word arrive within ~1 word. Words recited after the mistake in the same commit count.
    // 1.0 s or less breaks the spec pattern "X, two more words, then restart" (ScenarioTest).
    const val SELF_CORRECTION_WINDOW_MS = 1_500L
    const val SELF_CORRECTION_WINDOW_WORDS = 2
    const val SELF_CORRECTION_MAX_HOLD_MS = 4_000L

    /**
     * Weight of the wrong token's recognizer confidence c in the mistake confidence: × (1 − w·(1 − c)).
     * A really different word is often decoded with low letter confidence, yet it still does not match.
     */
    const val TOKEN_CONFIDENCE_WEIGHT = 1.0

    /** Confidence factor for a substitution/deletion whose immediate neighbour is not a clean match. */
    const val NON_ISOLATED_FACTOR = 0.8
}
