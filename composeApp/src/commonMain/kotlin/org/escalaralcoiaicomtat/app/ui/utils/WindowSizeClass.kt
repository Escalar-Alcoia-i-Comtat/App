package org.escalaralcoiaicomtat.app.ui.utils

import androidx.compose.material3.windowsizeclass.ExperimentalMaterial3WindowSizeClassApi
import androidx.compose.material3.windowsizeclass.WindowSizeClass
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.toSize

/**
 * Calculates the [WindowSizeClass] of the current window, on every platform.
 *
 * The official library only provides this function on desktop, iOS and the web (Android needs an Activity), so this is
 * its implementation, which only uses common APIs.
 */
@Composable
@ExperimentalMaterial3WindowSizeClassApi
fun calculateWindowSizeClass(): WindowSizeClass {
    val density = LocalDensity.current
    val size = with(density) { LocalWindowInfo.current.containerSize.toSize().toDpSize() }
    return WindowSizeClass.calculateFromSize(size)
}
