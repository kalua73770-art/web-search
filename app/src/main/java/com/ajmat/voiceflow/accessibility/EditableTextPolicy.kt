package com.ajmat.voiceflow.accessibility

/**
 * Separates real editor content from accessibility-exposed placeholder hints.
 * Some editors expose their hint as node.text when the field is empty.
 */
object EditableTextPolicy {
    fun contentForInsertion(
        text: CharSequence?,
        hintText: CharSequence?,
        isShowingHint: Boolean
    ): String {
        val actualText = text?.toString().orEmpty()
        val hint = hintText?.toString().orEmpty()

        if (isShowingHint) return ""
        if (hint.isNotBlank() && actualText.trim().equals(hint.trim(), ignoreCase = true)) {
            return ""
        }
        return actualText
    }
}
