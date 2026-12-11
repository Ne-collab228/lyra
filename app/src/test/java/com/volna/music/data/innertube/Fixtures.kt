package com.volna.music.data.innertube

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement

/** Загрузка JSON-фикстур из app/src/test/resources/innertube/. */
object Fixtures {
    private val json = Json { ignoreUnknownKeys = true }

    fun load(name: String): JsonElement {
        val stream = Fixtures::class.java.classLoader!!.getResourceAsStream("innertube/$name")
            ?: error("Нет фикстуры innertube/$name")
        return stream.use { json.parseToJsonElement(it.readBytes().toString(Charsets.UTF_8)) }
    }

    fun text(name: String): String =
        Fixtures::class.java.classLoader!!.getResourceAsStream("innertube/$name")!!.use { it.readBytes().toString(Charsets.UTF_8) }
}
