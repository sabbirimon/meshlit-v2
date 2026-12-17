package com.meshlit.core.inference.models

import org.junit.Assert.*
import org.junit.Test

class VllmEndpointTest {
    @Test fun aLanEndpointMayUsePlainHttpWhenAllowed(){
        val endpoint=VllmEndpoint("box-1","Workshop box","http://192.168.1.50:8000",model="Qwen/Qwen3-8B",allowInsecure=true)
        endpoint.validate()
        assertTrue(endpoint.insecureTransport)
        assertEquals("http://192.168.1.50:8000/v1",endpoint.apiBase)
    }
    @Test fun aLanEndpointRefusesPlainHttpUntilItIsAllowed(){
        val endpoint=VllmEndpoint("box-1","Workshop box","http://192.168.1.50:8000")
        val failure=assertThrows(IllegalArgumentException::class.java){endpoint.validate()}
        assertTrue(failure.message!!.contains("plain HTTP"))
    }
    @Test fun aPublicHostMayNeverUsePlainHttp(){
        val endpoint=VllmEndpoint("pub","Public","http://api.example.com:8000",allowInsecure=true)
        val failure=assertThrows(IllegalArgumentException::class.java){endpoint.validate()}
        assertTrue(failure.message!!.contains("public host"))
    }
    @Test fun httpsIsAlwaysAllowed(){
        VllmEndpoint("box","Box","https://vllm.example.com:8000",model="llama").validate()
    }
    @Test fun theEmulatorHostAliasCountsAsPrivate(){
        assertTrue(VllmEndpoint.isPrivateHost("10.0.2.2"))
        VllmEndpoint("emu","Emulator","http://10.0.2.2:8000",allowInsecure=true).validate()
    }
    @Test fun privateHostRangesAreRecognised(){
        listOf("localhost","127.0.0.1","10.1.2.3","192.168.0.9","172.20.4.5","169.254.1.1","::1","fd00::1").forEach {
            assertTrue("$it must be private",VllmEndpoint.isPrivateHost(it))
        }
        listOf("8.8.8.8","172.32.0.1","example.com","vllm.io").forEach {
            assertFalse("$it must not be private",VllmEndpoint.isPrivateHost(it))
        }
    }
    @Test fun credentialsInTheUrlAreRejected(){
        val endpoint=VllmEndpoint("box","Box","https://user:secret@vllm.example.com:8000")
        assertThrows(IllegalArgumentException::class.java){endpoint.validate()}
    }
    @Test fun aQueryStringIsRejected(){
        val endpoint=VllmEndpoint("box","Box","https://vllm.example.com:8000?token=abc")
        assertThrows(IllegalArgumentException::class.java){endpoint.validate()}
    }
    @Test fun theApiKeyIsNeverPartOfTheUrl(){
        val endpoint=VllmEndpoint("box","Box","http://10.0.0.5:8000",apiKey="sk-abc",allowInsecure=true)
        endpoint.validate()
        assertFalse(endpoint.modelsUrl.contains("sk-abc"))
        assertEquals("http://10.0.0.5:8000/v1/models",endpoint.modelsUrl)
    }
    @Test fun anEndpointThatAlreadyCarriesTheV1PrefixIsNotDoubled(){
        val endpoint=VllmEndpoint("box","Box","http://10.0.0.5:8000/v1",allowInsecure=true)
        assertEquals("http://10.0.0.5:8000/v1",endpoint.apiBase)
        assertEquals("http://10.0.0.5:8000/v1/chat/completions",endpoint.chatUrl)
    }
    @Test fun redactingTheKeyLeavesTheRestIntact(){
        val endpoint=VllmEndpoint("box","Box","http://10.0.0.5:8000",apiKey="sk-secret",allowInsecure=true)
        val redacted=endpoint.redacted()
        assertEquals("",redacted.apiKey)
        assertEquals("box",redacted.id)
        assertEquals("Box",redacted.name)
    }
    @Test fun anApiKeyWithWhitespaceIsRejected(){
        val endpoint=VllmEndpoint("box","Box","https://vllm.example.com",apiKey="sk has space")
        assertThrows(IllegalArgumentException::class.java){endpoint.validate()}
    }
    @Test fun aModelIdWithSpacesIsRejected(){
        val endpoint=VllmEndpoint("box","Box","https://vllm.example.com",model="bad model")
        assertThrows(IllegalArgumentException::class.java){endpoint.validate()}
    }
}
