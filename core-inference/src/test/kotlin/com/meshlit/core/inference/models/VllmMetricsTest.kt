package com.meshlit.core.inference.models

import org.junit.Assert.*
import org.junit.Test

class VllmMetricsTest {
    @Test fun thePrometheusScrapeIsRead(){
        val scrape = """
            # HELP vllm:num_requests_running Number of requests running.
            # TYPE vllm:num_requests_running gauge
            vllm:num_requests_running{model_name="Qwen/Qwen3-8B"} 3.0
            vllm:num_requests_running 4.0
            vllm:num_requests_waiting 2.0
            vllm:request_success_total 812.0
            vllm:generation_tokens_total 4096.0
            vllm:gpu_cache_usage_bytes 3221225472.0
            vllm:gpu_cache_usage_perc 37.5
        """.trimIndent()
        val metrics=VllmMetrics.parse(scrape)
        assertEquals(4,metrics.runningRequests)
        assertEquals(2,metrics.waitingRequests)
        assertEquals(812L,metrics.totalRequests)
        assertEquals(4096.0,metrics.generationTokensPerSecond!!,0.01)
        assertEquals(3221225472L,metrics.gpuCacheUsageBytes)
        assertEquals(0.375,metrics.gpuCacheUsageRatio!!,0.001)
    }
    @Test fun perModelSeriesAreIgnoredSoTheAggregateIsUsed(){
        val scrape = """
            vllm:num_requests_running{model_name="a"} 9.0
            vllm:num_requests_running{model_name="b"} 7.0
            vllm:num_requests_running 1.0
        """.trimIndent()
        assertEquals(1,VllmMetrics.parse(scrape).runningRequests)
    }
    @Test fun anAbsentMetricStaysNullRatherThanBeingGuessed(){
        val metrics=VllmMetrics.parse("vllm:num_requests_running 1.0")
        assertEquals(1,metrics.runningRequests)
        assertNull(metrics.waitingRequests)
        assertNull(metrics.gpuCacheUsageRatio)
        assertNull(metrics.generationTokensPerSecond)
    }
    @Test fun anEmptyScrapeYieldsNoNumbers(){
        val metrics=VllmMetrics.parse("")
        assertNull(metrics.runningRequests)
        assertNull(metrics.totalRequests)
    }
    @Test fun theSummaryReadsWellWhenValuesAreMissing(){
        val metrics=VllmMetrics()
        assertTrue(metrics.summary().contains("?"))
    }
}
