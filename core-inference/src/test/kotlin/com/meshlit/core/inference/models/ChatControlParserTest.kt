package com.meshlit.core.inference.models

import org.junit.Assert.*
import org.junit.Test

class ChatControlParserTest {
    @Test fun slashCommandsMapToTheRightIntent(){
        assertEquals(ChatControlCommand.ListModels,ChatControlParser.parse("/models"))
        assertEquals(ChatControlCommand.ServerStatus,ChatControlParser.parse("/server"))
        assertEquals(ChatControlCommand.StartServer,ChatControlParser.parse("/server-start"))
        assertEquals(ChatControlCommand.StopServer,ChatControlParser.parse("/server-stop"))
        assertEquals(ChatControlCommand.ClusterStatus,ChatControlParser.parse("/cluster"))
        assertEquals(ChatControlCommand.ShowSettings,ChatControlParser.parse("/settings"))
        assertEquals(ChatControlCommand.Help,ChatControlParser.parse("/help"))
        assertEquals(ChatControlCommand.UnloadModel,ChatControlParser.parse("/unload"))
    }
    @Test fun slashCommandsParseTheirArguments(){
        assertEquals(ChatControlCommand.SetContext(8192),ChatControlParser.parse("/context 8192"))
        assertEquals(ChatControlCommand.SetContext(8000),ChatControlParser.parse("/context 8k"))
        assertEquals(ChatControlCommand.SetTemperature(0.7),ChatControlParser.parse("/temp 0.7"))
        assertEquals(ChatControlCommand.SetTopP(0.9),ChatControlParser.parse("/top-p 0.9"))
        assertEquals(ChatControlCommand.SetMaxTokens(1000),ChatControlParser.parse("/max-tokens 1000"))
        assertEquals(ChatControlCommand.SetThreads(4),ChatControlParser.parse("/threads 4"))
        assertEquals(ChatControlCommand.SetGpuOffload(true),ChatControlParser.parse("/gpu on"))
        assertEquals(ChatControlCommand.SetGpuOffload(false),ChatControlParser.parse("/gpu off"))
        assertEquals(ChatControlCommand.SetSystemPrompt("Be brief"),ChatControlParser.parse("/system Be brief"))
        assertEquals(ChatControlCommand.SetStopSequences(listOf("END","STOP")),ChatControlParser.parse("/stop-seq END,STOP"))
        assertEquals(ChatControlCommand.SetBackend("cloud"),ChatControlParser.parse("/backend cloud"))
    }
    @Test fun outOfRangeValuesAreRejectedWithAReason(){
        val context=ChatControlParser.parse("/context 999999") as ChatControlCommand.Unknown
        assertTrue(context.reason.contains("between"))
        val temperature=ChatControlParser.parse("/temp 9.0") as ChatControlCommand.Unknown
        assertTrue(temperature.reason.contains("between"))
        val threads=ChatControlParser.parse("/threads 100") as ChatControlCommand.Unknown
        assertTrue(threads.reason.contains("between"))
        assertTrue(ChatControlParser.parse("/gpu maybe") is ChatControlCommand.Unknown)
        assertTrue(ChatControlParser.parse("/load") is ChatControlCommand.Unknown)
    }
    @Test fun unknownSlashCommandsAreReportedNotGuessed(){
        val result=ChatControlParser.parse("/nonsense")
        assertTrue(result is ChatControlCommand.Unknown)
        assertTrue((result as ChatControlCommand.Unknown).reason.contains("nonsense"))
    }
    @Test fun naturalLanguageIsRecognised(){
        assertEquals(ChatControlCommand.SetContext(4000),ChatControlParser.parse("use 4k context"))
        assertEquals(ChatControlCommand.SetContext(8192),ChatControlParser.parse("set the context to 8192"))
        assertEquals(ChatControlCommand.SetTemperature(0.5),ChatControlParser.parse("set temperature to 0.5"))
        assertEquals(ChatControlCommand.StartServer,ChatControlParser.parse("start the server"))
        assertEquals(ChatControlCommand.StopServer,ChatControlParser.parse("stop the server"))
        assertEquals(ChatControlCommand.ClusterStatus,ChatControlParser.parse("cluster status"))
        assertEquals(ChatControlCommand.SetGpuOffload(false),ChatControlParser.parse("turn off the gpu"))
        assertEquals(ChatControlCommand.SetGpuOffload(true),ChatControlParser.parse("enable gpu"))
        assertEquals(ChatControlCommand.SetBackend("cloud"),ChatControlParser.parse("switch to cloud"))
    }
    @Test fun ordinaryQuestionsAreNotTreatedAsCommands(){
        listOf(
            "how do I install a model?",
            "what is the weather like",
            "explain the context window in transformers",
            "please load the model",
            "tell me about gpu acceleration"
        ).forEach { input ->
            val parsed=ChatControlParser.parse(input)
            assertTrue("ordinary input must not become a command: $input -> $parsed",parsed==null || parsed is ChatControlCommand.Unknown)
        }
    }
    @Test fun slashCommandsWinOverNaturalLanguage(){
        assertEquals(ChatControlCommand.SetContext(4096),ChatControlParser.parse("/context 4096"))
        assertTrue(ChatControlParser.isControlInput("/context 4096"))
        assertFalse(ChatControlParser.isControlInput("use 16k context"))
    }
    @Test fun tokenCountsAcceptPlainThousandsAndUnits(){
        assertEquals(8192,ChatControlParser.parseTokenCount("8192"))
        assertEquals(8000,ChatControlParser.parseTokenCount("8k"))
        assertEquals(8000,ChatControlParser.parseTokenCount("8K"))
        assertEquals(8192,ChatControlParser.parseTokenCount("8192 tokens"))
        assertNull(ChatControlParser.parseTokenCount(""))
        assertNull(ChatControlParser.parseTokenCount("abc"))
    }
    @Test fun loadingByKnownModelIdResolvesTheExactModel(){
        val ids=listOf("qwen3-4b-instruct","llama-3.2-3b")
        val result=ChatControlParser.parse("load the qwen3-4b-instruct model",ids)
        assertEquals(ChatControlCommand.LoadModel("qwen3-4b-instruct"),result)
    }
    @Test fun everyAdvertisedCommandIsRecognised(){
        // Commands that take an argument are checked with one.
        val withArgument=mapOf(
            "/load" to "/load qwen3-4b",
            "/context" to "/context 4096",
            "/temp" to "/temp 0.7",
            "/top-p" to "/top-p 0.9",
            "/max-tokens" to "/max-tokens 512",
            "/threads" to "/threads 4",
            "/gpu" to "/gpu on",
            "/system" to "/system Be brief",
            "/stop-seq" to "/stop-seq END",
            "/backend" to "/backend local",
            "/vllm-add" to "/vllm-add http://192.168.1.20:8000 lab",
            "/vllm-remove" to "/vllm-remove lab",
            "/vllm-group" to "/vllm-group vllm-cluster",
            "/vllm-model" to "/vllm-model llama-3.1-8b",
            "/run" to "/run status",
            "/artex-send" to "/artex-send check the exposure of the approved target",
            "/artex-pause" to "/artex-pause task-1",
            "/artex-resume" to "/artex-resume task-1",
            "/artex-resume-planning" to "/artex-resume-planning task-1",
        )
        ChatControlParser.COMMANDS.forEach { help ->
            val name=help.name.removePrefix("/")
            val input=withArgument[help.name] ?: help.name
            val parsed=ChatControlParser.parse(input)
            assertTrue("$name must parse to a real command, got $parsed",parsed is ChatControlCommand && parsed !is ChatControlCommand.Unknown)
        }
    }
    @Test fun commandsThatNeedAnArgumentSaySo(){
        listOf("/load","/context","/temp","/top-p","/max-tokens","/threads","/gpu","/system","/backend",
            "/vllm-add","/vllm-remove","/vllm-group","/vllm-model","/run",
            "/artex-send","/artex-pause","/artex-resume","/artex-resume-planning").forEach { input ->
            val parsed=ChatControlParser.parse(input)
            assertTrue("$input must ask for an argument, got $parsed",parsed is ChatControlCommand.Unknown)
        }
    }
    @Test fun advertisedCommandsMatchTheHelpText(){
        val names=ChatControlParser.COMMANDS.map { it.name }
        assertEquals(names.distinct().size,names.size)
        assertTrue(names.all { it.startsWith("/") })
        assertTrue(names.all { ChatControlParser.isControlInput(it) })
        assertTrue(ChatControlParser.COMMANDS.all { it.description.isNotBlank() })
    }
    @Test fun artexCommandsParseToTheirOwnCommands(){
        assertEquals(ChatControlCommand.ArtexTasks,ChatControlParser.parse("/artex"))
        assertEquals(ChatControlCommand.ArtexCommand("check the target"),ChatControlParser.parse("/artex-send check the target"))
        assertEquals(ChatControlCommand.ArtexControl("task-1","pause"),ChatControlParser.parse("/artex-pause task-1"))
        assertEquals(ChatControlCommand.ArtexControl("task-1","resume"),ChatControlParser.parse("/artex-resume task-1"))
        assertEquals(ChatControlCommand.ArtexControl("task-1","resume_planning"),ChatControlParser.parse("/artex-resume-planning task-1"))
    }
    @Test fun anArtexControlCommandTakesTheFirstTokenAsTheTaskId(){
        assertEquals(ChatControlCommand.ArtexControl("task-1","pause"),
            ChatControlParser.parse("/artex-pause task-1 and then report the findings"))
    }
    @Test fun anArtexCommandKeepsTheWholeMessage(){
        assertEquals(ChatControlCommand.ArtexCommand("check the target and report findings"),
            ChatControlParser.parse("/artex-send check the target and report findings"))
    }
}
