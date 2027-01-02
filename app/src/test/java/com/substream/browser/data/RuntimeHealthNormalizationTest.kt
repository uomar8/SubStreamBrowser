package com.substream.browser.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class RuntimeHealthNormalizationTest {

    @Test
    fun normalizeThreadName_stripsNumericSuffixes() {
        assertEquals("Binder", RuntimeHealthTracker.normalizeThreadName("Binder:17726_A"))
        assertEquals("pool-thread", RuntimeHealthTracker.normalizeThreadName("pool-12-thread-3"))
        assertEquals("AsyncTask", RuntimeHealthTracker.normalizeThreadName("AsyncTask #4"))
        assertEquals("Thread", RuntimeHealthTracker.normalizeThreadName("Thread-42"))
    }

    @Test
    fun normalizeSmapsOwner_stripsDirectoryPrefixes() {
        assertEquals("anon:scudo:secondary", RuntimeHealthTracker.normalizeSmapsOwner("[anon:scudo:secondary]"))
        assertEquals("gemma-4-E2B-it.litertlm", RuntimeHealthTracker.normalizeSmapsOwner("/data/user/0/com.substream.browser/files/ai_models/gemma-4-E2B-it.litertlm"))
        assertEquals("libwhisper.so", RuntimeHealthTracker.normalizeSmapsOwner("/data/app/~~xyz/com.substream.browser/lib/arm64/libwhisper.so"))
        assertEquals("anon:dalvik-dex", RuntimeHealthTracker.normalizeSmapsOwner("[anon:dalvik-classes21.dex extracted in memory from /data/app/~~xyz/base.apk]"))
        assertEquals("[anon]", RuntimeHealthTracker.normalizeSmapsOwner(""))
        assertFalse(RuntimeHealthTracker.normalizeSmapsOwner("/data/user/0/secret/model.bin").contains("/data/"))
    }
}
