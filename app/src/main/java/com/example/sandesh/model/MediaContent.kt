package com.example.sandesh.model

import java.util.UUID

internal data class Attachment(val id: String, val fileName: String, val contentType: String,
    val fileSize: Long, val isAvailable: Boolean? = null) {
    val isImage: Boolean get() = contentType.startsWith("image/")
    override fun toString() = "Attachment(size=$fileSize)"
}
internal data class SharedLocation(val latitude: Double, val longitude: Double) {
    fun isValid() = latitude.isFinite() && longitude.isFinite() && latitude in -90.0..90.0 && longitude in -180.0..180.0
    override fun toString() = "SharedLocation(redacted)"
}
internal fun validAttachmentId(id: String) = runCatching {
    val value = UUID.fromString(id)
    value != UUID(0, 0) && value.toString().equals(id, true)
}.getOrDefault(false)
internal class SignalRAttachmentPayload {
    var id: String? = null
    var fileName: String? = null
    var contentType: String? = null
    var fileSize: Long = 0
    var isAvailable: Boolean? = null
    fun toAttachment(): Attachment? {
        val key = id?.takeIf(::validAttachmentId) ?: return null
        val name = fileName?.takeIf { it.isNotBlank() } ?: return null
        val mime = contentType?.takeIf { it.isNotBlank() } ?: return null
        return Attachment(key, name, mime, fileSize, isAvailable).takeIf { fileSize > 0 }
    }
}
internal class SignalRLocationPayload {
    var latitude: Double? = null
    var longitude: Double? = null
    fun toLocation(): SharedLocation? {
        return SharedLocation(latitude ?: return null, longitude ?: return null).takeIf { it.isValid() }
    }
}
