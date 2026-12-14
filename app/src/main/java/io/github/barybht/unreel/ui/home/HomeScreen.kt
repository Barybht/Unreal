// SPDX-License-Identifier: GPL-3.0-or-later

package io.github.barybht.unreel.ui.home

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.github.barybht.unreel.R
import io.github.barybht.unreel.ui.components.HeroCookieButton
import io.github.barybht.unreel.ui.components.UnreelLoadingIndicator
import io.github.barybht.unreel.ui.theme.Spacing
import io.github.barybht.unreel.ui.theme.UnreelPreviews
import io.github.barybht.unreel.ui.theme.UnreelTheme

/**
 * Entry screen with the primary video picker action and Settings button.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun HomeScreen(
    isLoadingVideo: Boolean,
    onChooseVideo: () -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Scaffold(
        modifier = modifier.fillMaxSize(),
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = stringResource(R.string.app_name),
                        style = MaterialTheme.typography.titleLargeEmphasized,
                    )
                },
                actions = {
                    FilledTonalIconButton(
                        onClick = onOpenSettings,
                        colors = IconButtonDefaults.filledTonalIconButtonColors(
                            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                            contentColor = MaterialTheme.colorScheme.onSurface,
                        ),
                        modifier = Modifier.padding(end = Spacing.xs),
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_settings),
                            contentDescription = stringResource(R.string.cd_open_settings),
                            modifier = Modifier.size(SETTINGS_ICON_SIZE),
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = Color.Transparent,
                ),
            )
        },
    ) { innerPadding ->
        BoxWithConstraints(
            modifier = Modifier.fillMaxSize(),
        ) {
            if (maxHeight < Spacing.compactHeightThreshold) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding)
                        .consumeWindowInsets(innerPadding)
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = Spacing.lg, vertical = Spacing.md),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(Spacing.lg, Alignment.CenterVertically),
                ) {
                    HomeHeroAction(isLoadingVideo = isLoadingVideo, onChooseVideo = onChooseVideo)
                    HomeTagline()
                }
            } else {
                val taglineTop = (maxHeight / 2) + (Spacing.heroButtonSize / 2) + Spacing.lg

                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .consumeWindowInsets(innerPadding),
                ) {
                    Box(
                        modifier = Modifier.align(Alignment.Center),
                        contentAlignment = Alignment.Center,
                    ) {
                        HomeHeroAction(isLoadingVideo = isLoadingVideo, onChooseVideo = onChooseVideo)
                    }

                    Box(
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .padding(top = taglineTop, start = Spacing.lg, end = Spacing.lg)
                            .widthIn(max = Spacing.maxReadableContentWidth)
                            .fillMaxWidth(),
                        contentAlignment = Alignment.Center,
                    ) {
                        HomeTagline()
                    }
                }
            }
        }
    }
}

@Composable
private fun HomeTagline() {
    Text(
        text = stringResource(R.string.home_headline),
        style = MaterialTheme.typography.titleMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
    )
}

@Composable
private fun HomeHeroAction(isLoadingVideo: Boolean, onChooseVideo: () -> Unit) {
    if (isLoadingVideo) {
        UnreelLoadingIndicator()
    } else {
        HeroCookieButton(
            label = stringResource(R.string.home_action_choose_video),
            onClick = onChooseVideo,
        )
    }
}

private val SETTINGS_ICON_SIZE = 20.dp

@UnreelPreviews
@Composable
private fun HomeScreenPreview() {
    UnreelTheme(dynamicColor = false) {
        HomeScreen(
            isLoadingVideo = false,
            onChooseVideo = {},
            onOpenSettings = {},
        )
    }
}
