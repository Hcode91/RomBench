package com.rombench.app.jni

import android.content.Context
import android.net.Uri
import com.rombench.app.util.LogStream
import com.rombench.core.converter.NativeToolBridge
import com.rombench.core.converter.NativeToolRegistry
import com.rombench.core.converter.ProgressListener
import java.io.File

fun interface NativeProgressCallback {
    fun onProgress(percent: Int, message: String)
}

fun interface NativeLogCallback {
    fun onLog(line: String)
}

/**
 * Optional JNI bridge compatible with libcia3ds (MIT-licensed Project_CTR ctrtool + makerom wrapper
 * from cia3ds-android). When libcia3ds.so is compiled via Android NDK and packaged in jniLibs/,
 * RomBench automatically enables on-device decryption of encrypted .cia/.3ds files using
 * user-supplied seeddb.bin. Without libcia3ds.so, RomBench seamlessly uses its built-in
 * pure-Kotlin CiaToCciConverter for decrypted titles.
 */
object Cia3dsBridge {

    val isNativeAvailable: Boolean = try {
        System.loadLibrary("cia3ds")
        true
    } catch (_: UnsatisfiedLinkError) {
        false
    }

    private external fun nativeDecryptCia(
        inFd: Int,
        outFd: Int,
        seedDbPath: String,
        tmpDir: String,
        originalName: String,
        wantCci: Boolean,
        progress: NativeProgressCallback?,
        log: NativeLogCallback?
    ): Int

    private external fun nativeVersion(): String
    private external fun nativeCancel()

    fun versionOrNull(): String? = if (isNativeAvailable) runCatching { nativeVersion() }.getOrNull() else null

    fun cancelIfRunning() {
        if (isNativeAvailable) {
            runCatching { nativeCancel() }
        }
    }

    fun getUserSeedDbFile(context: Context): File =
        File(context.filesDir, "keys/seeddb.bin")

    fun hasUserSeedDb(context: Context): Boolean =
        getUserSeedDbFile(context).let { it.exists() && it.length() > 0L }

    fun decryptUriWithNative(
        context: Context,
        inputUri: Uri,
        outputUri: Uri,
        originalName: String,
        wantCci: Boolean,
        listener: ProgressListener?
    ): Int {
        check(isNativeAvailable) {
            "libcia3ds.so native NDK library is not bundled in this build."
        }
        val seedDb = getUserSeedDbFile(context)
        val tmpDir = File(context.cacheDir, "cia3ds_work").apply { mkdirs() }
        val cr = context.contentResolver
        val inPfd = cr.openFileDescriptor(inputUri, "r")
            ?: throw IllegalStateException("Cannot open input file descriptor")
        val outPfd = cr.openFileDescriptor(outputUri, "rwt")
            ?: run {
                inPfd.close()
                throw IllegalStateException("Cannot open output file descriptor")
            }

        return try {
            nativeDecryptCia(
                inFd = inPfd.fd,
                outFd = outPfd.fd,
                seedDbPath = if (seedDb.exists()) seedDb.absolutePath else "",
                tmpDir = tmpDir.absolutePath,
                originalName = originalName,
                wantCci = wantCci,
                progress = NativeProgressCallback { pct, msg ->
                    listener?.onProgress((pct / 100f).coerceIn(0f, 1f), msg)
                },
                log = NativeLogCallback { line ->
                    LogStream.append(line)
                }
            )
        } finally {
            runCatching { inPfd.close() }
            runCatching { outPfd.close() }
        }
    }

    fun registerWithCoreRegistry() {
        NativeToolRegistry.register(object : NativeToolBridge {
            override val toolId: String = "cia3ds_decrypt"
            override fun isLibraryLoaded(): Boolean = isNativeAvailable
            override fun execute(
                inputFile: File,
                outputFile: File,
                options: Map<String, String>,
                listener: ProgressListener?
            ) {
                throw UnsupportedOperationException("Use Cia3dsBridge.decryptUriWithNative() for FD-based execution.")
            }
        })
    }
}
