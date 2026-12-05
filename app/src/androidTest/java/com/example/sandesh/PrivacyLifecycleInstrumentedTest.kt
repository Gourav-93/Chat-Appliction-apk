package com.example.sandesh

import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.sandesh.data.auth.SecureSessionStore.SessionRecord
import com.example.sandesh.data.privacy.PrivacyGrant
import com.example.sandesh.data.privacy.PrivacyMemory
import com.example.sandesh.data.privacy.PrivacyRenewalFence
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PrivacyLifecycleInstrumentedTest {
    private val first = session("first-user", "first-token")
    private val replacement = session("first-user", "replacement-token")
    private val other = session("other-user", "other-token")

    @After fun clear() {
        PrivacyMemory.clear(first)
        PrivacyMemory.clear(replacement)
        PrivacyMemory.clear(other)
    }

    @Test fun renewalPreservesIdentityButRejectsExpiryRevocationAndBackground() {
        val token = "a".repeat(64)
        val current = PrivacyGrant(token, SystemClock.elapsedRealtime() + 30_000)
        val fence = PrivacyRenewalFence(first, token)
        PrivacyMemory.set(first, current)

        assertSame(current, PrivacyMemory.get(first))
        assertTrue(fence.accepts(first, current, foreground = true))
        assertFalse(fence.accepts(first, current, foreground = false))
        assertFalse(fence.accepts(first, PrivacyGrant("b".repeat(64), current.deadline), foreground = true))
        assertFalse(fence.accepts(first, PrivacyGrant(token, SystemClock.elapsedRealtime() - 1), foreground = true))

        PrivacyMemory.clear(first)
        assertNull(PrivacyMemory.get(first))
    }

    @Test fun staleRenewalCannotCrossLoginOrAccountBoundary() {
        val token = "c".repeat(64)
        val grant = PrivacyGrant(token, SystemClock.elapsedRealtime() + 30_000)
        val fence = PrivacyRenewalFence(first, token)
        PrivacyMemory.set(first, grant)

        assertFalse(fence.accepts(replacement, grant, foreground = true))
        assertFalse(fence.accepts(other, grant, foreground = true))
        assertNull(PrivacyMemory.get(replacement))
        assertNull(PrivacyMemory.get(other))
        PrivacyMemory.clear(replacement)
        assertSame(grant, PrivacyMemory.get(first))
    }

    private fun session(user: String, token: String) = SessionRecord(
        token = token,
        userId = user,
        userName = user,
        mobileNumber = "+919876543210",
        expiresAtMillis = Long.MAX_VALUE,
        backendOrigin = "https://example.test",
    )
}
