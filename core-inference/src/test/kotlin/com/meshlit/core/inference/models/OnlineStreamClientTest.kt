package com.meshlit.core.inference.models

import kotlinx.coroutines.*
import kotlinx.coroutines.test.runTest
import okhttp3.*
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.util.concurrent.TimeUnit

class OnlineStreamClientTest {

    private lateinit var server: MockWebServer

    @Before fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After fun tearDown() {
        server.shutdown()
    }

    private fun profile(
        protocol: OnlineProtocol = OnlineProtocol.OPENAI_COMPATIBLE,
    ) = OnlineProfile(
        id = "test",
        name = "Test",
        endpoint = "https://example.invalid/v1",
        model = "test-model",
        protocol = protocol,
        enabled = true,
    )

    /** An SSE response built from the given frames. */
    private fun sse(vararg frames: String): MockResponse = MockResponse()
        .setHeader("Content-Type", "text/event-stream")
        .setBody(frames.joinToString("\n\n") + "\n\n")

    @Test fun openAiDeltasAreStreamedToTheCaller() = runTest {
        server.enqueue(
            sse(
                """data: {"choices":[{"delta":{"content":"Hel"}}]}""",
                """data: {"choices":[{"delta":{"content":"lo"}}]}""",
                """data: {"choices":[{"delta":{},"finish_reason":"stop"}]}""",
                "data: [DONE]",
            ),
        )
        val chunks = mutableListOf<String>()
        val result = client().stream(profile(), "key", OnlineStreamRequest(listOf(OnlineMessage("user", "hi")))) { chunks += it }
        assertEquals("Hello", result.text)
        assertEquals("Hello", chunks.joinToString(""))
        assertFalse(result.stoppedEarly)
    }

    @Test fun anthropicDeltasAreDecoded() = runTest {
        server.enqueue(
            sse(
                """data: {"type":"message_start","message":{"usage":{"input_tokens":11}}}""",
                """data: {"type":"content_block_delta","delta":{"type":"text_delta","text":"Hi "}}""",
                """data: {"type":"content_block_delta","delta":{"type":"text_delta","text":"there"}}""",
                """data: {"type":"message_delta","usage":{"output_tokens":3}}""",
            ),
        )
        val result = client().stream(
            profile(OnlineProtocol.ANTHROPIC), "key",
            OnlineStreamRequest(listOf(OnlineMessage("user", "hi"))),
        ) { }
        assertEquals("Hi there", result.text)
        assertEquals(11L, result.inputTokens)
        assertEquals(3L, result.outputTokens)
    }

    @Test fun geminiDeltasAreDecoded() = runTest {
        server.enqueue(
            sse(
                """data: {"candidates":[{"content":{"parts":[{"text":"Bon"}]}}]}""",
                """data: {"candidates":[{"content":{"parts":[{"text":"jour"}]}}]}""",
            ),
        )
        val result = client().stream(
            profile(OnlineProtocol.GEMINI), "key",
            OnlineStreamRequest(listOf(OnlineMessage("user", "hi"))),
        ) { }
        assertEquals("Bonjour", result.text)
    }

    @Test fun aStopSequenceCutsTheStreamEarly() = runTest {
        server.enqueue(
            sse(
                """data: {"choices":[{"delta":{"content":"before "}}]}""",
                """data: {"choices":[{"delta":{"content":"END after"}}]}""",
                """data: {"choices":[{"delta":{"content":"never seen"}}]}""",
            ),
        )
        val chunks = mutableListOf<String>()
        val result = client().stream(
            profile(), "key",
            OnlineStreamRequest(listOf(OnlineMessage("user", "hi")), stopSequences = listOf("END")),
        ) { chunks += it }
        assertTrue(result.stoppedEarly)
        assertEquals("END", result.matchedStop)
        assertEquals("before ", result.text)
        assertEquals("before ", chunks.joinToString(""))
    }

    @Test fun aStopSequenceSplitAcrossDeltasIsCaught() = runTest {
        server.enqueue(
            sse(
                """data: {"choices":[{"delta":{"content":"the answer is E"}}]}""",
                """data: {"choices":[{"delta":{"content":"N"}}]}""",
                """data: {"choices":[{"delta":{"content":"D and more"}}]}""",
            ),
        )
        val result = client().stream(
            profile(), "key",
            OnlineStreamRequest(listOf(OnlineMessage("user", "hi")), stopSequences = listOf("END")),
        ) { }
        assertTrue(result.stoppedEarly)
        assertEquals("END", result.matchedStop)
        assertEquals("the answer is ", result.text)
    }

    @Test fun theRequestCarriesTheStopSequences() = runTest {
        server.enqueue(sse("""data: {"choices":[{"delta":{"content":"ok"}}]}"""))
        client().stream(
            profile(), "key",
            OnlineStreamRequest(listOf(OnlineMessage("user", "hi")), stopSequences = listOf("END", "STOP")),
        ) { }
        val body = server.takeRequest().body.readUtf8()
        assertTrue(body.contains("\"stop\":[\"END\",\"STOP\"]"))
    }

    @Test fun cancellingTheStreamStopsTheRequest() = runTest {
        // A body that never finishes, so only cancellation can stop it.
        server.enqueue(
            MockResponse()
                .setHeader("Content-Type", "text/event-stream")
                .setBody("data: {\"choices\":[{\"delta\":{\"content\":\"x\"}}]}\n\n")
                .setBodyDelay(30, TimeUnit.SECONDS)
        )
        val job = launch(Dispatchers.IO) {
            client().stream(profile(), "key", OnlineStreamRequest(listOf(OnlineMessage("user", "hi")))) { delay(50) }
        }
        delay(300)
        job.cancelAndJoin()
        assertTrue(job.isCancelled)
    }

    @Test fun anHttpErrorIsReported() = runTest {
        server.enqueue(MockResponse().setResponseCode(401).setBody("""{"error":{"message":"bad key"}}"""))
        val failure = runCatching {
            client().stream(profile(), "key", OnlineStreamRequest(listOf(OnlineMessage("user", "hi")))) { }
        }.exceptionOrNull()
        assertNotNull(failure)
        assertTrue(failure!!.message!!.contains("401"))
    }

    @Test fun aDisabledProfileIsRejected() = runTest {
        val disabled = profile().copy(enabled = false)
        val failure = runCatching {
            client().stream(disabled, "key", OnlineStreamRequest(listOf(OnlineMessage("user", "hi")))) { }
        }.exceptionOrNull()
        assertNotNull(failure)
        assertTrue(failure!!.message!!.contains("Enable"))
    }

    /**
     * A client that sends the request to the local mock server while
     * keeping the HTTPS endpoint the profile validation insists on.
     */
    private fun client(): OnlineStreamClient {
        val transport = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(120, TimeUnit.SECONDS)
            .callTimeout(300, TimeUnit.SECONDS)
            .retryOnConnectionFailure(false)
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
        return OnlineStreamClient(transport, server.url("/v1").toString().trimEnd('/'))
    }
}

