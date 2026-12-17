package com.meshlit.core.inference.models

import org.junit.Assert.*
import org.junit.Test

class VllmGroupTest {
    private fun endpoint(id:String,model:String,name:String=id)=VllmEndpoint(id,name,"http://10.0.0.${id.hashCode().and(7)}:8000",model=model,allowInsecure=true)

    @Test fun oneEndpointFormsASingleNodeGroup(){
        val groups=VllmGroupBuilder.build(listOf(endpoint("a","Qwen/Qwen3-8B")))
        assertEquals(1,groups.size)
        assertEquals(VllmGroupMode.SINGLE,groups.first().mode)
        assertEquals(1,groups.first().members.size)
    }
    @Test fun endpointsServingTheSameModelFormAGroup(){
        val groups=VllmGroupBuilder.build(listOf(endpoint("a","llama"),endpoint("b","llama")))
        assertEquals(1,groups.size)
        assertEquals(VllmGroupMode.GROUP,groups.first().mode)
        assertEquals(2,groups.first().members.size)
    }
    @Test fun endpointsServingDifferentModelsFormACluster(){
        val groups=VllmGroupBuilder.build(listOf(endpoint("a","llama"),endpoint("b","qwen")))
        assertTrue(groups.any { it.mode==VllmGroupMode.CLUSTER })
        val cluster=groups.first { it.mode==VllmGroupMode.CLUSTER }
        assertEquals(2,cluster.members.size)
        assertEquals(2,cluster.models.size)
    }
    @Test fun aLocalModelMakesAHybridGroup(){
        val groups=VllmGroupBuilder.build(listOf(endpoint("a","llama")),localModel="local-gguf")
        val hybrid=groups.first { it.mode==VllmGroupMode.HYBRID }
        assertTrue(hybrid.members.any { it.local })
        assertTrue(hybrid.members.any { !it.local })
    }
    @Test fun disabledEndpointsAreNotMembers(){
        val groups=VllmGroupBuilder.build(listOf(endpoint("a","llama").copy(enabled=false)))
        assertTrue(groups.isEmpty())
    }
    @Test fun routingPrefersTheHeaviestAvailableMember(){
        val group=VllmGroup(
            id="g",name="G",mode=VllmGroupMode.GROUP,
            members=listOf(
                VllmMember("a","A","llama",endpointId="a",endpoint="http://10.0.0.1:8000",weight=1,health=VllmHealth(true,true)),
                VllmMember("b","B","llama",endpointId="b",endpoint="http://10.0.0.2:8000",weight=4,health=VllmHealth(true,true)),
            ),
            defaultModel="llama",
        )
        assertEquals("b",group.route()!!.id)
    }
    @Test fun routingSkipsAMemberThatIsNotServing(){
        val group=VllmGroup(
            id="g",name="G",mode=VllmGroupMode.GROUP,
            members=listOf(
                VllmMember("a","A","llama",endpointId="a",endpoint="http://10.0.0.1:8000",weight=9,health=VllmHealth(true,false)),
                VllmMember("b","B","llama",endpointId="b",endpoint="http://10.0.0.2:8000",weight=1,health=VllmHealth(true,true)),
            ),
            defaultModel="llama",
        )
        assertEquals("b",group.route()!!.id)
    }
    @Test fun aModelNameIsMatchedExactlyFirstAndThenByPrefix(){
        val group=VllmGroup(
            id="g",name="G",mode=VllmGroupMode.CLUSTER,
            members=listOf(
                VllmMember("a","A","meta-llama/Llama-3.1-8B",endpointId="a",endpoint="http://10.0.0.1:8000",health=VllmHealth(true,true)),
                VllmMember("b","B","Qwen/Qwen3-8B",endpointId="b",endpoint="http://10.0.0.2:8000",health=VllmHealth(true,true)),
            ),
        )
        assertEquals("b",group.route("Qwen/Qwen3-8B")!!.id)
        assertEquals("a",group.route("meta-llama")!!.id)
    }
    @Test fun aGroupWithNoAvailableMemberIsNotReady(){
        val group=VllmGroup(
            id="g",name="G",mode=VllmGroupMode.GROUP,
            members=listOf(VllmMember("a","A","llama",endpointId="a",endpoint="http://10.0.0.1:8000",health=VllmHealth(false,false))),
        )
        assertFalse(group.ready)
        assertNull(group.route())
    }
    @Test fun theOnDeviceMemberIsAlwaysAvailable(){
        val group=VllmGroup(
            id="g",name="G",mode=VllmGroupMode.HYBRID,
            members=listOf(VllmMember("local","Local","gguf",local=true)),
        )
        assertTrue(group.ready)
        assertEquals("local",group.route()!!.id)
    }
    @Test fun duplicateMemberIdsAreRejected(){
        val group=VllmGroup(id="g",name="G",mode=VllmGroupMode.GROUP,members=listOf(
            VllmMember("a","A","llama"),VllmMember("a","B","llama")))
        assertThrows(IllegalArgumentException::class.java){group.validate()}
    }
    @Test fun twoOnDeviceMembersAreRejected(){
        val group=VllmGroup(id="g",name="G",mode=VllmGroupMode.HYBRID,members=listOf(
            VllmMember("a","A","llama",local=true),VllmMember("b","B","llama",local=true)))
        assertThrows(IllegalArgumentException::class.java){group.validate()}
    }
    @Test fun theSummaryNamesTheModeAndTheAvailability(){
        val group=VllmGroup(id="g",name="G",mode=VllmGroupMode.GROUP,members=listOf(
            VllmMember("a","A","llama",health=VllmHealth(true,true)),
            VllmMember("b","B","llama",health=VllmHealth(reachable=false,serving=false,error="down"))))
        val summary=group.summary()
        assertTrue(summary.contains("Group"))
        assertTrue(summary.contains("1 available"))
    }
}
