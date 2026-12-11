package com.volna.music.ui.navigation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Навигация с отдельным стеком на каждую вкладку.
 * Корень вкладки не лежит в стеке: пустой стек = показан корень.
 */
class AppNavState(
    initialTab: Tab = Tab.Home,
    initialStacks: Map<Tab, List<Route>> = emptyMap(),
) {
    var tab by mutableStateOf(initialTab)
        private set

    private val stacks: Map<Tab, androidx.compose.runtime.snapshots.SnapshotStateList<Route>> =
        Tab.entries.associateWith { t -> mutableStateListOf<Route>().apply { addAll(initialStacks[t].orEmpty()) } }

    /** Растёт при повторном тапе по активной вкладке — корневые экраны прокручиваются вверх. */
    var reselectTick by mutableIntStateOf(0)
        private set

    fun stack(t: Tab = tab): List<Route> = stacks.getValue(t)

    val top: Route? get() = stacks.getValue(tab).lastOrNull()
    val depth: Int get() = stacks.getValue(tab).size
    val hidesChrome: Boolean get() = top?.hidesChrome == true

    fun push(route: Route) {
        val s = stacks.getValue(tab)
        if (s.lastOrNull() == route) return
        s.add(route)
    }

    /** Открыть экран в конкретной вкладке (например, Login из профиля). */
    fun select(t: Tab) {
        if (t == tab) {
            val s = stacks.getValue(t)
            if (s.isEmpty()) reselectTick++ else s.clear()
        } else {
            tab = t
        }
    }

    /** true — событие «назад» обработано. */
    fun back(): Boolean {
        val s = stacks.getValue(tab)
        if (s.isNotEmpty()) { s.removeAt(s.lastIndex); return true }
        if (tab != Tab.Home) { tab = Tab.Home; return true }
        return false
    }

    fun canGoBack(): Boolean = stacks.getValue(tab).isNotEmpty() || tab != Tab.Home

    @Serializable
    private class Snapshot(val tab: Tab, val stacks: Map<Tab, List<Route>>)

    companion object {
        val Saver: Saver<AppNavState, String> = Saver(
            save = { s ->
                Json.encodeToString(Snapshot.serializer(), Snapshot(s.tab, Tab.entries.associateWith { s.stack(it).toList() }))
            },
            restore = { raw ->
                runCatching {
                    val snap = Json.decodeFromString(Snapshot.serializer(), raw)
                    AppNavState(snap.tab, snap.stacks)
                }.getOrNull()
            },
        )
    }
}

@Composable
fun rememberAppNavState(): AppNavState = rememberSaveable(saver = AppNavState.Saver) { AppNavState() }
