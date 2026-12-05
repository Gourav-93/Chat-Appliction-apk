package com.example.sandesh.ui.chats

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HistoryPagingPolicyTest {
    @Test fun loadsNearTopOnlyAfterInitialPositioning() {
        assertTrue(shouldAutoLoadOlder(2, true, true, false, null))
        assertFalse(shouldAutoLoadOlder(3, true, true, false, null))
        assertFalse(shouldAutoLoadOlder(0, false, true, false, null))
    }

    @Test fun preventsDuplicateOrFailedPaginationRequests() {
        assertFalse(shouldAutoLoadOlder(0, true, true, true, null))
        assertFalse(shouldAutoLoadOlder(0, true, false, false, null))
        assertFalse(shouldAutoLoadOlder(0, true, true, false, "Retry"))
    }
}
