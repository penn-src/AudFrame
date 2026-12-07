package com.audframe.app.asr

import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import okio.Buffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

class LocalAsrModelManagerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val modelPayload = ByteArray(16 * 1024) { idx -> ((idx * 31) and 0xFF).toByte() }
    private val tokensPayload = "0 <blank>\n1 你好\n2 世界\n".toByteArray(Charsets.UTF_8)

    @Test
    fun downloadModel_downloadsBothArtifactsAndTransitionsToReadyWithoutPartFiles() = runTest {
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/${LocalAsrModelManager.MODEL_FILE_NAME}" -> MockResponse()
                    .setResponseCode(200)
                    .setBody(Buffer().write(modelPayload))
                "/${LocalAsrModelManager.TOKENS_FILE_NAME}" -> MockResponse()
                    .setResponseCode(200)
                    .setBody(Buffer().write(tokensPayload))
                else -> MockResponse().setResponseCode(404)
            }
        }
        server.start()

        try {
            val rootDir = tempFolder.newFolder("models_ok")
            val manager = LocalAsrModelManager(
                modelsRootDir = rootDir,
                okHttpClient = OkHttpClient(),
                mirrorBaseUrls = listOf(server.url("/").toString()),
                modelFiles = listOf(
                    ModelFileSpec(LocalAsrModelManager.MODEL_FILE_NAME, modelPayload.size.toLong()),
                    ModelFileSpec(LocalAsrModelManager.TOKENS_FILE_NAME, tokensPayload.size.toLong()),
                ),
                wifiChecker = { true },
            )

            assertEquals(LocalAsrModelState.NotInstalled, manager.state.value)
            assertTrue(manager.isOnWifi())

            val result = manager.downloadModel()
            assertTrue("Expected success, got $result", result.isSuccess)

            val readyState = manager.state.value as LocalAsrModelState.Ready
            assertEquals(manager.modelDir, readyState.modelDir)
            assertEquals((modelPayload.size + tokensPayload.size).toLong(), readyState.totalBytes)
            assertTrue(manager.isModelReady())
            assertArrayEquals(modelPayload, manager.modelFile.readBytes())
            assertArrayEquals(tokensPayload, manager.tokensFile.readBytes())

            // Ensure no stray .part files remain.
            val leftoverParts = manager.modelDir.listFiles().orEmpty().filter { it.name.endsWith(".part") }
            assertTrue("Unexpected .part files: $leftoverParts", leftoverParts.isEmpty())
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun downloadModel_fallsBackToSecondaryMirrorWhenPrimaryFails() = runTest {
        val primaryServer = MockWebServer()
        primaryServer.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                MockResponse().setResponseCode(503).setBody("mirror unavailable")
        }

        val secondaryServer = MockWebServer()
        secondaryServer.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/${LocalAsrModelManager.MODEL_FILE_NAME}" -> MockResponse()
                    .setResponseCode(200)
                    .setBody(Buffer().write(modelPayload))
                "/${LocalAsrModelManager.TOKENS_FILE_NAME}" -> MockResponse()
                    .setResponseCode(200)
                    .setBody(Buffer().write(tokensPayload))
                else -> MockResponse().setResponseCode(404)
            }
        }

        primaryServer.start()
        secondaryServer.start()

        try {
            val rootDir = tempFolder.newFolder("models_fallback")
            val manager = LocalAsrModelManager(
                modelsRootDir = rootDir,
                okHttpClient = OkHttpClient(),
                mirrorBaseUrls = listOf(
                    primaryServer.url("/").toString(),
                    secondaryServer.url("/").toString(),
                ),
                modelFiles = listOf(
                    ModelFileSpec(LocalAsrModelManager.MODEL_FILE_NAME, modelPayload.size.toLong()),
                    ModelFileSpec(LocalAsrModelManager.TOKENS_FILE_NAME, tokensPayload.size.toLong()),
                ),
            )

            val result = manager.downloadModel()
            assertTrue("Expected fallback success, got $result", result.isSuccess)
            assertTrue(manager.state.value is LocalAsrModelState.Ready)
            assertArrayEquals(modelPayload, manager.modelFile.readBytes())
            assertArrayEquals(tokensPayload, manager.tokensFile.readBytes())
            assertTrue("Primary mirror should have been attempted first", primaryServer.requestCount >= 1)
            assertEquals(2, secondaryServer.requestCount)
        } finally {
            primaryServer.shutdown()
            secondaryServer.shutdown()
        }
    }

    @Test
    fun downloadModel_resumesWithHttpRangeAfterInterruptedFirstAttempt() = runTest {
        val firstChunkSize = 5_000
        val modelAttempts = AtomicInteger(0)
        val observedRangeHeaders = mutableListOf<String?>()

        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/${LocalAsrModelManager.MODEL_FILE_NAME}" -> {
                    val attempt = modelAttempts.incrementAndGet()
                    val rangeHeader = request.getHeader("Range")
                    observedRangeHeaders.add(rangeHeader)
                    if (attempt == 1) {
                        // Advertise full length via Content-Length AFTER setBody() and disconnect early
                        // so the client writes firstChunkSize bytes into .part and detects truncation.
                        MockResponse()
                            .setResponseCode(200)
                            .setBody(Buffer().write(modelPayload, 0, firstChunkSize))
                            .setHeader("Content-Length", modelPayload.size.toString())
                            .setSocketPolicy(SocketPolicy.DISCONNECT_AT_END)
                    } else {
                        val expectedHeader = "bytes=$firstChunkSize-"
                        assertEquals(expectedHeader, rangeHeader)
                        val remaining = modelPayload.size - firstChunkSize
                        MockResponse()
                            .setResponseCode(206)
                            .setHeader(
                                "Content-Range",
                                "bytes $firstChunkSize-${modelPayload.size - 1}/${modelPayload.size}",
                            )
                            .setHeader("Content-Length", remaining.toString())
                            .setBody(Buffer().write(modelPayload, firstChunkSize, remaining))
                    }
                }
                "/${LocalAsrModelManager.TOKENS_FILE_NAME}" -> MockResponse()
                    .setResponseCode(200)
                    .setBody(Buffer().write(tokensPayload))
                else -> MockResponse().setResponseCode(404)
            }
        }
        server.start()

        try {
            val rootDir = tempFolder.newFolder("models_resume")
            val manager = LocalAsrModelManager(
                modelsRootDir = rootDir,
                okHttpClient = OkHttpClient(),
                mirrorBaseUrls = listOf(server.url("/").toString()),
                modelFiles = listOf(
                    ModelFileSpec(LocalAsrModelManager.MODEL_FILE_NAME, modelPayload.size.toLong()),
                    ModelFileSpec(LocalAsrModelManager.TOKENS_FILE_NAME, tokensPayload.size.toLong()),
                ),
            )

            // First attempt receives partial payload and fails length check, preserving .part file.
            val firstResult = manager.downloadModel()
            assertTrue("First interrupted attempt should fail", firstResult.isFailure)
            assertTrue(manager.state.value is LocalAsrModelState.Error)
            val partFile = File(manager.modelDir, "${LocalAsrModelManager.MODEL_FILE_NAME}.part")
            assertTrue("Expected .part file to be retained", partFile.exists())
            assertEquals(firstChunkSize.toLong(), partFile.length())

            // Second attempt sends Range header and completes the artifact cleanly.
            val secondResult = manager.downloadModel()
            assertTrue("Second resumed attempt should succeed: $secondResult", secondResult.isSuccess)
            assertTrue(manager.state.value is LocalAsrModelState.Ready)
            assertFalse("Part file must be promoted/removed", partFile.exists())
            assertArrayEquals(modelPayload, manager.modelFile.readBytes())
            assertArrayEquals(tokensPayload, manager.tokensFile.readBytes())
            assertEquals(listOf(null, "bytes=$firstChunkSize-"), observedRangeHeaders)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun deleteModel_cleansFilesAndResetsStateToNotInstalled() = runTest {
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/${LocalAsrModelManager.MODEL_FILE_NAME}" -> MockResponse()
                    .setResponseCode(200)
                    .setBody(Buffer().write(modelPayload))
                "/${LocalAsrModelManager.TOKENS_FILE_NAME}" -> MockResponse()
                    .setResponseCode(200)
                    .setBody(Buffer().write(tokensPayload))
                else -> MockResponse().setResponseCode(404)
            }
        }
        server.start()

        try {
            val rootDir = tempFolder.newFolder("models_delete")
            val manager = LocalAsrModelManager(
                modelsRootDir = rootDir,
                okHttpClient = OkHttpClient(),
                mirrorBaseUrls = listOf(server.url("/").toString()),
                modelFiles = listOf(
                    ModelFileSpec(LocalAsrModelManager.MODEL_FILE_NAME, modelPayload.size.toLong()),
                    ModelFileSpec(LocalAsrModelManager.TOKENS_FILE_NAME, tokensPayload.size.toLong()),
                ),
            )

            assertTrue(manager.downloadModel().isSuccess)
            assertTrue(manager.isModelReady())

            manager.deleteModel()

            assertFalse(manager.isModelReady())
            assertFalse(manager.modelFile.exists())
            assertFalse(manager.tokensFile.exists())
            assertEquals(LocalAsrModelState.NotInstalled, manager.state.value)
        } finally {
            server.shutdown()
        }
    }
}
