package com.example.sandesh

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AdaptiveLayoutPolicyTest {
    @Test
    fun compactAndExpandedWidthsUseStableNavigationPolicy() {
        assertFalse(isExpandedChatLayout(320))
        assertFalse(isExpandedChatLayout(839))
        assertTrue(isExpandedChatLayout(840))
        assertTrue(isExpandedChatLayout(1280))
    }
}
