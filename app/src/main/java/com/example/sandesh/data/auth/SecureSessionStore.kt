/*
 * SecureSessionStore encrypts Sandesh sessions and durably blocks restoration after sign-out.
 */
package com.example.sandesh.data.auth

import android.content.Context
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.util.AtomicFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONException
import org.json.JSONObject
import java.io.DataInputStream
import java.io.EOFException
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.net.URI
import java.net.URISyntaxException
import java.nio.ByteBuffer
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.MessageDigest
import java.security.ProviderException
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong
import javax.crypto.BadPaddingException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

private const val RecordVersion = 1
private const val VersionBytes = 4
private const val IvBytes = 12
private const val TagBits = 128
private const val TagBytes = TagBits / 8
private const val MaxRecordBytes = 64 * 1024
private const val KeystoreProvider = "AndroidKeyStore"
private const val CipherTransformation = "AES/GCM/NoPadding"
private const val SessionDirectory = "sandesh-sessions"
private const val KeyAliasPrefix = "com.example.sandesh.auth.session."
private val SignedOutMarker = "sandesh-signed-out-v1\n".toByteArray(Charsets.US_ASCII)
private val SessionFileName = Regex("[0-9a-f]{64}[.]session(?:[.]bak)?")
private val storageLock = Mutex()
private val storageGeneration = AtomicLong()

internal class SecureSessionStore(context: Context) {
    private val applicationContext = context.applicationContext

    class SessionRecord(
        val token: String,
        val userId: String,
        val userName: String,
        val mobileNumber: String?,
        val expiresAtMillis: Long,
        val backendOrigin: String
    ) {
        override fun toString(): String = "SessionRecord(redacted)"
    }

    // Success means restoration is durably blocked. Cleanup can still be incomplete.
    class Invalidation(
        val markerCommitted: Boolean,
        val credentialsRemoved: Boolean,
        val keyRetired: Boolean
    ) {
        val cleanupComplete: Boolean get() = credentialsRemoved && keyRetired
    }

    sealed interface Result<out T> {
        class Success<T>(val value: T) : Result<T>
        data object NoStoredSession : Result<Nothing>
        data object RestorationBlocked : Result<Nothing>
        data object RestorationStateUnknown : Result<Nothing>
        data object InvalidationFailed : Result<Nothing>
        data object CorruptedRecord : Result<Nothing>
        data object KeyUnavailable : Result<Nothing>
        data object OriginMismatch : Result<Nothing>
        data object UnsupportedFormat : Result<Nothing>
        data object TemporaryFailure : Result<Nothing>
        data object InvalidSession : Result<Nothing>
        data object StaleOperation : Result<Nothing>
    }

    // Capture before launching work. Also guard publication with the coordinator's session generation.
    fun currentGeneration(): Long = storageGeneration.get()

    // Capture the returned generation for the authentication request and its eventual save.
    suspend fun blockRestorationForReplacement(
        expectedBackendOrigin: String,
        expectedGeneration: Long
    ): Result<Long> = access(expectedGeneration) {
        val storage = storageFor(expectedBackendOrigin) ?: return@access Result.OriginMismatch
        currentCoroutineContext().ensureActive()
        val generation = storageGeneration.incrementAndGet()
        if (commitSignedOutMarker(storage)) Result.Success(generation) else Result.InvalidationFailed
    }

    suspend fun save(
        session: SessionRecord,
        expectedBackendOrigin: String,
        expectedGeneration: Long
    ): Result<Unit> = access(expectedGeneration) {
        val storage = storageFor(expectedBackendOrigin) ?: return@access Result.OriginMismatch
        if (canonicalOrigin(session.backendOrigin) != storage.origin) return@access Result.OriginMismatch
        if (!session.isWellFormed()) return@access Result.InvalidSession

        val plain = JSONObject()
            .put("token", session.token)
            .put("userId", session.userId)
            .put("userName", session.userName)
            .put("mobileNumber", session.mobileNumber ?: JSONObject.NULL)
            .put("expiresAtMillis", session.expiresAtMillis)
            .put("backendOrigin", storage.origin)
            .toString()
            .toByteArray(Charsets.UTF_8)

        val encoded = try {
            if (plain.size > MaxRecordBytes - VersionBytes - IvBytes - TagBytes) {
                return@access Result.InvalidSession
            }

            currentCoroutineContext().ensureActive()
            if (!commitSignedOutMarker(storage)) return@access Result.InvalidationFailed
            currentCoroutineContext().ensureActive()

            val keyStore = openKeystore()
            val key = if (keyStore.containsAlias(storage.keyAlias)) {
                readKey(keyStore, storage.keyAlias) ?: return@access Result.KeyUnavailable
            } else {
                // A retired key may be replaced only after old ciphertext is blocked from restoration.
                generateKey(storage.keyAlias)
            }

            val cipher = Cipher.getInstance(CipherTransformation)
            cipher.init(Cipher.ENCRYPT_MODE, key)
            val iv = cipher.iv
            if (iv.size != IvBytes) return@access Result.TemporaryFailure
            cipher.updateAAD(associatedData(RecordVersion, storage.origin))
            val ciphertext = cipher.doFinal(plain)
            if (ciphertext.size != plain.size + TagBytes) return@access Result.TemporaryFailure

            ByteBuffer.allocate(VersionBytes + IvBytes + ciphertext.size)
                .putInt(RecordVersion)
                .put(iv)
                .put(ciphertext)
                .array()
        } finally {
            plain.fill(0)
        }

        currentCoroutineContext().ensureActive()
        writeRecord(storage.file, encoded)
        val verified = verifyStorage {
            !exists(storage.backupFile) && !exists(storage.stagingFile) &&
                readRecord(storage.file).contentEquals(encoded)
        }
        if (!verified) return@access Result.TemporaryFailure
        syncDirectory(storage.directory)

        currentCoroutineContext().ensureActive()
        // Advance only on verified publication so the same attempt can retry a failed save.
        if (!removeSignedOutMarker(storage)) return@access Result.TemporaryFailure
        storageGeneration.incrementAndGet()
        Result.Success(Unit)
    }

    suspend fun restore(
        expectedBackendOrigin: String,
        expectedGeneration: Long
    ): Result<SessionRecord> = access(expectedGeneration) {
        val storage = storageFor(expectedBackendOrigin) ?: return@access Result.OriginMismatch
        when (markerState(storage)) {
            MarkerState.SignedOut -> return@access Result.RestorationBlocked
            MarkerState.Unknown -> return@access Result.RestorationStateUnknown
            MarkerState.Absent -> Unit
        }
        if (!hasCommittedRecord(storage)) {
            return@access if (hasOtherOriginRecord(storage)) {
                Result.OriginMismatch
            } else {
                Result.NoStoredSession
            }
        }

        val encoded = readRecord(storage.file)
        val buffer = ByteBuffer.wrap(encoded)
        val version = buffer.getInt()
        if (version != RecordVersion) return@access Result.UnsupportedFormat
        if (buffer.remaining() <= IvBytes + TagBytes) return@access Result.CorruptedRecord
        val iv = ByteArray(IvBytes).also { buffer.get(it) }
        val ciphertext = ByteArray(buffer.remaining()).also { buffer.get(it) }

        // Restore only reads an existing key. Key creation happens behind the signed-out marker.
        val key = readKey(openKeystore(), storage.keyAlias) ?: return@access Result.KeyUnavailable
        val cipher = Cipher.getInstance(CipherTransformation)
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TagBits, iv))
        cipher.updateAAD(associatedData(version, storage.origin))
        val plain = cipher.doFinal(ciphertext)
        try {
            parseSession(JSONObject(String(plain, Charsets.UTF_8)), storage.origin)
        } catch (_: JSONException) {
            Result.CorruptedRecord
        } finally {
            plain.fill(0)
        }
    }

    suspend fun clear(
        expectedBackendOrigin: String,
        expectedGeneration: Long
    ): Result<Invalidation> = access(expectedGeneration) {
        val storage = storageFor(expectedBackendOrigin) ?: return@access Result.OriginMismatch
        currentCoroutineContext().ensureActive()
        storageGeneration.incrementAndGet()

        val markerCommitted = commitSignedOutMarker(storage)
        verifyStorage {
            storage.file.delete()
            // AtomicFile on older Android versions may leave the newer staging filename alone.
            storage.stagingFile.delete()
        }
        val credentialsRemoved = verifyStorage {
            if (hasCommittedRecord(storage) || exists(storage.stagingFile)) return@verifyStorage false
            val directory = if (exists(storage.directory)) storage.directory else applicationContext.noBackupFilesDir
            syncDirectory(directory)
            true
        }
        verifyStorage {
            val keyStore = openKeystore()
            if (keyStore.containsAlias(storage.keyAlias)) keyStore.deleteEntry(storage.keyAlias)
            true
        }
        val keyRetired = verifyStorage { !openKeystore().containsAlias(storage.keyAlias) }

        // Either independent cleanup can block restoration if the marker could not be committed.
        if (markerCommitted || credentialsRemoved || keyRetired) {
            Result.Success(Invalidation(markerCommitted, credentialsRemoved, keyRetired))
        } else {
            Result.InvalidationFailed
        }
    }

    private enum class MarkerState { Absent, SignedOut, Unknown }

    private fun markerState(storage: OriginStorage): MarkerState {
        val signedOut = verifyStorage {
            if (exists(storage.markerStage) || exists(storage.markerBackup)) return MarkerState.Unknown
            if (!exists(storage.marker)) return MarkerState.Absent

            DataInputStream(FileInputStream(storage.marker)).use { input ->
                val bytes = ByteArray(SignedOutMarker.size)
                input.readFully(bytes)
                bytes.contentEquals(SignedOutMarker) && input.read() == -1
            }
        }
        return if (signedOut) MarkerState.SignedOut else MarkerState.Unknown
    }

    private fun commitSignedOutMarker(storage: OriginStorage): Boolean = verifyStorage {
        val directory = storage.directory
        if (!directory.isDirectory && !directory.mkdirs() && !directory.isDirectory) {
            return@verifyStorage false
        }
        syncDirectory(applicationContext.noBackupFilesDir)

        if (markerState(storage) != MarkerState.SignedOut) {
            // Leave the staging file in place on failure so restore sees an ambiguous marker.
            FileOutputStream(storage.markerStage).use { output ->
                output.write(SignedOutMarker)
                output.fd.sync()
            }
            Os.rename(storage.markerStage.absolutePath, storage.marker.absolutePath)
            storage.markerBackup.delete()
        }
        syncDirectory(directory)
        markerState(storage) == MarkerState.SignedOut
    }

    private fun removeSignedOutMarker(storage: OriginStorage): Boolean = verifyStorage {
        if (markerState(storage) != MarkerState.SignedOut || !storage.marker.delete()) {
            return@verifyStorage false
        }
        syncDirectory(storage.directory)
        markerState(storage) == MarkerState.Absent
    }

    private fun syncDirectory(directory: File) {
        try {
            // A nonblocking open avoids waiting on a pipe if this path is not a directory.
            var flags = OsConstants.O_RDONLY or OsConstants.O_NONBLOCK
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                flags = flags or OsConstants.O_CLOEXEC
            }
            val descriptor = Os.open(directory.absolutePath, flags, 0)
            try {
                if (!OsConstants.S_ISDIR(Os.fstat(descriptor).st_mode)) {
                    throw IOException("Expected a directory for synchronization.")
                }
                Os.fsync(descriptor)
            } finally {
                Os.close(descriptor)
            }
        } catch (_: ErrnoException) {
            throw IOException()
        }
    }

    private inline fun verifyStorage(check: () -> Boolean): Boolean = try {
        check()
    } catch (_: IOException) {
        false
    } catch (_: ErrnoException) {
        false
    } catch (_: SecurityException) {
        false
    } catch (_: GeneralSecurityException) {
        false
    } catch (_: ProviderException) {
        false
    }

    private suspend fun <T> access(
        expectedGeneration: Long,
        action: suspend () -> Result<T>
    ): Result<T> = withContext(Dispatchers.IO) {
        storageLock.withLock {
            if (expectedGeneration != storageGeneration.get()) return@withLock Result.StaleOperation
            try {
                action()
            } catch (_: KeyPermanentlyInvalidatedException) {
                Result.KeyUnavailable
            } catch (_: BadPaddingException) {
                // GCM authentication failures are reported as BadPaddingException on some providers.
                Result.CorruptedRecord
            } catch (_: MalformedRecordException) {
                Result.CorruptedRecord
            } catch (_: GeneralSecurityException) {
                Result.TemporaryFailure
            } catch (_: ProviderException) {
                Result.TemporaryFailure
            } catch (_: SecurityException) {
                Result.TemporaryFailure
            } catch (_: IOException) {
                Result.TemporaryFailure
            }
        }
    }

    private fun storageFor(backendOrigin: String): OriginStorage? {
        val origin = canonicalOrigin(backendOrigin) ?: return null
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(origin.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(Locale.ROOT, it.toInt() and 0xff) }
        val directory = File(applicationContext.noBackupFilesDir, SessionDirectory)
        return OriginStorage(origin, directory, digest)
    }

    private fun hasOtherOriginRecord(storage: OriginStorage): Boolean {
        val directory = storage.directory
        if (!exists(directory)) return false
        val names = directory.list() ?: throw IOException()
        val expectedName = storage.file.baseFile.name
        return names.any {
            SessionFileName.matches(it) && it != expectedName && it != "$expectedName.bak"
        }
    }

    private fun hasCommittedRecord(storage: OriginStorage): Boolean =
        exists(storage.file.baseFile) || exists(storage.backupFile)

    private fun exists(file: File): Boolean {
        return try {
            Os.lstat(file.absolutePath)
            true
        } catch (failure: ErrnoException) {
            if (failure.errno == OsConstants.ENOENT) false else throw IOException()
        }
    }

    private fun readRecord(file: AtomicFile): ByteArray = file.openRead().use { stream ->
        val size = try {
            Os.fstat(stream.fd).st_size
        } catch (_: ErrnoException) {
            throw IOException()
        }
        if (size !in VersionBytes.toLong()..MaxRecordBytes.toLong()) throw MalformedRecordException()
        val bytes = ByteArray(size.toInt())
        val input = DataInputStream(stream)
        try {
            input.readFully(bytes)
        } catch (_: EOFException) {
            throw MalformedRecordException()
        }
        if (input.read() != -1) throw MalformedRecordException()
        bytes
    }

    private suspend fun writeRecord(file: AtomicFile, bytes: ByteArray) {
        val stream = file.startWrite()
        var committed = false
        try {
            stream.write(bytes)
            // AtomicFile.finishWrite does not return a status. Sync explicitly and verify by reading back.
            stream.fd.sync()
            currentCoroutineContext().ensureActive()
            file.finishWrite(stream)
            committed = true
        } finally {
            if (!committed) runCatching { file.failWrite(stream) }
        }
    }

    private fun parseSession(json: JSONObject, expectedOrigin: String): Result<SessionRecord> {
        val origin = json.opt("backendOrigin") as? String ?: return Result.CorruptedRecord
        if (origin != expectedOrigin) return Result.OriginMismatch
        val token = json.opt("token") as? String ?: return Result.CorruptedRecord
        val userId = json.opt("userId") as? String ?: return Result.CorruptedRecord
        val userName = json.opt("userName") as? String ?: return Result.CorruptedRecord
        val mobileNumber = json.opt("mobileNumber") as? String
        if (!json.isNull("mobileNumber") && mobileNumber == null) return Result.CorruptedRecord
        val expiry = when (val value = json.opt("expiresAtMillis")) {
            is Long -> value
            is Int -> value.toLong()
            else -> return Result.CorruptedRecord
        }
        val session = SessionRecord(token, userId, userName, mobileNumber, expiry, origin)
        return if (session.isWellFormed()) Result.Success(session) else Result.CorruptedRecord
    }

    private fun SessionRecord.isWellFormed(): Boolean =
        token.isNotBlank() && token.length <= 16_384 &&
            userId.isNotBlank() && userId.length <= 128 &&
            userName.length <= 1_024 && (mobileNumber?.length ?: 0) <= 64 && expiresAtMillis > 0L

    private fun openKeystore(): KeyStore =
        KeyStore.getInstance(KeystoreProvider).apply { load(null) }

    private fun readKey(keyStore: KeyStore, alias: String): SecretKey? =
        (keyStore.getKey(alias, null) as? SecretKey)?.takeIf { it.algorithm == KeyProperties.KEY_ALGORITHM_AES }

    private fun generateKey(alias: String): SecretKey {
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KeystoreProvider)
        generator.init(
            KeyGenParameterSpec.Builder(
                alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setKeySize(256)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true)
                .setUserAuthenticationRequired(false)
                .build()
        )
        return generator.generateKey()
    }

    private fun associatedData(version: Int, origin: String): ByteArray {
        val originBytes = origin.toByteArray(Charsets.UTF_8)
        return ByteBuffer.allocate(VersionBytes + originBytes.size)
            .putInt(version)
            .put(originBytes)
            .array()
    }

    private fun canonicalOrigin(value: String): String? {
        if (value.length !in 1..512) return null
        return try {
            val uri = URI(value)
            val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: return null
            val host = uri.host?.lowercase(Locale.ROOT) ?: return null
            if (scheme != "https" && (scheme != "http" || host != "localhost")) return null
            if (uri.rawUserInfo != null || uri.rawQuery != null || uri.rawFragment != null ||
                (!uri.rawPath.isNullOrEmpty() && uri.rawPath != "/")
            ) return null
            val port = uri.port
            if (port != -1 && port !in 1..65_535) return null
            val defaultPort = if (scheme == "https") 443 else 80
            URI(scheme, null, host, if (port == defaultPort) -1 else port, null, null, null)
                .toASCIIString()
        } catch (_: URISyntaxException) {
            null
        }
    }

    private class OriginStorage(val origin: String, val directory: File, digest: String) {
        val file = AtomicFile(File(directory, "$digest.session"))
        val keyAlias = KeyAliasPrefix + digest
        val backupFile = File(file.baseFile.path + ".bak")
        val stagingFile = File(file.baseFile.path + ".new")
        val marker = File(directory, "$digest.signed-out")
        val markerBackup = File(marker.path + ".bak")
        val markerStage = File(marker.path + ".new")
    }

    private class MalformedRecordException : IOException()
}
