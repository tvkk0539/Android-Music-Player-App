package com.example.ui.navigation

import androidx.compose.runtime.Immutable

/**
 * Top-level navigation destinations in PureBit's future-ready bottom bar / navigation rail.
 *
 * Future primary listening tabs can be inserted cleanly between [LIBRARY] and [MENU]
 * without restructuring any Menu Hub sub-screens or deep-links.
 */
enum class PureBitTab(val route: String) {
    LIBRARY("library"),
    MENU("menu")
}

/**
 * Dedicated drill-down utility destinations hosted inside the [PureBitTab.MENU] command center.
 */
enum class MenuSection(val route: String) {
    ROOT("menu_root"),
    SOURCES("menu_sources"),
    DOWNLOADS("menu_downloads"),
    AUDIO_ENGINE("menu_audio_engine"),
    VAULT_BACKUP("menu_vault_backup"),
    SYSTEM_DIAGNOSTICS("menu_system_diagnostics")
}

/**
 * Badge indicator rolled up onto the bottom-bar / rail [PureBitTab.MENU] item so
 * active cloud downloads and actionable diagnostics remain visible at a glance.
 */
@Immutable
sealed interface MenuBadgeState {
    data object None : MenuBadgeState
    data class ActiveDownloads(val count: Int) : MenuBadgeState
    data object AttentionDot : MenuBadgeState
}

/**
 * Pure, immutable navigation state governing PureBit's top-level tabs and Menu sub-stack.
 */
@Immutable
data class AppNavigationState(
    val activeTab: PureBitTab = PureBitTab.LIBRARY,
    val activeMenuSection: MenuSection = MenuSection.ROOT
) {
    /**
     * True when system Back should pop the active Menu utility sub-screen back to [MenuSection.ROOT].
     */
    val canNavigateBackInMenu: Boolean
        get() = activeTab == PureBitTab.MENU && activeMenuSection != MenuSection.ROOT

    /**
     * Handles bottom-bar or navigation-rail tab selection.
     * Re-tapping [PureBitTab.MENU] while inside a sub-screen pops smoothly back to [MenuSection.ROOT].
     */
    fun selectTab(tab: PureBitTab): AppNavigationState {
        return if (tab == PureBitTab.MENU && activeTab == PureBitTab.MENU) {
            copy(activeMenuSection = MenuSection.ROOT)
        } else {
            copy(activeTab = tab)
        }
    }

    /**
     * Navigates directly into a specific [MenuSection] from either Menu root or another tab
     * (e.g., Library empty state deep-linking straight to [MenuSection.SOURCES]).
     */
    fun openMenuSection(section: MenuSection): AppNavigationState {
        return AppNavigationState(
            activeTab = PureBitTab.MENU,
            activeMenuSection = section
        )
    }

    /**
     * Pops an active Menu utility sub-screen back to [MenuSection.ROOT].
     */
    fun navigateBackInMenu(): AppNavigationState {
        return if (canNavigateBackInMenu) {
            copy(activeMenuSection = MenuSection.ROOT)
        } else {
            this
        }
    }

    /**
     * Returns to [PureBitTab.LIBRARY] and resets the Menu sub-stack to [MenuSection.ROOT].
     */
    fun resetToLibrary(): AppNavigationState {
        return AppNavigationState(
            activeTab = PureBitTab.LIBRARY,
            activeMenuSection = MenuSection.ROOT
        )
    }
}

/**
 * Computes the priority-ordered badge shown on the top-level [PureBitTab.MENU] navigation item.
 *
 * Priority:
 * 1. Active or queued cloud downloads -> numeric [MenuBadgeState.ActiveDownloads] badge
 * 2. Actionable Vault match review, pending crash reports, or missing system stability permissions -> [MenuBadgeState.AttentionDot]
 * 3. Otherwise -> [MenuBadgeState.None]
 */
fun computeMenuBadgeState(
    activeDownloadCount: Int,
    vaultReviewCount: Int,
    crashReportCount: Int,
    needsHealthAttention: Boolean
): MenuBadgeState {
    if (activeDownloadCount > 0) {
        return MenuBadgeState.ActiveDownloads(activeDownloadCount)
    }
    if (vaultReviewCount > 0 || crashReportCount > 0 || needsHealthAttention) {
        return MenuBadgeState.AttentionDot
    }
    return MenuBadgeState.None
}
