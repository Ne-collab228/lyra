package com.volna.music.ui

import com.volna.music.ui.navigation.AppNavState
import com.volna.music.ui.navigation.Route
import com.volna.music.ui.navigation.Tab
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppNavStateTest {
    @Test fun tabsKeepSeparateStacks() {
        val nav = AppNavState()
        nav.push(Route.Artist("a1"))
        nav.push(Route.Album("al1"))
        nav.select(Tab.Search)
        assertNull(nav.top)
        nav.push(Route.Playlist("p1"))
        nav.select(Tab.Home)
        assertEquals(Route.Album("al1"), nav.top)
        assertEquals(2, nav.depth)
        nav.select(Tab.Search)
        assertEquals(Route.Playlist("p1"), nav.top)
    }

    @Test fun backPopsThenReturnsToHome() {
        val nav = AppNavState()
        nav.select(Tab.Collection)
        nav.push(Route.Liked)
        assertTrue(nav.back())
        assertNull(nav.top)
        assertEquals(Tab.Collection, nav.tab)
        assertTrue(nav.back())
        assertEquals(Tab.Home, nav.tab)
        assertFalse(nav.back())
    }

    @Test fun reselectPopsToRootThenSignalsScroll() {
        val nav = AppNavState()
        nav.push(Route.Artist("a"))
        nav.select(Tab.Home)
        assertEquals(0, nav.depth)
        val tick = nav.reselectTick
        nav.select(Tab.Home)
        assertEquals(tick + 1, nav.reselectTick)
    }

    @Test fun doesNotPushDuplicateOnTop() {
        val nav = AppNavState()
        nav.push(Route.Artist("a"))
        nav.push(Route.Artist("a"))
        assertEquals(1, nav.depth)
    }

    @Test fun chromeHiddenOnLoginAndDiagnostics() {
        val nav = AppNavState()
        nav.select(Tab.Profile)
        nav.push(Route.Diagnostics)
        assertTrue(nav.hidesChrome)
        nav.back()
        assertFalse(nav.hidesChrome)
    }

    @Test fun saverRoundTrip() {
        val nav = AppNavState()
        nav.push(Route.Browse("FEx", "p", "Заголовок"))
        nav.select(Tab.Search)
        nav.push(Route.Album("al"))
        val saved = with(AppNavState.Saver) { object : androidx.compose.runtime.saveable.SaverScope { override fun canBeSaved(value: Any) = true }.save(nav) }!!
        val restored = AppNavState.Saver.restore(saved)!!
        assertEquals(Tab.Search, restored.tab)
        assertEquals(Route.Album("al"), restored.top)
        assertEquals(Route.Browse("FEx", "p", "Заголовок"), restored.stack(Tab.Home).single())
    }
}
