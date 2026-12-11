package com.volna.music.data.auth

import com.volna.music.domain.model.Account
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull

data class ParsedAccount(val account: Account, val isSelected: Boolean)

/** Разбор ответа `account/accounts_list` (YouTube Music). Ищет `accountItem` в любом месте дерева. */
object AccountsParser {
    fun parse(root: JsonElement): List<ParsedAccount> {
        val out = mutableListOf<ParsedAccount>()
        walk(root, "accountItem") { item ->
            val o = item as? JsonObject ?: return@walk
            val name = runsText(o["accountName"]) ?: return@walk
            val email = runsText(o["accountByline"])
            val handle = runsText(o["channelHandle"])
            val avatar = (o["accountPhoto"] as? JsonObject)?.get("thumbnails").let { it as? JsonArray }
                ?.lastOrNull()?.let { (it as? JsonObject)?.get("url") as? JsonPrimitive }?.contentOrNull
            var pageId: String? = null
            walk(o, "pageIdToken") { t -> pageId = pageId ?: ((t as? JsonObject)?.get("pageId") as? JsonPrimitive)?.contentOrNull }
            val selected = (o["isSelected"] as? JsonPrimitive)?.booleanOrNull ?: false
            out += ParsedAccount(Account(name = name, email = email, handle = handle, avatarUrl = avatar, pageId = pageId), selected)
        }
        return out
    }

    private fun runsText(e: JsonElement?): String? {
        val o = e as? JsonObject ?: return null
        (o["simpleText"] as? JsonPrimitive)?.contentOrNull?.let { return it.ifBlank { null } }
        val runs = o["runs"] as? JsonArray ?: return null
        return runs.joinToString("") { ((it as? JsonObject)?.get("text") as? JsonPrimitive)?.contentOrNull ?: "" }.ifBlank { null }
    }

    internal fun walk(e: JsonElement, key: String, f: (JsonElement) -> Unit) {
        when (e) {
            is JsonObject -> for ((k, v) in e) {
                if (k == key) f(v)
                walk(v, key, f)
            }
            is JsonArray -> e.forEach { walk(it, key, f) }
            else -> {}
        }
    }
}
