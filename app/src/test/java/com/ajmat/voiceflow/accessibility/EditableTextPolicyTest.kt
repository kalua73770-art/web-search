package com.ajmat.voiceflow.accessibility

import org.junit.Assert.assertEquals
import org.junit.Test

class EditableTextPolicyTest {
    @Test
    fun excludesPlaceholderWhenFieldIsShowingHint() {
        assertEquals(
            "",
            EditableTextPolicy.contentForInsertion(
                text = "Message…",
                hintText = "Message…",
                isShowingHint = true
            )
        )
    }

    @Test
    fun excludesHintReturnedAsTextByAccessibilityNode() {
        assertEquals(
            "",
            EditableTextPolicy.contentForInsertion(
                text = "Search",
                hintText = "Search",
                isShowingHint = false
            )
        )
    }

    @Test
    fun preservesRealExistingText() {
        assertEquals(
            "Hello",
            EditableTextPolicy.contentForInsertion(
                text = "Hello",
                hintText = "Message…",
                isShowingHint = false
            )
        )
    }
}
