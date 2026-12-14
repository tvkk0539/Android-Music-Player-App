package com.example

import com.example.ui.navigation.AppNavigationState
import com.example.ui.navigation.MenuBadgeState
import com.example.ui.navigation.MenuSection
import com.example.ui.navigation.PureBitTab
import com.example.ui.navigation.computeMenuBadgeState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MenuNavigationTest {

    @Test
    fun defaultStateStartsAtLibraryWithMenuRootAndNoBackIntercept() {
        val state = AppNavigationState()
        assertEquals(PureBitTab.LIBRARY, state.activeTab)
        assertEquals(MenuSection.ROOT, state.activeMenuSection)
        assertFalse(state.canNavigateBackInMenu)
    }

    @Test
    fun openingEachMenuSectionActivatesMenuTabAndEnablesBackNavigation() {
        val subSections = listOf(
            MenuSection.SOURCES,
            MenuSection.DOWNLOADS,
            MenuSection.AUDIO_ENGINE,
            MenuSection.VAULT_BACKUP,
            MenuSection.SYSTEM_DIAGNOSTICS
        )

        subSections.forEach { section ->
            val opened = AppNavigationState().openMenuSection(section)
            assertEquals(PureBitTab.MENU, opened.activeTab)
            assertEquals(section, opened.activeMenuSection)
            assertTrue("Expected back navigation enabled for $section", opened.canNavigateBackInMenu)

            val popped = opened.navigateBackInMenu()
            assertEquals(PureBitTab.MENU, popped.activeTab)
            assertEquals(MenuSection.ROOT, popped.activeMenuSection)
            assertFalse(popped.canNavigateBackInMenu)
        }
    }

    @Test
    fun retappingMenuTabInsideSubScreenResetsToMenuRoot() {
        val inSources = AppNavigationState(
            activeTab = PureBitTab.MENU,
            activeMenuSection = MenuSection.SOURCES
        )

        val retapped = inSources.selectTab(PureBitTab.MENU)
        assertEquals(PureBitTab.MENU, retapped.activeTab)
        assertEquals(MenuSection.ROOT, retapped.activeMenuSection)
        assertFalse(retapped.canNavigateBackInMenu)
    }

    @Test
    fun switchingAwayToLibraryPreservesMenuSubScreenUntilRetappedOrBackPressed() {
        val inDownloads = AppNavigationState().openMenuSection(MenuSection.DOWNLOADS)

        val backInLibrary = inDownloads.selectTab(PureBitTab.LIBRARY)
        assertEquals(PureBitTab.LIBRARY, backInLibrary.activeTab)
        assertEquals(MenuSection.DOWNLOADS, backInLibrary.activeMenuSection)
        assertFalse(backInLibrary.canNavigateBackInMenu)

        val returnedToMenu = backInLibrary.selectTab(PureBitTab.MENU)
        assertEquals(PureBitTab.MENU, returnedToMenu.activeTab)
        assertEquals(MenuSection.DOWNLOADS, returnedToMenu.activeMenuSection)
        assertTrue(returnedToMenu.canNavigateBackInMenu)
    }

    @Test
    fun navigateBackIsNoOpWhenAlreadyAtMenuRootOrOnLibraryTab() {
        val menuRoot = AppNavigationState(activeTab = PureBitTab.MENU, activeMenuSection = MenuSection.ROOT)
        assertEquals(menuRoot, menuRoot.navigateBackInMenu())

        val onLibraryWithSavedSub = AppNavigationState(
            activeTab = PureBitTab.LIBRARY,
            activeMenuSection = MenuSection.AUDIO_ENGINE
        )
        assertEquals(onLibraryWithSavedSub, onLibraryWithSavedSub.navigateBackInMenu())
    }

    @Test
    fun resetToLibraryClearsSubSectionAndReturnsToLibrary() {
        val inVault = AppNavigationState().openMenuSection(MenuSection.VAULT_BACKUP)
        val reset = inVault.resetToLibrary()

        assertEquals(PureBitTab.LIBRARY, reset.activeTab)
        assertEquals(MenuSection.ROOT, reset.activeMenuSection)
        assertFalse(reset.canNavigateBackInMenu)
    }

    @Test
    fun menuBadgePrioritizesActiveDownloadsOverAttentionIndicators() {
        assertEquals(
            MenuBadgeState.ActiveDownloads(3),
            computeMenuBadgeState(
                activeDownloadCount = 3,
                vaultReviewCount = 4,
                crashReportCount = 2,
                needsHealthAttention = true
            )
        )
    }

    @Test
    fun menuBadgeShowsAttentionDotWhenReviewCrashOrHealthNeedsAttention() {
        assertEquals(
            MenuBadgeState.AttentionDot,
            computeMenuBadgeState(
                activeDownloadCount = 0,
                vaultReviewCount = 1,
                crashReportCount = 0,
                needsHealthAttention = false
            )
        )
        assertEquals(
            MenuBadgeState.AttentionDot,
            computeMenuBadgeState(
                activeDownloadCount = 0,
                vaultReviewCount = 0,
                crashReportCount = 2,
                needsHealthAttention = false
            )
        )
        assertEquals(
            MenuBadgeState.AttentionDot,
            computeMenuBadgeState(
                activeDownloadCount = 0,
                vaultReviewCount = 0,
                crashReportCount = 0,
                needsHealthAttention = true
            )
        )
    }

    @Test
    fun menuBadgeIsNoneWhenAllSystemsClear() {
        assertEquals(
            MenuBadgeState.None,
            computeMenuBadgeState(
                activeDownloadCount = 0,
                vaultReviewCount = 0,
                crashReportCount = 0,
                needsHealthAttention = false
            )
        )
    }
}
