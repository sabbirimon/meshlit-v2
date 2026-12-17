package com.meshlit.core.inference.models

import org.junit.Assert.*
import org.junit.Test

class GpuOffloadPolicyTest {
    @Test fun allLayersAreOffloadedWhenTheGpuIsUsable(){
        val layers=GpuOffloadPolicy.recommendLayers("Adreno (TM) 740",vulkanSupported=true,apiLevel=34,freeRamBytes=6L*1024*1024*1024,totalLayers=32)
        assertEquals(32,layers)
    }
    @Test fun noGpuMeansNoOffload(){
        assertEquals(0,GpuOffloadPolicy.recommendLayers("Adreno (TM) 740",vulkanSupported=false,apiLevel=34,freeRamBytes=6L*1024*1024*1024,totalLayers=32))
    }
    @Test fun oldAndroidLevelsAreExcluded(){
        assertEquals(0,GpuOffloadPolicy.recommendLayers("Adreno (TM) 740",vulkanSupported=true,apiLevel=30,freeRamBytes=6L*1024*1024*1024,totalLayers=32))
    }
    @Test fun blockedGpusAreExcluded(){
        listOf("PowerVR Rogue GE8320","Mali-T720","Adreno (TM) 506").forEach { name ->
            assertTrue("$name must be blocked",GpuOffloadPolicy.isBlockedGpu(name))
            assertEquals("$name must not be offloaded",0,GpuOffloadPolicy.recommendLayers(name,vulkanSupported=true,apiLevel=34,freeRamBytes=6L*1024*1024*1024,totalLayers=32))
        }
    }
    @Test fun modernAdrenoAndMaliGpass(){
        listOf("Adreno (TM) 740","Adreno (TM) 642","Mali-G710","Mali-G78").forEach { name ->
            assertFalse("$name must be allowed",GpuOffloadPolicy.isBlockedGpu(name))
        }
    }
    @Test fun aForcedGpuOverridesTheBlocklist(){
        assertEquals(32,GpuOffloadPolicy.recommendLayers("PowerVR Rogue GE8320",vulkanSupported=true,apiLevel=34,freeRamBytes=6L*1024*1024*1024,totalLayers=32,forcedGpu=true))
    }
    @Test fun lowFreeMemoryFallsBackToTheCpu(){
        assertEquals(0,GpuOffloadPolicy.recommendLayers("Adreno (TM) 740",vulkanSupported=true,apiLevel=34,freeRamBytes=256L*1024*1024,totalLayers=32))
    }
    @Test fun aRejectionReasonExplainsWhy(){
        val reason=GpuOffloadPolicy.rejectionReason("Mali-T720",apiLevel=34,vulkanSupported=true)
        assertNotNull(reason)
        assertTrue(reason!!.contains("Mali-T720"))
        assertNull(GpuOffloadPolicy.rejectionReason("Adreno (TM) 740",apiLevel=34,vulkanSupported=true))
    }
    @Test fun socFamiliesAreDetected(){
        assertEquals(SocFamily.GOOGLE_TENSOR,SocProfile.detectFamily("gs101"))
        assertEquals(SocFamily.GOOGLE_TENSOR,SocProfile.detectFamily("Google Tensor"))
        assertEquals(SocFamily.QUALCOMM,SocProfile.detectFamily("Qualcomm Technologies, Inc SM8350"))
        assertEquals(SocFamily.MEDIATEK,SocProfile.detectFamily("MT6893"))
        assertEquals(SocFamily.EXYNOS,SocProfile.detectFamily("Exynos 2200"))
        assertEquals(SocFamily.UNKNOWN,SocProfile.detectFamily(null))
        assertEquals(SocFamily.UNKNOWN,SocProfile.detectFamily(""))
    }
    @Test fun tensorWarnsAboutQ4KmAndPrefersAWorkingQuant(){
        val guidance=SocProfile.guidance(SocFamily.GOOGLE_TENSOR,"Q4_K_M","Qwen3-4B")
        assertNotNull(guidance.warning)
        assertTrue(guidance.warning!!.contains("Q4_K_M"))
        assertEquals("Q5_K_M",guidance.preferredQuantization)
        assertEquals("Q4_K_M",guidance.avoidQuantization)
    }
    @Test fun tensorDoesNotWarnAboutOtherQuantizations(){
        assertNull(SocProfile.warningFor(SocFamily.GOOGLE_TENSOR,"Q5_K_M","Qwen3-4B"))
    }
    @Test fun tensorCapsGemmaToASingleThread(){
        val guidance=SocProfile.guidance(SocFamily.GOOGLE_TENSOR,"Q5_K_M","gemma-3-4b")
        assertEquals(1,guidance.maxThreads)
        assertNotNull(guidance.warning)
    }
    @Test fun otherChipsetsHaveNoGuidance(){
        assertNull(SocProfile.warningFor(SocFamily.QUALCOMM,"Q4_K_M","Qwen3-4B"))
        assertNull(SocProfile.guidance(SocFamily.MEDIATEK).maxThreads)
    }
}
