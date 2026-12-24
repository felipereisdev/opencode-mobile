package ai.opencode.feature.drawer.board

import ai.opencode.core.strings.localized
import ai.opencode.feature.drawer.R
import ai.opencode.server.model.OpenCodeModel
import ai.opencode.server.model.OpenCodeModelRef

/** The server's models by provider, for a role or a task to use. */
data class ModelChoices(val models: List<OpenCodeModel> = emptyList()) {
    data class Provider(val id: String, val title: String, val canonicalID: String?, val models: List<OpenCodeModel>)

    val providers: List<Provider>
        get() = models.groupBy { it.providerID }.map { (id, list) ->
            Provider(id, list.first().providerTitle, list.first().canonicalProviderID, list)
        }

    /** The providers with a model whose name or ID has [query]. */
    fun providers(query: String): List<Provider> {
        val text = query.trim()
        if (text.isEmpty()) return providers
        return providers.mapNotNull { provider ->
            val found = provider.models.filter { it.name.contains(text, ignoreCase = true) || it.modelID.contains(text, ignoreCase = true) }
            if (found.isEmpty()) null else provider.copy(models = found)
        }
    }

    fun model(ref: OpenCodeModelRef): OpenCodeModel? =
        models.firstOrNull { it.providerID == ref.providerID && (it.modelID == ref.id || it.key == ref.id) }

    /** “Claude Opus 5 · High”; a model the server no longer lists keeps its ID. */
    fun title(ref: OpenCodeModelRef): String {
        val name = model(ref)?.name ?: ref.id
        return ref.variant?.let { localized(R.string.drawer_board_model_variant, name, variantTitle(it)) } ?: name
    }

    companion object {
        fun variantTitle(variant: String): String = variant.replaceFirstChar { it.uppercase() }
    }
}
