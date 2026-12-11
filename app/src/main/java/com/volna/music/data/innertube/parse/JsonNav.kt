package com.volna.music.data.innertube.parse

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull

/*
 * null-безопасная навигация по JsonElement. Ответы InnerTube часто меняют вложенность,
 * поэтому парсеры ищут рендереры по ключу (findFirst/findAll), а не по абсолютным путям.
 */

internal operator fun JsonElement?.get(key: String): JsonElement? = (this as? JsonObject)?.get(key)?.takeIf { it !is JsonNull }

internal operator fun JsonElement?.get(index: Int): JsonElement? = (this as? JsonArray)?.getOrNull(index)?.takeIf { it !is JsonNull }

/** Путь из строковых ключей и целых индексов: `x.path("a", 0, "b")`. */
internal fun JsonElement?.path(vararg keys: Any): JsonElement? {
    var cur: JsonElement? = this
    for (k in keys) {
        cur = when (k) {
            is String -> cur[k]
            is Int -> cur[k]
            else -> null
        }
        if (cur == null) return null
    }
    return cur
}

internal val JsonElement?.str: String?
    get() = (this as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull

internal val JsonElement?.bool: Boolean?
    get() = (this as? JsonPrimitive)?.booleanOrNull

internal fun JsonElement?.list(): List<JsonElement> = (this as? JsonArray) ?: emptyList()

internal fun JsonElement?.objOrNull(): JsonObject? = this as? JsonObject

/** Первое значение под ключом [key] на любой глубине (обход в глубину, в порядке документа). */
internal fun JsonElement?.findFirst(key: String): JsonElement? {
    when (this) {
        is JsonObject -> {
            this[key]?.let { return it }
            for (v in values) v.findFirst(key)?.let { return it }
        }
        is JsonArray -> for (v in this) v.findFirst(key)?.let { return it }
        else -> {}
    }
    return null
}

/**
 * Все значения под ключами [keys] в порядке документа; внутрь найденного узла не заходит
 * (иначе вложенные рендереры одного типа дублировались бы).
 */
internal fun JsonElement?.findAll(vararg keys: String): List<Pair<String, JsonElement>> {
    val out = ArrayList<Pair<String, JsonElement>>()
    fun go(e: JsonElement?) {
        when (e) {
            is JsonObject -> for ((k, v) in e) {
                if (k in keys && v !is JsonNull) out += k to v else go(v)
            }
            is JsonArray -> e.forEach { go(it) }
            else -> {}
        }
    }
    go(this)
    return out
}

/** То же, но без захода внутрь найденного узла и только значения. */
internal fun JsonElement?.findAllValues(key: String): List<JsonElement> = findAll(key).map { it.second }

/** Склеенный текст объекта `{runs:[{text}]}` или `{simpleText}`; пустая строка, если нет. */
internal fun JsonElement?.text(): String {
    if (this == null) return ""
    this["simpleText"].str?.let { return it }
    this["content"].str?.let { return it }
    return this["runs"].list().joinToString("") { it["text"].str.orEmpty() }
}

internal fun JsonElement?.runs(): List<JsonElement> = this["runs"].list()

/** URL всех миниатюр из узла со списком `thumbnails` (на любой глубине). */
internal fun JsonElement?.thumbnails(): List<Thumb> {
    val arr = this.findFirst("thumbnails").list()
    return arr.mapNotNull { t ->
        val url = t["url"].str ?: return@mapNotNull null
        Thumb(url, (t["width"] as? JsonPrimitive)?.contentOrNull?.toIntOrNull() ?: 0, (t["height"] as? JsonPrimitive)?.contentOrNull?.toIntOrNull() ?: 0)
    }
}

internal data class Thumb(val url: String, val width: Int, val height: Int)
