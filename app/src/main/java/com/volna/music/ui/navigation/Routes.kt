package com.volna.music.ui.navigation

import kotlinx.serialization.Serializable

/** Вкладки нижнего меню. */
enum class Tab(val title: String) {
    Home("Главная"), Search("Поиск"), Collection("Коллекция"), Profile("Профиль")
}

/** Экраны, которые кладутся в стек поверх корня вкладки. */
@Serializable
sealed interface Route {
    /** true — нижнее меню и мини-плеер скрываются. */
    val hidesChrome: Boolean get() = false

    @Serializable data class Artist(val id: String) : Route
    @Serializable data class ArtistTracks(val id: String) : Route
    @Serializable data class Album(val id: String) : Route
    @Serializable data class Playlist(val id: String) : Route
    @Serializable data class Browse(val browseId: String, val params: String? = null, val title: String = "") : Route
    @Serializable data object Liked : Route
    @Serializable data object Storage : Route
    @Serializable data object StorageDownloads : Route
    @Serializable data object Stats : Route
    @Serializable data object Login : Route { override val hidesChrome get() = true }
    /** Отдельный полноэкранный экран «Волна» (нижнее меню и мини-плеер скрыты). */
    @Serializable data object Wave : Route { override val hidesChrome get() = true }
    @Serializable data object Diagnostics : Route { override val hidesChrome get() = true }
}
