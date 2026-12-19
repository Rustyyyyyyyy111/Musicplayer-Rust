package com.laughing.musicplayer

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.laughing.musicplayer.core.model.AppLayoutConfig
import com.laughing.musicplayer.core.model.DisplayStyle
import com.laughing.musicplayer.core.model.HomeSection
import com.laughing.musicplayer.core.model.LibraryCategory
import com.laughing.musicplayer.core.model.ListDensity
import com.laughing.musicplayer.core.model.NavTab
import com.laughing.musicplayer.core.model.NowPlayingAction
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class LayoutCustomizationTest {

    @Test
    fun `AppLayoutConfig enforces mandatory navigation tabs and ALL_SONGS category`() {
        val attemptHideAll = AppLayoutConfig(
            hiddenNavTabs = NavTab.entries.toSet(),
            hiddenLibraryCategories = LibraryCategory.entries.toSet()
        ).sanitized()

        // Mandatory tabs stay visible; only SEARCH may be hidden
        assertTrue(NavTab.LISTEN_NOW in attemptHideAll.visibleNavTabs)
        assertTrue(NavTab.LIBRARY in attemptHideAll.visibleNavTabs)
        assertTrue(NavTab.SETTINGS in attemptHideAll.visibleNavTabs)
        assertFalse(NavTab.SEARCH in attemptHideAll.visibleNavTabs)

        // ALL_SONGS stays visible
        assertTrue(LibraryCategory.ALL_SONGS in attemptHideAll.visibleLibraryCategories)
    }

    @Test
    fun `AppLayoutConfig JSON round-trip and corrupt config recovery work cleanly`() {
        val custom = AppLayoutConfig(
            homeSectionOrder = listOf(HomeSection.QUICK_PLAYLISTS, HomeSection.RECENTLY_PLAYED, HomeSection.AI_SMART_MIX),
            hiddenHomeSections = setOf(HomeSection.AI_SMART_MIX),
            navTabOrder = listOf(NavTab.LIBRARY, NavTab.LISTEN_NOW, NavTab.SETTINGS, NavTab.SEARCH),
            hiddenNavTabs = setOf(NavTab.SEARCH, NavTab.SETTINGS), // SETTINGS must stay visible
            hiddenNowPlayingActions = setOf(NowPlayingAction.CAST),
            listDensity = ListDensity.COMPACT,
            displayStyle = DisplayStyle.GRID
        )
        val restored = AppLayoutConfig.fromJsonString(custom.toJsonString())
        assertEquals(custom.homeSectionOrder, restored.homeSectionOrder)
        assertEquals(setOf(HomeSection.AI_SMART_MIX), restored.hiddenHomeSections)
        assertEquals(listOf(NavTab.LIBRARY, NavTab.LISTEN_NOW, NavTab.SETTINGS), restored.visibleNavTabs)
        assertFalse(restored.isNowPlayingActionVisible(NowPlayingAction.CAST))
        assertTrue(restored.isCompactDensity)
        assertEquals(DisplayStyle.GRID, restored.displayStyle)

        // Corrupt JSON falls back safely to defaults
        assertEquals(AppLayoutConfig.DEFAULT, AppLayoutConfig.fromJsonString("{{{corrupt"))
        assertEquals(AppLayoutConfig.DEFAULT, AppLayoutConfig.fromJsonString(""))
        assertEquals(AppLayoutConfig.DEFAULT, AppLayoutConfig.fromJsonString(null))
    }

    @Test
    fun `AppLayoutConfig moveItem handles reordering and out-of-bounds safely`() {
        val original = listOf("a", "b", "c")
        assertEquals(listOf("b", "c", "a"), AppLayoutConfig.moveItem(original, 0, 2))
        assertEquals(original, AppLayoutConfig.moveItem(original, 1, 1))
        assertEquals(original, AppLayoutConfig.moveItem(original, -1, 1))
        assertEquals(original, AppLayoutConfig.moveItem(original, 0, 9))
    }

    @Test
    fun `SettingsDataStore persists and resets layoutConfig cleanly`() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>() as MusicPlayerApplication
        val store = app.container.settingsDataStore

        val custom = AppLayoutConfig(
            listDensity = ListDensity.COMPACT,
            displayStyle = DisplayStyle.GRID,
            hiddenNavTabs = setOf(NavTab.SEARCH)
        )
        store.saveLayoutConfig(custom)
        val saved = store.preferencesFlow.first().layoutConfig
        assertEquals(ListDensity.COMPACT, saved.listDensity)
        assertEquals(DisplayStyle.GRID, saved.displayStyle)
        assertFalse(NavTab.SEARCH in saved.visibleNavTabs)

        store.resetLayoutConfig()
        val reset = store.preferencesFlow.first().layoutConfig
        assertEquals(AppLayoutConfig.DEFAULT, reset)
    }
}
