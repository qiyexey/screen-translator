package com.hunter.screentranslator.util

import org.junit.Assert.*
import org.junit.Test

class HyMtCatalogTest {
    @Test fun oldSelectionsAndFilesStayDistinct() {
        assertEquals(HyMtQuant.Q4_K_M, HyMtQuant.fromId("q4_k_m"))
        assertEquals(HyMtQuant.Q6_K, HyMtQuant.fromId("q6_k"))
        assertEquals(HyMtQuant.Q8_0, HyMtQuant.fromId("q8_0"))
        assertEquals(HyMtQuant.MT3_Q4, HyMtQuant.fromId(""))
        assertEquals(HyMtQuant.entries.size, HyMtQuant.entries.distinctBy { it.fileName }.size)
        for (q in HyMtQuant.entries) {
            assertEquals(q, HyMtQuant.fromId(q.id))
            assertTrue(q.sha256.matches(Regex("[a-f0-9]{64}")))
            assertTrue(q.sizeBytes > 1_000_000_000)
        }
    }

    @Test fun downloadsUseMatchingGenerationOnBothMirrors() {
        for (q in HyMtQuant.entries) {
            val repo = if (q.id.startsWith("mt3_")) "Hy-MT3-1.8B-GGUF" else "Hy-MT2-1.8B-GGUF"
            assertEquals("https://modelscope.cn/models/Tencent-Hunyuan/$repo/resolve/master/${q.fileName}", HyMtSource.MODELSCOPE.urlFor(q))
            assertEquals("https://huggingface.co/tencent/$repo/resolve/main/${q.fileName}", HyMtSource.HUGGINGFACE.urlFor(q))
        }
    }
}
