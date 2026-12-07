package com.h_ide4pda.unplugged

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

/**
 * The only colors of the app that do not come from Monet: the chart series must always differ.
 * Grid and axis labels still come from the theme.
 */
data class ChartColors(val power: Color, val temperature: Color, val screen: Color) {
    val powerFill get() = power.copy(alpha = 0.2f)

    companion object {
        private val DARK = ChartColors(Color(0xFF5EA8FF), Color(0xFFFFB547), Color(0xFF9AA0A6))
        private val LIGHT = ChartColors(Color(0xFF1565C0), Color(0xFFC25100), Color(0xFF5F6368))

        @Composable
        fun current() = if (isSystemInDarkTheme()) DARK else LIGHT
    }
}
