package com.example.sandesh

import com.example.sandesh.data.users.BlockRoutes
import com.example.sandesh.data.users.canComposeForBlockStatus
import org.junit.Assert.*
import org.junit.Test

class UserBlockModelsTest {
    private val id = "73e902c5-c03a-46d4-ae2c-78c44e52c0a1"

    @Test fun routesMatchBackendContract() {
        assertEquals("/api/users/$id/block-status", BlockRoutes.status(id.uppercase()))
        assertEquals("/api/users/$id/block", BlockRoutes.mutation(id))
        assertEquals("/api/users/blocked", BlockRoutes.list)
    }
    @Test fun invalidIdsCannotEnterRequestPaths() {
        listOf("", "../blocked", "1-1-1-1-1", "00000000-0000-0000-0000-000000000000").forEach { invalid ->
            assertTrue(runCatching { BlockRoutes.mutation(invalid) }.isFailure)
        }
    }
    @Test fun onlyKnownUnblockedContactAllowsComposer() {
        assertTrue(canComposeForBlockStatus(false, false))
        assertFalse(canComposeForBlockStatus(true, false))
        assertFalse(canComposeForBlockStatus(null, false))
        assertFalse(canComposeForBlockStatus(false, true))
        assertFalse(canComposeForBlockStatus(true, true))
        assertFalse(canComposeForBlockStatus(null, true))
    }
}
