package com.substream.browser.ai

import org.junit.Assert.assertTrue
import org.junit.Test

/** AI-NOTE: guards ADR-008 — LiteRT-LM needs .litertlm (not .task); whisper.cpp needs ggml .bin. */
class ModelCatalogTest {
    @Test fun llmModelsAreLitertlm() {
        AiModelManager.CATALOG.filter { it.kind == AiModelKind.LLM }.forEach {
            assertTrue(it.fileName, it.fileName.endsWith(".litertlm"))
            assertTrue(it.downloadUrl, it.downloadUrl.endsWith(it.fileName))
        }
    }

    @Test fun whisperModelsAreBin() {
        AiModelManager.CATALOG.filter { it.kind == AiModelKind.WHISPER }.forEach {
            assertTrue(it.fileName.endsWith(".bin"))
            assertTrue(it.downloadUrl.startsWith("https://"))
        }
    }
}
