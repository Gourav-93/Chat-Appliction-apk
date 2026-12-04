package com.example.sandesh

import com.example.sandesh.data.auth.isProductionOrigin
import org.junit.Assert.*
import org.junit.Test

class ProductionOriginTest {
    @Test fun acceptsOnlyHttpsOrigin() {
        assertTrue(isProductionOrigin("https://example.com"))
        assertTrue(isProductionOrigin("https://example.com:8443/"))
        listOf("", "http://localhost:5261", "https://", "https://user@example.com", "https://example.com/path", "https://example.com?q=x", "https://example.com/#x", "https://example.com:99999").forEach { assertFalse(it,isProductionOrigin(it)) }
    }
}
