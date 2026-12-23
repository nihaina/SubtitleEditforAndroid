package com.subtitleedit.editor

/**
 * Single composition boundary for the editor screen.
 *
 * Back navigation and lifecycle/resource coordination are exposed through
 * this facade so the Activity does not need to know which editor subsystem owns them.
 * Activity level editor actions enter through this composition boundary.
 */
internal class EditorCoordinator(
    private val lifecycle: EditorLifecycleCoordinator,
    private val navigation: EditorNavigationCoordinator,
    private val state: EditorStateCoordinator
) {
    fun bindNavigation() = navigation.bind()

    fun onNavigateUp() = navigation.onNavigateUp()

    fun bindState() = state.bind()

    fun onStart() = lifecycle.onStart()
    fun onStop() = lifecycle.onStop()
    fun onDestroy() = lifecycle.onDestroy()
    fun onWindowFocusChanged(hasFocus: Boolean) = lifecycle.onWindowFocusChanged(hasFocus)
    fun onConfigurationChanged() = lifecycle.onConfigurationChanged()
}
