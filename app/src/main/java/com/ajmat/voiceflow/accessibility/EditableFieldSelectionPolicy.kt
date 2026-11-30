package com.ajmat.voiceflow.accessibility

data class EditableFieldCandidate(
    val editable: Boolean,
    val password: Boolean,
    val visible: Boolean,
    val inputFocused: Boolean,
    val accessibilityFocused: Boolean
)

/**
 * Safely chooses an editor when some apps expose Compose/custom editors without
 * returning them from findFocus(FOCUS_INPUT).
 */
object EditableFieldSelectionPolicy {
    fun chooseIndex(candidates: List<EditableFieldCandidate>): Int? {
        val eligible = candidates.indices.filter { index ->
            val candidate = candidates[index]
            candidate.editable && !candidate.password && candidate.visible
        }
        if (eligible.isEmpty()) return null

        eligible.firstOrNull { index ->
            candidates[index].inputFocused || candidates[index].accessibilityFocused
        }?.let { return it }

        return eligible.singleOrNull()
    }
}
