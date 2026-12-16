package com.opendroid.ai.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.opendroid.ai.ui.theme.AmeRadius
import com.opendroid.ai.ui.theme.AmeSpacing
import com.opendroid.ai.ui.theme.AppTheme
import com.opendroid.ai.ui.viewmodel.HistoryViewModel
import com.opendroid.ai.ui.viewmodel.MacroViewModel
import com.opendroid.ai.ui.viewmodel.MemoryViewModel
import com.opendroid.ai.ui.viewmodel.SocialViewModel

enum class SpaceSection(val label: String) {
    MEMORY("Memory"),
    SOCIAL("Social"),
    MACROS("Macros"),
    LOGS("Activity Logs")
}

/**
 * Calm hub consolidating Memory, Social, Macros (+ Routines), and Activity Logs into a
 * single 5-tab navigation destination without dropping any underlying functionality.
 */
@Composable
fun SpaceScreen(
    memoryViewModel: MemoryViewModel,
    socialViewModel: SocialViewModel,
    macroViewModel: MacroViewModel,
    historyViewModel: HistoryViewModel,
    onNavigateToRoutines: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = AppTheme.colors
    var activeSection by rememberSaveable { mutableStateOf(SpaceSection.MEMORY) }

    Column(modifier = modifier.fillMaxSize()) {
        Surface(
            color = colors.surface,
            border = BorderStroke(0.5.dp, colors.borderColor)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = AmeSpacing.screenHorizontal, vertical = AmeSpacing.sm),
                horizontalArrangement = Arrangement.spacedBy(AmeSpacing.sm)
            ) {
                SpaceSection.entries.forEach { section ->
                    val isSelected = activeSection == section
                    Surface(
                        onClick = { activeSection = section },
                        shape = RoundedCornerShape(AmeRadius.pill),
                        color = if (isSelected) colors.accentSoft else colors.elevatedSurface,
                        border = BorderStroke(
                            0.75.dp,
                            if (isSelected) colors.accentPrimary.copy(alpha = 0.5f) else colors.borderColor
                        ),
                        modifier = Modifier.semantics { selected = isSelected }
                    ) {
                        Text(
                            text = section.label,
                            style = MaterialTheme.typography.labelLarge,
                            color = if (isSelected) colors.accentPrimary else colors.textSecondary,
                            modifier = Modifier.padding(horizontal = AmeSpacing.lg, vertical = AmeSpacing.sm)
                        )
                    }
                }
            }
        }

        Box(modifier = Modifier.fillMaxSize()) {
            when (activeSection) {
                SpaceSection.MEMORY -> MemoryScreen(viewModel = memoryViewModel)
                SpaceSection.SOCIAL -> SocialScreen(viewModel = socialViewModel)
                SpaceSection.MACROS -> MacrosScreen(
                    viewModel = macroViewModel,
                    onNavigateToRoutines = onNavigateToRoutines
                )
                SpaceSection.LOGS -> LogsScreen(viewModel = historyViewModel)
            }
        }
    }
}
