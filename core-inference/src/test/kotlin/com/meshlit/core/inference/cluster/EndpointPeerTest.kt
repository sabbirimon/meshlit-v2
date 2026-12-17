package com.meshlit.core.inference.cluster

import com.meshlit.core.inference.models.VllmGroup
import com.meshlit.core.inference.models.VllmGroupMode
import com.meshlit.core.inference.models.VllmHealth
import com.meshlit.core.inference.models.VllmMember
import org.junit.Assert.*
import org.junit.Test

class EndpointPeerTest {
    @Test fun anEndpointPeerIsAvailableOnlyWhileTheServerIsServing(){
        val peer=EndpointPeer(PeerKind.ENDPOINT,"a","A","llama",endpoint="http://10.0.0.1:8000",
            health=VllmHealth(reachable=true,serving=true))
        assertTrue(peer.available)
        val down=peer.copy(health=VllmHealth(reachable=true,serving=false))
        assertFalse(down.available)
        assertFalse(peer.copy(health=null).available)
    }
    @Test fun aDevicePeerIsAlwaysAvailable(){
        val peer=EndpointPeer.device("self","This phone","gguf")
        assertTrue(peer.available)
    }
    @Test fun aModelClaimedByBothKindsIsRejected(){
        val deployment=Deployment(id="d",name="D",peers=listOf(
            EndpointPeer.device("self","Phone","llama"),
            EndpointPeer(PeerKind.ENDPOINT,"box","Box","llama",endpoint="http://10.0.0.1:8000"),
        ))
        val failure=assertThrows(IllegalArgumentException::class.java){deployment.validate()}
        assertTrue(failure.message!!.contains("cannot be routed to both"))
    }
    @Test fun twoDevicesClaimingTheSameModelIsAllowed(){
        val deployment=Deployment(id="d",name="D",peers=listOf(
            EndpointPeer.device("self","Phone","llama"),
            EndpointPeer.device("peer-2","Tablet","llama"),
        ))
        deployment.validate()
        assertEquals(2,deployment.devicePeers.size)
    }
    @Test fun routingPrefersTheHeaviestAvailablePeer(){
        val deployment=Deployment(id="d",name="D",defaultModel="llama",peers=listOf(
            EndpointPeer(PeerKind.ENDPOINT,"a","A","llama",endpoint="http://10.0.0.1:8000",health=VllmHealth(true,true),weight=1),
            EndpointPeer(PeerKind.ENDPOINT,"b","B","llama",endpoint="http://10.0.0.2:8000",health=VllmHealth(true,true),weight=5),
        ))
        assertEquals("b",deployment.route()!!.id)
    }
    @Test fun routingSkipsAPeerThatIsNotServing(){
        val deployment=Deployment(id="d",name="D",defaultModel="llama",peers=listOf(
            EndpointPeer(PeerKind.ENDPOINT,"a","A","llama",endpoint="http://10.0.0.1:8000",health=VllmHealth(true,false),weight=9),
            EndpointPeer(PeerKind.ENDPOINT,"b","B","llama",endpoint="http://10.0.0.2:8000",health=VllmHealth(true,true),weight=1),
        ))
        assertEquals("b",deployment.route()!!.id)
    }
    @Test fun aModelNameIsMatchedByPrefixWhenNothingMatchesExactly(){
        val deployment=Deployment(id="d",name="D",peers=listOf(
            EndpointPeer(PeerKind.ENDPOINT,"a","A","meta-llama/Llama-3.1-8B",endpoint="http://10.0.0.1:8000",health=VllmHealth(true,true)),
        ))
        assertEquals("a",deployment.route("meta-llama")!!.id)
        assertNull(deployment.route("mistral"))
    }
    @Test fun theBuilderCombinesGroupsWithTheDeviceMesh(){
        val group=VllmGroup(id="g",name="G",mode=VllmGroupMode.GROUP,defaultModel="llama",members=listOf(
            VllmMember("box","Box","llama",endpointId="box",endpoint="http://10.0.0.1:8000",health=VllmHealth(true,true)),
        ))
        // The phone holds its own GGUF, which no vLLM server serves.
        val deployments=DeploymentBuilder.build(listOf(group),listOf(EndpointPeer.device("self","Phone","gguf")))
        val combined=deployments.first { it.id=="g" }
        assertEquals(2,combined.peers.size)
        assertEquals(1,combined.endpointPeers.size)
        assertEquals(1,combined.devicePeers.size)
        combined.validate()
    }
    @Test fun aDevicePeerIsNotAttachedToAGroupThatAlreadyServesItsModel(){
        val group=VllmGroup(id="g",name="G",mode=VllmGroupMode.GROUP,defaultModel="llama",members=listOf(
            VllmMember("box","Box","llama",endpointId="box",endpoint="http://10.0.0.1:8000",health=VllmHealth(true,true)),
        ))
        // The phone holds the same model the server does, so it must
        // not be attached — the deployment would be ambiguous.
        val deployments=DeploymentBuilder.build(listOf(group),listOf(EndpointPeer.device("self","Phone","llama")))
        val combined=deployments.first { it.id=="g" }
        assertEquals(1,combined.peers.size)
        combined.validate()
    }
    @Test fun theBuilderKeepsAMeshOnlyDeployment(){
        val deployments=DeploymentBuilder.build(emptyList(),listOf(EndpointPeer.device("self","Phone","gguf")))
        assertEquals(1,deployments.size)
        assertEquals("mesh",deployments.first().id)
    }
    @Test fun anEndpointPeerWithoutAUrlIsRejected(){
        val deployment=Deployment(id="d",name="D",peers=listOf(EndpointPeer(PeerKind.ENDPOINT,"a","A","llama")))
        assertThrows(IllegalArgumentException::class.java){deployment.validate()}
    }
    @Test fun duplicatePeerIdsAreRejected(){
        val deployment=Deployment(id="d",name="D",peers=listOf(
            EndpointPeer.device("self","Phone","llama"),
            EndpointPeer.device("self","Phone again","llama"),
        ))
        assertThrows(IllegalArgumentException::class.java){deployment.validate()}
    }
}
