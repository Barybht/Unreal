// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.barybht.unreel.ui.settings

import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.barybht.unreel.BuildConfig
import io.github.barybht.unreel.R
import io.github.barybht.unreel.encoding.ImageFormat
import io.github.barybht.unreel.settings.FilenamePattern
import io.github.barybht.unreel.settings.ThemeMode
import io.github.barybht.unreel.settings.UserSettings
import io.github.barybht.unreel.ui.components.BlockSheetNestedScrollConnection
import io.github.barybht.unreel.ui.components.FormatAndQualitySelector
import io.github.barybht.unreel.ui.components.SheetDragHandlePill
import io.github.barybht.unreel.ui.theme.Spacing
import io.github.barybht.unreel.ui.theme.UnreelPreviews
import io.github.barybht.unreel.ui.theme.UnreelTheme
import io.github.barybht.unreel.ui.theme.formatShortFileSizeCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private data class LicenseEntry(val name: String, val license: String, val url: String)

/**
 * Modal settings sheet for export defaults, appearance, thumbnail cache cleanup,
 * diagnostics, and open-source licenses.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun SettingsSheet(
    open: Boolean,
    settings: UserSettings,
    cacheSizeBytes: Long,
    onDismiss: () -> Unit,
    onDefaultFormatChanged: (ImageFormat) -> Unit,
    onDefaultQualityChanged: (ImageFormat, Int) -> Unit,
    onFilenamePatternChanged: (FilenamePattern) -> Unit,
    onThemeModeChanged: (ThemeMode) -> Unit,
    onClearCache: () -> Unit,
    onCopyDiagnostics: () -> Unit,
    onOpenSourceCode: () -> Unit,
    modifier: Modifier = Modifier,
    onSharePerfLog: () -> Unit = {},
) {
    if (!open) return

    val sheetState = rememberBottomSheetState(
        initialValue = SheetValue.Hidden,
        enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
    )

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        dragHandle = null,
        containerColor = MaterialTheme.colorScheme.surface,
        modifier = modifier.statusBarsPadding(),
    ) {
        SettingsSheetContent(
            settings = settings,
            cacheSizeBytes = cacheSizeBytes,
            onClose = onDismiss,
            onDefaultFormatChanged = onDefaultFormatChanged,
            onDefaultQualityChanged = onDefaultQualityChanged,
            onFilenamePatternChanged = onFilenamePatternChanged,
            onThemeModeChanged = onThemeModeChanged,
            onClearCache = onClearCache,
            onCopyDiagnostics = onCopyDiagnostics,
            onOpenSourceCode = onOpenSourceCode,
            onSharePerfLog = onSharePerfLog,
        )
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun SettingsSheetContent(
    settings: UserSettings,
    cacheSizeBytes: Long,
    onClose: () -> Unit,
    onDefaultFormatChanged: (ImageFormat) -> Unit,
    onDefaultQualityChanged: (ImageFormat, Int) -> Unit,
    onFilenamePatternChanged: (FilenamePattern) -> Unit,
    onThemeModeChanged: (ThemeMode) -> Unit,
    onClearCache: () -> Unit,
    onCopyDiagnostics: () -> Unit,
    onOpenSourceCode: () -> Unit,
    modifier: Modifier = Modifier,
    onSharePerfLog: () -> Unit = {},
) {
    var showingLicenses by rememberSaveable { mutableStateOf(false) }

    Column(modifier = modifier.fillMaxWidth()) {
        SheetDragHandlePill()
        SettingsSheetHeader(
            showingLicenses = showingLicenses,
            onBackFromLicenses = { showingLicenses = false },
            onClose = onClose,
        )
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

        AnimatedContent(
            targetState = showingLicenses,
            label = "SettingsSheetView",
        ) { inLicenses ->
            if (inLicenses) {
                OpenSourceLicensesView(
                    onClose = { showingLicenses = false },
                )
            } else {
                SettingsCardsBody(
                    settings = settings,
                    cacheSizeBytes = cacheSizeBytes,
                    onDefaultFormatChanged = onDefaultFormatChanged,
                    onDefaultQualityChanged = onDefaultQualityChanged,
                    onFilenamePatternChanged = onFilenamePatternChanged,
                    onThemeModeChanged = onThemeModeChanged,
                    onClearCache = onClearCache,
                    onCopyDiagnostics = onCopyDiagnostics,
                    onOpenLicenses = { showingLicenses = true },
                    onOpenSourceCode = onOpenSourceCode,
                    onSharePerfLog = onSharePerfLog,
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun SettingsSheetHeader(showingLicenses: Boolean, onBackFromLicenses: () -> Unit, onClose: () -> Unit) {
    val iconButtonColors = IconButtonDefaults.filledTonalIconButtonColors(
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        contentColor = MaterialTheme.colorScheme.onSurface,
    )
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = Spacing.md, end = Spacing.md, bottom = Spacing.sm),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        if (showingLicenses) {
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
            ) {
                FilledTonalIconButton(
                    onClick = onBackFromLicenses,
                    colors = iconButtonColors,
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_arrow_back),
                        contentDescription = stringResource(R.string.cd_navigate_back),
                        modifier = Modifier.size(HEADER_ICON_SIZE),
                    )
                }
                Text(
                    text = stringResource(R.string.about_licenses),
                    style = MaterialTheme.typography.titleLargeEmphasized,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            SettingsBadgePill(text = stringResource(R.string.about_license_short))
        } else {
            Text(
                text = stringResource(R.string.settings_title),
                style = MaterialTheme.typography.headlineSmallEmphasized,
                modifier = Modifier.padding(start = Spacing.xxs),
            )
            FilledTonalIconButton(
                onClick = onClose,
                colors = iconButtonColors,
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_close),
                    contentDescription = stringResource(R.string.cd_close),
                    modifier = Modifier.size(HEADER_ICON_SIZE),
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun SettingsCardsBody(
    settings: UserSettings,
    cacheSizeBytes: Long,
    onDefaultFormatChanged: (ImageFormat) -> Unit,
    onDefaultQualityChanged: (ImageFormat, Int) -> Unit,
    onFilenamePatternChanged: (FilenamePattern) -> Unit,
    onThemeModeChanged: (ThemeMode) -> Unit,
    onClearCache: () -> Unit,
    onCopyDiagnostics: () -> Unit,
    onOpenLicenses: () -> Unit,
    onOpenSourceCode: () -> Unit,
    onSharePerfLog: () -> Unit = {},
) {
    val context = LocalContext.current

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .nestedScroll(BlockSheetNestedScrollConnection)
            .verticalScroll(rememberScrollState())
            .navigationBarsPadding()
            .padding(horizontal = Spacing.md, vertical = Spacing.md),
        verticalArrangement = Arrangement.spacedBy(Spacing.sm),
    ) {
        SettingsCard {
            FormatAndQualitySelector(
                format = settings.defaultFormat,
                quality = settings.qualityFor(settings.defaultFormat),
                onFormatSelected = onDefaultFormatChanged,
                onQualityChanged = { q -> onDefaultQualityChanged(settings.defaultFormat, q) },
                sectionTitle = stringResource(R.string.settings_default_format),
            )

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            FilenamePatternSection(
                selectedPattern = settings.filenamePattern,
                extension = settings.defaultFormat.extension,
                onPatternSelected = onFilenamePatternChanged,
            )
        }

        SettingsCard {
            ThemeSection(
                selectedTheme = settings.themeMode,
                onThemeSelected = onThemeModeChanged,
            )
        }

        Card(
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            ),
            shape = MaterialTheme.shapes.extraLarge,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = Spacing.md, vertical = Spacing.sm),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.settings_thumbnail_cache),
                        style = MaterialTheme.typography.titleSmallEmphasized,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = stringResource(
                            R.string.settings_cache_used,
                            context.formatShortFileSizeCompat(cacheSizeBytes),
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                FilledTonalButton(
                    onClick = onClearCache,
                    enabled = cacheSizeBytes > 0L,
                    contentPadding = PaddingValues(horizontal = Spacing.sm, vertical = Spacing.xs),
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_delete),
                        contentDescription = null,
                        modifier = Modifier.size(ButtonDefaults.IconSize),
                    )
                    Spacer(modifier = Modifier.width(Spacing.xxs))
                    Text(
                        text = stringResource(R.string.action_clear),
                        maxLines = 1,
                    )
                }
            }
        }

        AboutCard(
            onCopyDiagnostics = onCopyDiagnostics,
            onOpenLicenses = onOpenLicenses,
            onOpenSourceCode = onOpenSourceCode,
            onSharePerfLog = onSharePerfLog,
        )

        Spacer(modifier = Modifier.height(Spacing.xs))
    }
}

@Composable
private fun SettingsCard(content: @Composable ColumnScope.() -> Unit) {
    Card(
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        ),
        shape = MaterialTheme.shapes.extraLarge,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(Spacing.md),
            verticalArrangement = Arrangement.spacedBy(Spacing.md),
            content = content,
        )
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun FilenamePatternSection(
    selectedPattern: FilenamePattern,
    extension: String,
    onPatternSelected: (FilenamePattern) -> Unit,
) {
    val exampleFilename = when (selectedPattern) {
        FilenamePattern.INDEX -> stringResource(R.string.filename_example_index, extension)
        FilenamePattern.TIMESTAMP -> stringResource(R.string.filename_example_timestamp, extension)
    }
    val patterns = FilenamePattern.entries

    Column(verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.settings_filename_pattern),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                contentColor = MaterialTheme.colorScheme.onSurface,
            ) {
                Text(
                    text = exampleFilename,
                    style = MaterialTheme.typography.labelMedium,
                    fontFamily = FontFamily.Monospace,
                    maxLines = 1,
                    modifier = Modifier.padding(horizontal = Spacing.sm, vertical = Spacing.xxs),
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
        ) {
            patterns.forEachIndexed { index, pattern ->
                val labelRes = when (pattern) {
                    FilenamePattern.INDEX -> R.string.filename_pattern_index
                    FilenamePattern.TIMESTAMP -> R.string.filename_pattern_timestamp
                }
                val shapes = when (index) {
                    0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                    patterns.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                    else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                }
                ToggleButton(
                    checked = selectedPattern == pattern,
                    onCheckedChange = { checked ->
                        if (checked) onPatternSelected(pattern)
                    },
                    shapes = shapes,
                    contentPadding = PaddingValues(horizontal = Spacing.sm, vertical = Spacing.xs),
                    modifier = Modifier
                        .weight(1f)
                        .semantics { role = Role.RadioButton },
                ) {
                    Text(
                        text = stringResource(labelRes),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ThemeSection(selectedTheme: ThemeMode, onThemeSelected: (ThemeMode) -> Unit) {
    val modes = ThemeMode.entries
    Column(verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
        Text(
            text = stringResource(R.string.settings_section_appearance),
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
        ) {
            modes.forEachIndexed { index, mode ->
                val labelRes = when (mode) {
                    ThemeMode.SYSTEM -> R.string.theme_system
                    ThemeMode.LIGHT -> R.string.theme_light
                    ThemeMode.DARK -> R.string.theme_dark
                }
                val shapes = when (index) {
                    0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                    modes.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                    else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                }
                ToggleButton(
                    checked = selectedTheme == mode,
                    onCheckedChange = { checked ->
                        if (checked) onThemeSelected(mode)
                    },
                    shapes = shapes,
                    contentPadding = PaddingValues(horizontal = Spacing.sm, vertical = Spacing.xs),
                    modifier = Modifier
                        .weight(1f)
                        .semantics { role = Role.RadioButton },
                ) {
                    Text(
                        text = stringResource(labelRes),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun AboutCard(
    onCopyDiagnostics: () -> Unit,
    onOpenLicenses: () -> Unit,
    onOpenSourceCode: () -> Unit,
    onSharePerfLog: () -> Unit,
) {
    Card(
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        ),
        shape = MaterialTheme.shapes.extraLarge,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(Spacing.md),
                verticalArrangement = Arrangement.spacedBy(Spacing.xs),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
                    ) {
                        Text(
                            text = stringResource(R.string.app_name),
                            style = MaterialTheme.typography.titleMediumEmphasized,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        SettingsBadgePill(text = BuildConfig.VERSION_NAME)
                    }
                    SettingsBadgePill(
                        text = stringResource(R.string.about_license_spdx),
                        emphasized = true,
                    )
                }
                Text(
                    text = stringResource(R.string.about_privacy_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            AboutListRow(
                title = stringResource(R.string.about_copy_diagnostics),
                subtitle = stringResource(R.string.about_diagnostics_subtitle),
                trailingIconRes = R.drawable.ic_copy,
                onClick = onCopyDiagnostics,
            )

            if (BuildConfig.DEBUG) {
                HorizontalDivider(
                    color = MaterialTheme.colorScheme.outlineVariant,
                    modifier = Modifier.padding(horizontal = Spacing.md),
                )

                AboutListRow(
                    title = stringResource(R.string.about_share_perf_log),
                    subtitle = stringResource(R.string.about_share_perf_log_subtitle),
                    trailingIconRes = R.drawable.ic_share,
                    onClick = onSharePerfLog,
                )
            }

            HorizontalDivider(
                color = MaterialTheme.colorScheme.outlineVariant,
                modifier = Modifier.padding(horizontal = Spacing.md),
            )

            AboutListRow(
                title = stringResource(R.string.about_licenses),
                subtitle = null,
                trailingIconRes = R.drawable.ic_chevron_right,
                onClick = onOpenLicenses,
            )

            HorizontalDivider(
                color = MaterialTheme.colorScheme.outlineVariant,
                modifier = Modifier.padding(horizontal = Spacing.md),
            )

            AboutListRow(
                title = stringResource(R.string.about_source_code),
                subtitle = stringResource(R.string.about_source_display),
                trailingIconRes = R.drawable.ic_chevron_right,
                onClick = onOpenSourceCode,
            )
        }
    }
}

@Composable
private fun AboutListRow(title: String, subtitle: String?, trailingIconRes: Int, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClick = onClick)
            .heightIn(min = ABOUT_ROW_MIN_HEIGHT)
            .padding(horizontal = Spacing.md, vertical = Spacing.sm),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (subtitle != null) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Spacer(modifier = Modifier.width(Spacing.sm))
        Icon(
            painter = painterResource(trailingIconRes),
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(ROW_TRAILING_ICON_SIZE),
        )
    }
}

private data class LoadedLicenses(val raw: String = "", val entries: List<LicenseEntry> = emptyList())

@Composable
private fun OpenSourceLicensesView(onClose: () -> Unit) {
    val context = LocalContext.current
    val loaded by produceState(initialValue = LoadedLicenses(), key1 = context) {
        value = withContext(Dispatchers.IO) {
            val raw = runCatching {
                context.assets.open(LICENSES_ASSET).bufferedReader().use { it.readText() }
            }.getOrDefault("")
            LoadedLicenses(raw = raw, entries = parseLicenseEntries(raw))
        }
    }
    val entries = loaded.entries

    Column(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f, fill = false)
                .nestedScroll(BlockSheetNestedScrollConnection)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = Spacing.md, vertical = Spacing.md),
            verticalArrangement = Arrangement.spacedBy(Spacing.sm),
        ) {
            Card(
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                ),
                shape = MaterialTheme.shapes.large,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = stringResource(R.string.licenses_summary),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(Spacing.md),
                )
            }

            Card(
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                ),
                shape = MaterialTheme.shapes.extraLarge,
                modifier = Modifier.fillMaxWidth(),
            ) {
                if (entries.isNotEmpty()) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        entries.forEachIndexed { index, entry ->
                            if (index > 0) {
                                HorizontalDivider(
                                    color = MaterialTheme.colorScheme.outlineVariant,
                                    modifier = Modifier.padding(horizontal = Spacing.md),
                                )
                            }
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = Spacing.md, vertical = Spacing.sm),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = entry.name,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurface,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = entry.url,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                Spacer(modifier = Modifier.width(Spacing.sm))
                                SettingsBadgePill(text = entry.license)
                            }
                        }
                    }
                } else if (loaded.raw.isNotEmpty()) {
                    Text(
                        text = loaded.raw,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(Spacing.md),
                    )
                }
            }
        }

        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = Spacing.md, vertical = Spacing.sm),
        ) {
            FilledTonalButton(
                onClick = onClose,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = Spacing.minTouchTarget),
            ) {
                Text(text = stringResource(R.string.action_close))
            }
        }
    }
}

@Composable
private fun SettingsBadgePill(text: String, emphasized: Boolean = false) {
    Surface(
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        contentColor = if (emphasized) {
            MaterialTheme.colorScheme.onSurface
        } else {
            MaterialTheme.colorScheme.onSurfaceVariant
        },
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelMedium,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = Spacing.sm, vertical = Spacing.xxs),
        )
    }
}

private fun parseLicenseEntries(raw: String): List<LicenseEntry> = raw.lineSequence()
    .mapNotNull { line ->
        val match = LICENSE_LINE_REGEX.matchEntire(line.trim()) ?: return@mapNotNull null
        LicenseEntry(
            name = match.groupValues[1].trim(),
            license = match.groupValues[2].trim(),
            url = match.groupValues[4].trim(),
        )
    }
    .toList()

private const val LICENSES_ASSET = "third_party_licenses.txt"
private val LICENSE_LINE_REGEX = Regex("""^-\s+(.+?)\s+—\s+([^\s(]+)\s+\((https?://)?([^)]+)\)$""")
private val HEADER_ICON_SIZE = 18.dp
private val ROW_TRAILING_ICON_SIZE = 18.dp
private val ABOUT_ROW_MIN_HEIGHT = 52.dp

@UnreelPreviews
@Composable
private fun SettingsSheetContentPreview() {
    UnreelTheme(dynamicColor = false) {
        Surface {
            SettingsSheetContent(
                settings = UserSettings(),
                cacheSizeBytes = 226_000L,
                onClose = {},
                onDefaultFormatChanged = {},
                onDefaultQualityChanged = { _, _ -> },
                onFilenamePatternChanged = {},
                onThemeModeChanged = {},
                onClearCache = {},
                onCopyDiagnostics = {},
                onOpenSourceCode = {},
            )
        }
    }
}
