package com.audframe.app.asr

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Specification of a single downloadable artifact inside a local ASR model bundle.
 */
data class ModelFileSpec(
    val fileName: String,
    val expectedSizeBytes: Long,
)

/**
 * Lifecycle state of the on-demand SenseVoice-Small int8 model bundle.
 */
sealed interface LocalAsrModelState {
    data object NotInstalled : LocalAsrModelState

    data class Downloading(
        val downloadedBytes: Long,
        val totalBytes: Long,
        val currentFile: String,
    ) : LocalAsrModelState

    data class Ready(
        val modelDir: File,
        val totalBytes: Long,
    ) : LocalAsrModelState

    data class Error(
        val message: String,
    ) : LocalAsrModelState
}

/**
 * Manages on-demand downloading, HTTP Range resumability, mirror fallback, and deletion for the
 * local SenseVoice-Small int8 model (`model.int8.onnx` + `tokens.txt`).
 *
 * Model binaries are stored under `File(context.filesDir, "asr_models/sense-voice-int8")` and are
 * never packaged inside the APK assets.
 */
class LocalAsrModelManager(
    modelsRootDir: File,
    private val okHttpClient: OkHttpClient,
    private val mirrorBaseUrls: List<String> = DEFAULT_MIRROR_BASE_URLS,
    private val modelFiles: List<ModelFileSpec> = DEFAULT_MODEL_FILES,
    private val wifiChecker: () -> Boolean = { false },
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {

    constructor(
        context: Context,
        okHttpClient: OkHttpClient = createDefaultOkHttpClient(),
        mirrorBaseUrls: List<String> = DEFAULT_MIRROR_BASE_URLS,
    ) : this(
        modelsRootDir = File(context.filesDir, MODELS_ROOT_DIR_NAME),
        okHttpClient = okHttpClient,
        mirrorBaseUrls = mirrorBaseUrls,
        modelFiles = DEFAULT_MODEL_FILES,
        wifiChecker = { isDeviceOnWifi(context.applicationContext) },
    )

    val modelDir: File = File(modelsRootDir, MODEL_ID)
    val modelFile: File = File(modelDir, MODEL_FILE_NAME)
    val tokensFile: File = File(modelDir, TOKENS_FILE_NAME)

    private val downloadMutex = Mutex()
    private val activeCallRef = AtomicReference<Call?>(null)

    private val _state = MutableStateFlow(computeDiskState())
    val state: StateFlow<LocalAsrModelState> = _state.asStateFlow()

    fun isOnWifi(): Boolean = runCatching { wifiChecker() }.getOrDefault(false)

    fun isModelReady(): Boolean = modelFiles.all { spec ->
        val file = File(modelDir, spec.fileName)
        file.exists() && file.isFile && file.length() > 0L
    }

    fun refreshState(): LocalAsrModelState {
        val diskState = computeDiskState()
        _state.value = diskState
        return diskState
    }

    /**
     * Cancels any in-flight HTTP call immediately while keeping `.part` files intact for resumption.
     */
    fun cancelDownload() {
        activeCallRef.getAndSet(null)?.cancel()
    }

    /**
     * Downloads all missing artifacts of the SenseVoice-Small int8 bundle with dual-mirror fallback
     * and HTTP `Range` resumable `.part` files.
     */
    suspend fun downloadModel(): Result<File> = withContext(ioDispatcher) {
        currentCoroutineContext().ensureActive()
        downloadMutex.withLock {
            if (isModelReady()) {
                val ready = computeDiskState()
                _state.value = ready
                return@withLock Result.success(modelDir)
            }

            if (mirrorBaseUrls.isEmpty()) {
                val msg = "No download mirrors configured for local ASR model"
                _state.value = LocalAsrModelState.Error(msg)
                return@withLock Result.failure(IllegalStateException(msg))
            }

            if (!modelDir.exists() && !modelDir.mkdirs()) {
                val msg = "Failed to create model directory: ${modelDir.absolutePath}"
                _state.value = LocalAsrModelState.Error(msg)
                return@withLock Result.failure(IOException(msg))
            }

            val knownSizes = LinkedHashMap<String, Long>(modelFiles.size).apply {
                for (spec in modelFiles) {
                    val target = File(modelDir, spec.fileName)
                    val initialSize = if (target.exists() && target.length() > 0L) {
                        target.length()
                    } else {
                        spec.expectedSizeBytes.coerceAtLeast(0L)
                    }
                    put(spec.fileName, initialSize)
                }
            }

            try {
                for (spec in modelFiles) {
                    currentCoroutineContext().ensureActive()
                    val targetFile = File(modelDir, spec.fileName)
                    if (targetFile.exists() && targetFile.isFile && targetFile.length() > 0L) {
                        knownSizes[spec.fileName] = targetFile.length()
                        continue
                    }

                    downloadSingleFileWithMirrors(
                        spec = spec,
                        targetFile = targetFile,
                        knownSizes = knownSizes,
                    )
                    knownSizes[spec.fileName] = targetFile.length()
                }

                val totalBytes = modelFiles.sumOf { File(modelDir, it.fileName).length() }
                _state.value = LocalAsrModelState.Ready(modelDir = modelDir, totalBytes = totalBytes)
                Result.success(modelDir)
            } catch (e: CancellationException) {
                activeCallRef.getAndSet(null)?.cancel()
                _state.value = computeDiskState()
                throw e
            } catch (t: Throwable) {
                activeCallRef.getAndSet(null)?.cancel()
                if (!currentCoroutineContext().isActive) {
                    _state.value = computeDiskState()
                    throw CancellationException("Local ASR model download cancelled", t)
                }
                val errorMessage = t.message?.takeIf { it.isNotBlank() } ?: "Local ASR model download failed"
                _state.value = LocalAsrModelState.Error(errorMessage)
                Result.failure(t)
            }
        }
    }

    /**
     * Deletes all downloaded artifacts and temporary `.part` files to reclaim storage.
     */
    suspend fun deleteModel() = withContext(ioDispatcher) {
        cancelDownload()
        downloadMutex.withLock {
            if (modelDir.exists()) {
                modelDir.listFiles()?.forEach { child ->
                    runCatching { child.deleteRecursively() }
                }
                runCatching { modelDir.delete() }
            }
            _state.value = LocalAsrModelState.NotInstalled
        }
    }

    private suspend fun downloadSingleFileWithMirrors(
        spec: ModelFileSpec,
        targetFile: File,
        knownSizes: MutableMap<String, Long>,
    ) {
        val partFile = File(modelDir, "${spec.fileName}$PART_SUFFIX")
        var lastError: Throwable? = null

        for (baseUrl in mirrorBaseUrls) {
            currentCoroutineContext().ensureActive()
            val url = buildArtifactUrl(baseUrl, spec.fileName)
            try {
                downloadArtifactFromUrl(
                    url = url,
                    spec = spec,
                    partFile = partFile,
                    targetFile = targetFile,
                    knownSizes = knownSizes,
                )
                return
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                lastError = t
            }
        }

        throw IOException(
            "All mirrors failed for ${spec.fileName}: ${lastError?.message ?: "unknown error"}",
            lastError,
        )
    }

    private suspend fun downloadArtifactFromUrl(
        url: String,
        spec: ModelFileSpec,
        partFile: File,
        targetFile: File,
        knownSizes: MutableMap<String, Long>,
    ) {
        var existingBytes = if (partFile.exists() && partFile.isFile) partFile.length() else 0L
        val requestBuilder = Request.Builder().url(url).get()
        if (existingBytes > 0L) {
            requestBuilder.header("Range", "bytes=$existingBytes-")
        }

        val call = okHttpClient.newCall(requestBuilder.build())
        activeCallRef.set(call)

        try {
            call.execute().use { response ->
                val code = response.code

                if (code == HTTP_RANGE_NOT_SATISFIABLE) {
                    val rangeTotal = parseContentRangeTotal(response.header("Content-Range"))
                    if (rangeTotal != null && rangeTotal > 0L && existingBytes == rangeTotal) {
                        promotePartToTarget(partFile, targetFile, expectedBytes = rangeTotal)
                        return
                    }
                    // Stale/corrupted .part beyond remote length: discard and let caller retry/fail cleanly.
                    runCatching { partFile.delete() }
                    throw IOException("HTTP 416 for ${spec.fileName} (local=$existingBytes, remote=$rangeTotal)")
                }

                if (code != HTTP_OK && code != HTTP_PARTIAL_CONTENT) {
                    throw IOException("HTTP $code downloading ${spec.fileName} from $url")
                }

                val body = response.body ?: throw IOException("Empty response body for ${spec.fileName}")
                val contentLength = body.contentLength()
                val contentRangeHeader = response.header("Content-Range")

                val appendMode: Boolean
                val expectedFileTotal: Long
                if (code == HTTP_PARTIAL_CONTENT && existingBytes > 0L) {
                    val parsedRange = parseContentRange(contentRangeHeader)
                    if (parsedRange != null && parsedRange.start != existingBytes) {
                        throw IOException(
                            "Range start mismatch for ${spec.fileName}: expected=$existingBytes actual=${parsedRange.start}",
                        )
                    }
                    appendMode = true
                    expectedFileTotal = when {
                        parsedRange != null && parsedRange.total > 0L -> parsedRange.total
                        contentLength > 0L -> existingBytes + contentLength
                        else -> -1L
                    }
                } else {
                    // Server returned 200 OK (full payload): overwrite from byte 0.
                    existingBytes = 0L
                    appendMode = false
                    expectedFileTotal = if (contentLength > 0L) contentLength else -1L
                }

                if (expectedFileTotal > 0L) {
                    knownSizes[spec.fileName] = expectedFileTotal
                }

                val completedBytesBeforeCurrent = computeCompletedBytesExcluding(spec.fileName)
                var currentFileBytes = existingBytes
                emitProgress(
                    downloadedBytes = completedBytesBeforeCurrent + currentFileBytes,
                    totalBytes = computeTotalEstimatedBytes(knownSizes, completedBytesBeforeCurrent + currentFileBytes),
                    currentFile = spec.fileName,
                )

                var lastEmitTimeNs = System.nanoTime()
                val buffer = ByteArray(IO_BUFFER_BYTES)

                body.byteStream().use { input ->
                    FileOutputStream(partFile, appendMode).use { output ->
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val read = input.read(buffer)
                            if (read < 0) break
                            if (read == 0) continue

                            output.write(buffer, 0, read)
                            currentFileBytes += read

                            val nowNs = System.nanoTime()
                            if (nowNs - lastEmitTimeNs >= PROGRESS_EMIT_INTERVAL_NS) {
                                lastEmitTimeNs = nowNs
                                emitProgress(
                                    downloadedBytes = completedBytesBeforeCurrent + currentFileBytes,
                                    totalBytes = computeTotalEstimatedBytes(
                                        knownSizes,
                                        completedBytesBeforeCurrent + currentFileBytes,
                                    ),
                                    currentFile = spec.fileName,
                                )
                            }
                        }
                        output.flush()
                    }
                }

                emitProgress(
                    downloadedBytes = completedBytesBeforeCurrent + currentFileBytes,
                    totalBytes = computeTotalEstimatedBytes(knownSizes, completedBytesBeforeCurrent + currentFileBytes),
                    currentFile = spec.fileName,
                )

                promotePartToTarget(
                    partFile = partFile,
                    targetFile = targetFile,
                    expectedBytes = expectedFileTotal,
                )
            }
        } catch (e: CancellationException) {
            call.cancel()
            throw e
        } finally {
            activeCallRef.compareAndSet(call, null)
        }
    }

    private fun promotePartToTarget(
        partFile: File,
        targetFile: File,
        expectedBytes: Long,
    ) {
        val actualBytes = partFile.length()
        if (actualBytes <= 0L) {
            throw IOException("Downloaded artifact is empty: ${partFile.name}")
        }
        if (expectedBytes > 0L && actualBytes != expectedBytes) {
            throw IOException(
                "Incomplete download for ${targetFile.name}: got $actualBytes bytes, expected $expectedBytes bytes",
            )
        }
        if (targetFile.exists() && !targetFile.delete()) {
            throw IOException("Unable to overwrite existing file: ${targetFile.absolutePath}")
        }
        if (!partFile.renameTo(targetFile)) {
            Files.move(
                partFile.toPath(),
                targetFile.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
            )
        }
    }

    private fun emitProgress(downloadedBytes: Long, totalBytes: Long, currentFile: String) {
        _state.value = LocalAsrModelState.Downloading(
            downloadedBytes = downloadedBytes,
            totalBytes = maxOf(totalBytes, downloadedBytes),
            currentFile = currentFile,
        )
    }

    private fun computeCompletedBytesExcluding(currentFileName: String): Long = modelFiles.sumOf { spec ->
        if (spec.fileName == currentFileName) {
            0L
        } else {
            val file = File(modelDir, spec.fileName)
            if (file.exists() && file.isFile) file.length() else 0L
        }
    }

    private fun computeTotalEstimatedBytes(
        knownSizes: Map<String, Long>,
        downloadedFloor: Long,
    ): Long = maxOf(knownSizes.values.sum(), downloadedFloor)

    private fun computeDiskState(): LocalAsrModelState {
        if (!isModelReady()) {
            return LocalAsrModelState.NotInstalled
        }
        val totalBytes = modelFiles.sumOf { File(modelDir, it.fileName).length() }
        return LocalAsrModelState.Ready(modelDir = modelDir, totalBytes = totalBytes)
    }

    private fun buildArtifactUrl(baseUrl: String, fileName: String): String {
        val trimmed = baseUrl.trimEnd('/')
        return "$trimmed/$fileName"
    }

    private data class ParsedContentRange(val start: Long, val end: Long, val total: Long)

    private fun parseContentRange(header: String?): ParsedContentRange? {
        if (header.isNullOrBlank()) return null
        val match = CONTENT_RANGE_REGEX.matchEntire(header.trim()) ?: return null
        val start = match.groupValues[1].toLongOrNull() ?: return null
        val end = match.groupValues[2].toLongOrNull() ?: return null
        val total = match.groupValues[3].toLongOrNull() ?: -1L
        return ParsedContentRange(start = start, end = end, total = total)
    }

    private fun parseContentRangeTotal(header: String?): Long? {
        if (header.isNullOrBlank()) return null
        val match = CONTENT_RANGE_UNSATISFIED_REGEX.matchEntire(header.trim()) ?: return null
        return match.groupValues[1].toLongOrNull()
    }

    companion object {
        const val MODELS_ROOT_DIR_NAME: String = "asr_models"
        const val MODEL_ID: String = "sense-voice-int8"
        const val MODEL_FILE_NAME: String = "model.int8.onnx"
        const val TOKENS_FILE_NAME: String = "tokens.txt"
        const val EXPECTED_MODEL_BYTES: Long = 237_115_547L
        const val EXPECTED_TOKENS_BYTES: Long = 315_894L

        val DEFAULT_MIRROR_BASE_URLS: List<String> = listOf(
            "https://hf-mirror.com/csukuangfj/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-int8-2025-09-09/resolve/main/",
            "https://huggingface.co/csukuangfj/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-int8-2025-09-09/resolve/main/",
        )

        val DEFAULT_MODEL_FILES: List<ModelFileSpec> = listOf(
            ModelFileSpec(fileName = MODEL_FILE_NAME, expectedSizeBytes = EXPECTED_MODEL_BYTES),
            ModelFileSpec(fileName = TOKENS_FILE_NAME, expectedSizeBytes = EXPECTED_TOKENS_BYTES),
        )

        private const val PART_SUFFIX: String = ".part"
        private const val IO_BUFFER_BYTES: Int = 32 * 1024
        private const val PROGRESS_EMIT_INTERVAL_NS: Long = 100_000_000L // 100 ms
        private const val HTTP_OK: Int = 200
        private const val HTTP_PARTIAL_CONTENT: Int = 206
        private const val HTTP_RANGE_NOT_SATISFIABLE: Int = 416

        private val CONTENT_RANGE_REGEX = Regex("""^bytes\s+(\d+)-(\d+)/(\d+|\*)$""", RegexOption.IGNORE_CASE)
        private val CONTENT_RANGE_UNSATISFIED_REGEX = Regex("""^bytes\s+\*/(\d+)$""", RegexOption.IGNORE_CASE)

        fun createDefaultOkHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()

        internal fun isDeviceOnWifi(context: Context): Boolean = runCatching {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                ?: return false
            val activeNetwork = cm.activeNetwork ?: return false
            val capabilities = cm.getNetworkCapabilities(activeNetwork) ?: return false
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
        }.getOrDefault(false)
    }
}
