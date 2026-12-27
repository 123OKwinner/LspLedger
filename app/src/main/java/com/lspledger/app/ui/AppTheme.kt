package com.lspledger.app.ui

import android.app.Activity
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import top.yukonga.miuix.kmp.theme.ColorSchemeMode
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.ThemeController

/**
 * Unified financial semantic palette across all tabs, charts, and overlays.
 * - Expense: refined HyperOS coral-crimson (#E5484D)
 * - Income: crisp emerald-jade (#18A058)
 */
object LedgerColors {
    val ExpenseRed = Color(0xFFE5484D)
    val IncomeGreen = Color(0xFF18A058)
    val WarningAmber = Color(0xFFE6993A)

    const val EXPENSE_RED_HEX = "#E5484D"
    const val INCOME_GREEN_HEX = "#18A058"
}

/**
 * AsteriskNG-inspired Miuix Theme wrapper with proper Dark/Light mode controller
 * and adaptive edge-to-edge status/navigation bar icon appearance.
 */
@Composable
fun LspLedgerTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit
) {
    val controller = remember(darkTheme) {
        ThemeController(if (darkTheme) ColorSchemeMode.Dark else ColorSchemeMode.Light)
    }

    MiuixTheme(controller = controller) {
        SystemBarAppearance(darkTheme = darkTheme)
        content()
    }
}

@Composable
private fun SystemBarAppearance(darkTheme: Boolean) {
    val view = LocalView.current
    if (view.isInEditMode) return
    SideEffect {
        val window = (view.context as? Activity)?.window ?: return@SideEffect
        WindowCompat.getInsetsController(window, view).apply {
            isAppearanceLightStatusBars = !darkTheme
            isAppearanceLightNavigationBars = !darkTheme
        }
    }
}
