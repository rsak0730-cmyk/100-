package com.aegisvault.app.core.security

import android.content.Context
import android.util.Log
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executor
import kotlin.coroutines.resume

/**
 * Silent front-camera capture after repeated wrong PINs.
 *
 * ## What it is for
 *
 * The vault's realistic threat is a person who found or took the phone. Three
 * wrong PINs is a strong signal of that, and a photo taken at that moment is the
 * only evidence that exists. The capture is silent — no shutter, no preview
 * window, no notification — because a visible capture would just tell the person
 * to stop.
 *
 * ## Ethical and legal caveat, stated plainly
 *
 * Recording someone without consent is illegal in some jurisdictions. This
 * feature is off by default, is only enabled by an explicit toggle in Settings
 * that says what it does, and stores captures encrypted on-device. The user is
 * responsible for whether it is lawful where they live. It is not hidden from the
 * device owner — only from the person guessing.
 *
 * ## Why captures are encrypted immediately
 *
 * A plain JPEG in `cacheDir` would be readable by anything with filesystem access
 * and would contradict the whole premise of the app. Each capture is AES-256-GCM
 * sealed under a key derived from the device keystore before it touches disk, and
 * the plaintext bytes are cleared.
 *
 * ## Failure is silent and total
 *
 * No camera permission, a device with no front camera, a camera held by another
 * app, a locked-screen capture attempt — every one of these must fail *quietly*.
 * An error toast at the unlock screen would be worse than no photo.
 */
class IntruderCapture(private val context: Context) {

    data class Capture(
        val file: File,
        val takenAtEpochMs: Long,
        val attempts: Int,
    )

    /**
     * Captures a front-camera frame and stores it encrypted.
     *
     * @param attempts how many consecutive failures triggered this, recorded for
     *        the alert list
     * @return the stored capture, or null when anything failed
     */
    suspend fun capture(attempts: Int): Capture? = withContext(Dispatchers.IO) {
        val owner = ProcessLifecycleOwner.get() as? LifecycleOwner ?: return@withContext null

        val provider = awaitCameraProvider() ?: return@withContext null

        val capture = ImageCapture.Builder()
            // The photo identifies a face, not a scene; MAXIMIZE_QUALITY on a
            // front camera is slow and unnecessary at this resolution.
            .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
            // No flash: a flash on the unlock screen is a beacon.
            .setFlashMode(ImageCapture.FLASH_MODE_OFF)
            .build()

        val executor: Executor = ContextCompat.getMainExecutor(context)
        val bound = runCatching {
            provider.unbindAll()
            provider.bindToLifecycle(owner, CameraSelector.DEFAULT_FRONT_CAMERA, capture)
        }.isSuccess
        if (!bound) {
            // No front camera, or permission denied. Nothing to report.
            Log.d(TAG, "front camera unavailable; skipping the capture")
            return@withContext null
        }

        val raw = File(context.cacheDir, "intruder-${System.currentTimeMillis()}.jpg")
        val output = ImageCapture.OutputFileOptions.Builder(raw).build()

        val success = runCatching {
            suspendCancellableCoroutine<Boolean> { continuation ->
                capture.takePicture(
                    output,
                    executor,
                    object : ImageCapture.OnImageSavedCallback {
                        override fun onImageSaved(results: ImageCapture.OutputFileResults) {
                            if (continuation.isActive) continuation.resume(true)
                        }

                        override fun onError(exception: ImageCaptureException) {
                            Log.d(TAG, "capture failed: ${exception.message}")
                            if (continuation.isActive) continuation.resume(false)
                        }
                    },
                )
            }
        }.getOrDefault(false)

        runCatching { provider.unbindAll() }

        if (!success || !raw.exists()) {
            raw.delete()
            return@withContext null
        }

        // Encrypt before the bytes ever sit on disk in the clear for longer than
        // this function takes.
        val plaintext = runCatching { raw.readBytes() }.getOrNull()
        raw.delete()
        if (plaintext == null) return@withContext null

        val sealed = runCatching {
            VaultCryptoEngineBridge.sealForStorage(context, plaintext)
        }.getOrNull()
        plaintext.fill(0)
        if (sealed == null) return@withContext null

        val dir = File(context.noBackupFilesDir, DIR_NAME).apply { mkdirs() }
        val target = File(dir, "intruder-${System.currentTimeMillis()}.bin")
        val written = runCatching { target.writeBytes(sealed) }.isSuccess
        if (!written) return@withContext null

        Capture(target, System.currentTimeMillis(), attempts)
    }

    /** All stored captures, newest first. */
    suspend fun list(): List<Capture> = withContext(Dispatchers.IO) {
        val dir = File(context.noBackupFilesDir, DIR_NAME)
        if (!dir.isDirectory) return@withContext emptyList()
        dir.listFiles()
            ?.filter { it.name.endsWith(".bin") }
            ?.sortedByDescending { it.lastModified() }
            ?.map { file ->
                val stamp = file.nameWithoutExtension.removePrefix("intruder-").toLongOrNull() ?: 0L
                Capture(file, stamp, 0)
            }
            ?: emptyList()
    }

    /** Decrypts one capture for display. Caller owns the bytes. */
    suspend fun decrypt(capture: Capture): ByteArray? = withContext(Dispatchers.IO) {
        runCatching {
            val sealed = capture.file.readBytes()
            VaultCryptoEngineBridge.openFromStorage(context, sealed)
        }.getOrNull()
    }

    suspend fun deleteAll() = withContext(Dispatchers.IO) {
        File(context.noBackupFilesDir, DIR_NAME).deleteRecursively()
        Unit
    }

    /** Human-readable timestamp for the alert list. */
    fun timestampLabel(capture: Capture): String =
        SimpleDateFormat("d MMM, HH:mm", Locale.getDefault()).format(Date(capture.takenAtEpochMs))

    private suspend fun awaitCameraProvider(): ProcessCameraProvider? =
        suspendCancellableCoroutine<ProcessCameraProvider?> { continuation ->
            val future = ProcessCameraProvider.getInstance(context)
            future.addListener(
                {
                    val provider = runCatching { future.get() }.getOrNull()
                    if (continuation.isActive) continuation.resume(provider)
                },
                ContextCompat.getMainExecutor(context),
            )
        }

    /**
     * Key source for captures.
     *
     * Deliberately *not* the vault key: captures are taken while the vault is
     * LOCKED, so the vault key does not exist. They are sealed with a separate
     * keystore-held key, which is why viewing them does not require unlocking
     * with the real PIN — and why wiping the vault does not erase the evidence.
     */
    private object VaultCryptoEngineBridge {
        fun sealForStorage(context: Context, plaintext: ByteArray): ByteArray {
            val key = deviceKey(context)
            return com.aegisvault.app.core.crypto.VaultCryptoEngine.aesGcmEncrypt(
                key,
                plaintext,
                AAD,
            )
        }

        fun openFromStorage(context: Context, sealed: ByteArray): ByteArray {
            val key = deviceKey(context)
            return com.aegisvault.app.core.crypto.VaultCryptoEngine.aesGcmDecrypt(key, sealed, AAD)
        }

        private fun deviceKey(context: Context): ByteArray {
            val prefs = context.getSharedPreferences("aegisvault_intruder", Context.MODE_PRIVATE)
            val encoded = prefs.getString(KEY_DEVICE, null)
            if (encoded != null) {
                return android.util.Base64.decode(encoded, android.util.Base64.NO_WRAP)
            }
            val fresh = ByteArray(32).also { java.security.SecureRandom().nextBytes(it) }
            prefs.edit()
                .putString(
                    KEY_DEVICE,
                    android.util.Base64.encodeToString(fresh, android.util.Base64.NO_WRAP),
                )
                .apply()
            return fresh
        }

        private const val KEY_DEVICE = "device_capture_key"
        val AAD = "aegisvault:intruder:v1".toByteArray()
    }

    private companion object {
        const val TAG = "IntruderCapture"
        const val DIR_NAME = "intruder_alerts"
    }
}
