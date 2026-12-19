package com.locusable.admh

import com.locusable.admh.application.memory.JournalTurn
import com.locusable.admh.application.memory.JournalWritePolicy
import com.locusable.admh.data.memory.JournalBlock
import com.locusable.admh.data.memory.JournalChange
import com.locusable.admh.data.memory.JournalReplacement
import org.junit.Assert.*
import org.junit.Test

class JournalWritePolicyTest {
    private val row = JournalBlock("id1", 123, "note", "Work", "Meet at noon", null, emptySet(), false, 1)

    private fun allowed(request: String, change: JournalChange, unique: Boolean = true): Boolean {
        val known = mapOf(change.original.id to change.original)
        val policy = JournalWritePolicy(JournalTurn(request, true), known, known) { unique }
        return policy.review("", null, "", listOf(change)).automatic
    }

    @Test fun onlyTheOriginalTargetCanAuthorizeARename() {
        val rename = JournalChange(row, "Seminar")
        assertTrue(allowed("Rename the entry Work to Seminar", rename))
        assertFalse(allowed("Rename the entry Workshop to Seminar", rename))
        assertFalse(allowed("Rename the entry Work trip to Seminar", rename))
        assertFalse(allowed("Rename the entry Seminar to Work", rename))
        assertFalse(allowed("Rename Work to Seminar series", rename))
        assertFalse(allowed("Do not rename Work to Seminar", rename))
        val chinese = JournalChange(row.copy(title = "工作"), "研讨会")
        assertTrue(allowed("请把「工作」改名为「研讨会」", chinese))
        assertFalse(allowed("把工作坊改名为研讨会", chinese))
    }

    @Test fun duplicatesNeedAnIdEvenWhenOnlyOneEntryWasRead() {
        val rename = JournalChange(row, "Seminar")
        val delete = JournalChange(row, null)
        assertFalse(allowed("Rename Work to Seminar", rename, unique = false))
        assertFalse(allowed("Delete the entry Work", delete, unique = false))
        assertTrue(allowed("Rename id1 to Seminar", rename, unique = false))
        assertTrue(allowed("Delete the entry id1", delete, unique = false))
    }

    @Test fun requiresTargetDirectionFieldAndScope() {
        val dentist = row.copy(title = "Dentist")
        val replacement = JournalReplacement("body", "noon", "3 PM")
        val edit = JournalChange.replace(dentist, listOf(replacement))
        assertTrue(allowed("In the Dentist entry, replace noon with 3 PM", edit))
        assertFalse(allowed("In the Budget meeting entry, replace noon with 3 PM", edit))
        assertFalse(allowed("Replace noon with 3 PM", edit))
        assertFalse(allowed("In Dentist, replace 3 PM with noon", edit))
        assertFalse(allowed("In the Dentist title, replace noon with 3 PM", edit))
        assertFalse(allowed("In Dentist, replace noon with 3 PM tomorrow", edit))
        val bulk = JournalChange.replace(dentist, listOf(replacement.copy(all = true)))
        assertFalse(allowed("In Dentist, replace noon with 3 PM", bulk))
        assertTrue(allowed("In Dentist, replace all noon with 3 PM", bulk))
        assertTrue(allowed("将「Dentist」正文里的「noon」改成「3 PM」", edit))
    }
}
