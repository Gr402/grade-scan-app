package com.gradescan.local.domain.grade

/**
 * Pure rule for the "红笔推荐" camera-helper switch.
 *
 * ON + no manual edit in this episode: a single stable READY suggestion is filled automatically
 * (the ViewModel persists it as a draft with source OCR_AUTO, then the normal 300ms debounce
 * commits the effective grade and audit). Multiple distinct stable values are never auto-picked;
 * the teacher still has to choose one of the visible chips explicitly. OFF: nothing is proposed.
 */
object GradeAutoFillPolicy {
    fun singleAutoFillCandidate(
        recommendationEnabled: Boolean,
        mutedForEpisode: Boolean,
        snapshot: GradeSuggestionSnapshot,
    ): StableGradeSuggestion? {
        if (!recommendationEnabled || mutedForEpisode) return null
        if (snapshot.mode != GradeSuggestionMode.READY) return null
        return snapshot.suggestions.singleOrNull()
    }
}
