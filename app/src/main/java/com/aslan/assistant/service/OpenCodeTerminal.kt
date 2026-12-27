package com.aslan.assistant.service

import com.aslan.assistant.data.SettingsStore
import com.aslan.assistant.llm.*
import kotlinx.coroutines.CancellationException

internal object OpenCodeTerminal {
    const val help = """free-ai <soru> — APIsFreeLLM ile sohbet
opencode models — Zen modellerini listele
opencode run <soru> — Zen üzerinden yanıt al
opencode run -m <model> <soru> — belirli bir model kullan
opencode local models — bağlı Termux sunucusunun modelleri
opencode local run <soru> — Termux sunucusuna görev gönder
Tam CLI için Ubuntu • Yerleşik hedefinde opencode --help çalıştırın. Termux isteğe bağlıdır."""
    suspend fun askFree(query: String): Pair<Boolean, String> {
        if (query.isBlank()) return false to help
        if (SettingsStore.llmSettings.value.onlyUseOwnApiKey) return false to "Yalnızca kendi anahtarımı kullan açık."
        return try {
            val answer = LlmProviderFactory.createForType(ProviderType.APISFREE)
                .complete(LlmRequest("Türkçe yanıtla.", listOf(LlmMessage("user", query))))
            true to answer.content
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { false to (e.message ?: "Yanıt alınamadı.") }
    }

    suspend fun execute(line: String): Pair<Boolean, String> {
        val args = line.trim().split(Regex("\\s+"), limit = 2)
        if (args.size == 1 || args[1] in listOf("help", "--help")) return true to help
        val local = args[1].startsWith("local ")
        val type = if (local) ProviderType.OPENCODE_LOCAL else ProviderType.OPENCODE_ZEN
        val command = args[1].removePrefix("local ").trim()
        val settings = SettingsStore.llmSettings.value
        return try {
            if (command == "models") {
                val models = LlmProviderFactory.createForType(type, settings).fetchModels()
                SettingsStore.cacheModelsForProvider(type, models)
                return true to models.joinToString("\n") { it.id + if (it.isFreeTier) " • ücretsiz" else "" }
            }
            if (!command.startsWith("run ")) return false to help
            val text = command.removePrefix("run ").trim()
            val explicit = text.startsWith("-m ")
            val id = if (explicit) text.drop(3).substringBefore(' ') else settings.modelFor(type)
            val query = if (explicit) text.drop(3).substringAfter(' ', "").trim() else text
            if (id.isBlank() || query.isBlank()) return false to help
            val provider = LlmProviderFactory.createForType(type,
                settings.copy(selectedModels = settings.selectedModels + (type.name to id)))
            val answer = provider.complete(LlmRequest("Türkçe yanıt ver.", listOf(LlmMessage("user", query)), timeoutSec = 90))
            true to "${answer.modelUsed}\n${answer.content}"
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { false to (e.message ?: "OpenCode isteği tamamlanamadı.") }
    }
}
