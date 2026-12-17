package com.locusable.admh

import com.locusable.admh.ui.theme.Typography
import org.junit.Assert.assertTrue
import org.junit.Test

class ReadingHierarchyTest {
    @Test fun headingsStepDownFromPageToSubtopic() = with(Typography) {
        val titles = listOf(headlineSmall, titleLarge, titleMedium, titleSmall)
        assertTrue(titles.zipWithNext().all { (parent, child) -> parent.fontSize > child.fontSize })
        assertTrue(titleSmall.fontWeight!! > bodyMedium.fontWeight!!)
    }

    @Test fun supportingTextAndTimestampsStayBelowBodyText() = with(Typography) {
        assertTrue(bodyMedium.fontSize > bodySmall.fontSize)
        assertTrue(bodySmall.fontSize > labelSmall.fontSize)
        assertTrue(labelSmall.lineHeight > labelSmall.fontSize)
    }
}
