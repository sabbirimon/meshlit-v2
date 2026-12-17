package com.meshlit.core.inference.models

import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class ChatControlExecutorTest {

    /** Records what the executor asked the host to do. */
    private class RecordingPorts : ChatControlPorts {
        var saved: ChatControlSettings? = null
        var saveFails = false
        var loadOutcome: ChatControlOutcome? = null
        var loadedId: String? = null
        var unloadCalled = false
        var serverStarted = false
        var serverStopped = false
        var clusterAsked = false

        override suspend fun loadModel(modelId: String): ChatControlOutcome {
            loadedId = modelId
            return loadOutcome ?: ChatControlOutcome.ok("Load model", "Loaded $modelId")
        }

        override suspend fun unloadModel(): ChatControlOutcome {
            unloadCalled = true
            return ChatControlOutcome.ok("Unload model", "Unloaded")
        }

        override suspend fun startServer(): ChatControlOutcome {
            serverStarted = true
            return ChatControlOutcome.ok("Start server", "Started")
        }

        override suspend fun stopServer(): ChatControlOutcome {
            serverStopped = true
            return ChatControlOutcome.ok("Stop server", "Stopped")
        }

        override suspend fun clusterStatus(): ChatControlOutcome {
            clusterAsked = true
            return ChatControlOutcome.ok("Cluster status", "2 peers")
        }

        override suspend fun showSettings(settings: ChatControlSettings): ChatControlOutcome =
            ChatControlOutcome.ok("Settings", "context=${settings.contextSize}")

        override suspend fun saveSettings(settings: ChatControlSettings): ChatControlOutcome {
            if (saveFails) return ChatControlOutcome.failed("Settings", "Could not write settings")
            saved = settings
            return ChatControlOutcome.ok("Settings", "Settings updated")
        }
    }

    private val settings = ChatControlSettings()

    @Test fun theContextLengthIsChangedAndSaved() = runTest {
        val ports = RecordingPorts()
        val outcome = ChatControlExecutor.execute(ChatControlCommand.SetContext(4096), settings, ChatControlStatus(), ports)
        assertTrue(outcome.succeeded)
        assertEquals(4096, ports.saved?.contextSize)
        assertTrue(outcome.message.contains("4096"))
    }

    @Test fun anOutOfRangeValueIsRejectedAndNothingIsSaved() = runTest {
        val ports = RecordingPorts()
        val outcome = ChatControlExecutor.execute(ChatControlCommand.SetContext(99999), settings, ChatControlStatus(), ports)
        assertFalse(outcome.succeeded)
        assertNull(ports.saved)
        assertTrue(outcome.message.contains("between"))
    }

    @Test fun aFailedSaveIsReportedRatherThanSwallowed() = runTest {
        val ports = RecordingPorts().apply { saveFails = true }
        val outcome = ChatControlExecutor.execute(ChatControlCommand.SetTemperature(0.9), settings, ChatControlStatus(), ports)
        assertFalse(outcome.succeeded)
        assertTrue(outcome.message.contains("Could not write settings"))
    }

    @Test fun theTemperatureAndTopPAreChanged() = runTest {
        val ports = RecordingPorts()
        ChatControlExecutor.execute(ChatControlCommand.SetTemperature(0.3), settings, ChatControlStatus(), ports)
        assertEquals(0.3f, ports.saved?.temperature)
        ChatControlExecutor.execute(ChatControlCommand.SetTopP(0.7), settings, ChatControlStatus(), ports)
        assertEquals(0.7f, ports.saved?.topP)
    }

    @Test fun theThreadCountIsChanged() = runTest {
        val ports = RecordingPorts()
        val outcome = ChatControlExecutor.execute(ChatControlCommand.SetThreads(6), settings, ChatControlStatus(), ports)
        assertTrue(outcome.succeeded)
        assertEquals(6, ports.saved?.threads)
    }

    @Test fun gpuOffloadIsStoredAsARatio() = runTest {
        val ports = RecordingPorts()
        ChatControlExecutor.execute(ChatControlCommand.SetGpuOffload(true), settings, ChatControlStatus(), ports)
        assertEquals(true, ports.saved?.gpuOffload)
        assertEquals(ConfigValue.Text("max"), ports.saved?.toConfig()?.get(ConfigKey.GPU_OFFLOAD_RATIO))
        ChatControlExecutor.execute(ChatControlCommand.SetGpuOffload(false), settings, ChatControlStatus(), ports)
        assertEquals(ConfigValue.Text("off"), ports.saved?.toConfig()?.get(ConfigKey.GPU_OFFLOAD_RATIO))
    }

    @Test fun theStopSequencesAreStored() = runTest {
        val ports = RecordingPorts()
        val outcome = ChatControlExecutor.execute(ChatControlCommand.SetStopSequences(listOf("END", "STOP")), settings, ChatControlStatus(), ports)
        assertTrue(outcome.succeeded)
        assertEquals(listOf("END", "STOP"), ports.saved?.stopSequences)
    }

    @Test fun blankStopSequencesAreRejected() = runTest {
        val ports = RecordingPorts()
        val outcome = ChatControlExecutor.execute(ChatControlCommand.SetStopSequences(listOf("END", "  ")), settings, ChatControlStatus(), ports)
        assertFalse(outcome.succeeded)
        assertNull(ports.saved)
    }

    @Test fun theBackendIsSwitched() = runTest {
        val ports = RecordingPorts()
        val outcome = ChatControlExecutor.execute(ChatControlCommand.SetBackend("cloud"), settings, ChatControlStatus(), ports)
        assertTrue(outcome.succeeded)
        assertEquals("cloud", ports.saved?.backend)
    }

    @Test fun anUnknownBackendIsRejected() = runTest {
        val ports = RecordingPorts()
        val outcome = ChatControlExecutor.execute(ChatControlCommand.SetBackend("quantum"), settings, ChatControlStatus(), ports)
        assertFalse(outcome.succeeded)
        assertNull(ports.saved)
    }

    @Test fun loadingAModelIsDelegatedToTheHost() = runTest {
        val ports = RecordingPorts()
        val outcome = ChatControlExecutor.execute(ChatControlCommand.LoadModel("qwen3-4b"), settings, ChatControlStatus(), ports)
        assertEquals("qwen3-4b", ports.loadedId)
        assertTrue(outcome.succeeded)
    }

    @Test fun aFailedLoadKeepsTheHostsReason() = runTest {
        val ports = RecordingPorts().apply {
            loadOutcome = ChatControlOutcome.failed("Load model", "Model file not found")
        }
        val outcome = ChatControlExecutor.execute(ChatControlCommand.LoadModel("missing"), settings, ChatControlStatus(), ports)
        assertFalse(outcome.succeeded)
        assertTrue(outcome.message.contains("not found"))
    }

    @Test fun unloadingAndTheServerAreDelegated() = runTest {
        val ports = RecordingPorts()
        ChatControlExecutor.execute(ChatControlCommand.UnloadModel, settings, ChatControlStatus(), ports)
        assertTrue(ports.unloadCalled)
        ChatControlExecutor.execute(ChatControlCommand.StartServer, settings, ChatControlStatus(), ports)
        assertTrue(ports.serverStarted)
        ChatControlExecutor.execute(ChatControlCommand.StopServer, settings, ChatControlStatus(), ports)
        assertTrue(ports.serverStopped)
        ChatControlExecutor.execute(ChatControlCommand.ClusterStatus, settings, ChatControlStatus(), ports)
        assertTrue(ports.clusterAsked)
    }

    @Test fun theModelListMarksTheLoadedModel() = runTest {
        val outcome = ChatControlExecutor.execute(
            ChatControlCommand.ListModels, settings,
            ChatControlStatus(installedModels = listOf("a", "b"), loadedModelId = "b"), RecordingPorts(),
        )
        assertTrue(outcome.succeeded)
        assertTrue(outcome.message.contains("a"))
        assertTrue(outcome.message.contains("b · loaded"))
    }

    @Test fun anEmptyModelListSaysSo() = runTest {
        val outcome = ChatControlExecutor.execute(ChatControlCommand.ListModels, settings, ChatControlStatus(), RecordingPorts())
        assertTrue(outcome.succeeded)
        assertTrue(outcome.message.contains("No models"))
    }

    @Test fun theServerStatusReportsWhetherItRuns() = runTest {
        val stopped = ChatControlExecutor.execute(ChatControlCommand.ServerStatus, settings, ChatControlStatus(), RecordingPorts())
        assertTrue(stopped.message.contains("not running"))
        val running = ChatControlExecutor.execute(
            ChatControlCommand.ServerStatus, settings,
            ChatControlStatus(serverRunning = true, serverPort = 8080), RecordingPorts(),
        )
        assertTrue(running.message.contains("8080"))
    }

    @Test fun anUnknownCommandReportsItsReason() = runTest {
        val outcome = ChatControlExecutor.execute(ChatControlCommand.Unknown("/nope", "Unknown command /nope"), settings, ChatControlStatus(), RecordingPorts())
        assertFalse(outcome.succeeded)
        assertTrue(outcome.message.contains("/nope"))
    }

    @Test fun helpListsEveryCommand() = runTest {
        val outcome = ChatControlExecutor.execute(ChatControlCommand.Help, settings, ChatControlStatus(), RecordingPorts())
        ChatControlParser.COMMANDS.forEach { assertTrue("missing ${it.name}", outcome.message.contains(it.name)) }
    }

    @Test fun anActionTheHostCannotPerformIsReportedAsUnavailable() = runTest {
        // The default ports have no server control, so the action must
        // say so rather than claim success.
        val outcome = ChatControlExecutor.execute(ChatControlCommand.StartServer, settings, ChatControlStatus(), object : ChatControlPorts {})
        assertFalse(outcome.succeeded)
        assertTrue(outcome.message.contains("not available") || outcome.message.contains("cannot"))
    }
}
