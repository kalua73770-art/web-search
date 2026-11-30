package com.ajmat.voiceflow.accessibility

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class EditableFieldSelectionPolicyTest {
    @Test
    fun prefersTheInputFocusedEditableField() {
        val candidates = listOf(
            EditableFieldCandidate(true, false, true, false, false),
            EditableFieldCandidate(true, false, true, true, false)
        )
        assertEquals(1, EditableFieldSelectionPolicy.chooseIndex(candidates))
    }

    @Test
    fun canChooseOneVisibleEditableFieldWhenInputFocusIsNotExposed() {
        val candidates = listOf(
            EditableFieldCandidate(true, false, true, false, false)
        )
        assertEquals(0, EditableFieldSelectionPolicy.chooseIndex(candidates))
    }

    @Test
    fun refusesAmbiguousUnfocusedEditableFields() {
        val candidates = listOf(
            EditableFieldCandidate(true, false, true, false, false),
            EditableFieldCandidate(true, false, true, false, false)
        )
        assertNull(EditableFieldSelectionPolicy.chooseIndex(candidates))
    }

    @Test
    fun neverSelectsPasswordFields() {
        val candidates = listOf(
            EditableFieldCandidate(true, true, true, true, false)
        )
        assertNull(EditableFieldSelectionPolicy.chooseIndex(candidates))
    }
}
