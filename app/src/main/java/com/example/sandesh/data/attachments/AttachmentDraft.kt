package com.example.sandesh.data.attachments

import android.net.Uri
import com.example.sandesh.model.Attachment

internal enum class AttachmentDraftStatus {
    Selected,
    Uploading,
    Uploaded,
    Failed,
    RetryRequired,
    Cancelled,
}

internal data class AttachmentDraft(
    val key: String,
    val uri: String,
    val fileName: String,
    val contentType: String,
    val fileSize: Long,
    val isImage: Boolean,
    val status: AttachmentDraftStatus = AttachmentDraftStatus.Selected,
    val uploaded: Attachment? = null,
    val error: String? = null,
) {
    val localUri: Uri get() = Uri.parse(uri)
    override fun toString(): String = "AttachmentDraft(size=$fileSize,status=$status)"
}
