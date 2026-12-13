// Defines blocking routes and the outcomes returned by the contact block API.
package com.example.sandesh.data.users

import java.util.UUID

internal data class BlockedContact(val userId: String, val userName: String, val mobileNumber: String?, val blockedAt: String)

internal sealed interface BlockResult<out T> {
    data class Success<T>(val value: T) : BlockResult<T>
    data object Unauthorized : BlockResult<Nothing>
    data class Failure(val message: String, val accessDenied: Boolean = false) : BlockResult<Nothing>
}

internal object BlockRoutes {
    const val list = "/api/users/blocked"
    fun id(value: String): String {
        val canonical = UUID.fromString(value).toString()
        require(canonical.equals(value, true) && canonical != "00000000-0000-0000-0000-000000000000")
        return canonical
    }
    fun status(userId: String) = "/api/users/${id(userId)}/block-status"
    fun mutation(userId: String) = "/api/users/${id(userId)}/block"
}

// Unknown status must never be mistaken for an unblocked contact.
internal fun canComposeForBlockStatus(blocked: Boolean?, busy: Boolean): Boolean = blocked == false && !busy
