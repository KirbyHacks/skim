package dev.rlow.slipstream.bridge

interface CoreBridge {
    fun isAvailable(): Boolean
    fun unavailableReason(): String?
    fun send(input: String): NativeCore.Result
    fun shutdown() {}
}

object NativeCore : CoreBridge {
    private const val LIBRARY_NAME = "slipstream_bridge"

    sealed class Result {
        data class Success(val output: String) : Result()
        data class Failure(val message: String) : Result()
    }

    private val lock = Any()
    private var handle: Long = 0L
    private var loaded = false
    private var loadError: String? = null

    private external fun nativeCreate(): Long
    private external fun nativeHandle(handle: Long, input: ByteArray): ByteArray
    private external fun nativeDestroy(handle: Long)

    override fun isAvailable(): Boolean = synchronized(lock) { ensureHandle() != 0L }

    override fun unavailableReason(): String? = synchronized(lock) {
        if (ensureHandle() != 0L) null else loadError ?: "Native core unavailable."
    }

    override fun send(input: String): Result = synchronized(lock) {
        val h = ensureHandle()
        if (h == 0L) return Result.Failure(loadError ?: "Native core unavailable.")
        try {
            val response = nativeHandle(h, input.toByteArray(Charsets.UTF_8))
            Result.Success(String(response, Charsets.UTF_8))
        } catch (e: UnsatisfiedLinkError) {
            loadError = "Native core library is unavailable."
            Result.Failure(loadError ?: "Native core library is unavailable.")
        } catch (t: Throwable) {
            Result.Failure(t.message ?: "Native core call failed.")
        }
    }

    override fun shutdown() {
        synchronized(lock) {
            val h = handle
            handle = 0L
            if (h != 0L) {
                try {
                    nativeDestroy(h)
                } catch (ignored: Throwable) {
                }
            }
        }
    }

    private fun ensureHandle(): Long {
        if (handle != 0L) return handle
        if (loadError != null) return 0L
        if (!loaded) {
            loaded = true
            try {
                System.loadLibrary(LIBRARY_NAME)
            } catch (e: UnsatisfiedLinkError) {
                loadError = "Native core library is unavailable."
                return 0L
            } catch (t: Throwable) {
                loadError = "Native core library is unavailable."
                return 0L
            }
        }
        return try {
            val created = nativeCreate()
            if (created == 0L) {
                loadError = "Native core could not be created."
                0L
            } else {
                handle = created
                created
            }
        } catch (e: UnsatisfiedLinkError) {
            loadError = "Native core library is unavailable."
            0L
        } catch (t: Throwable) {
            loadError = "Native core failed to start."
            0L
        }
    }
}
