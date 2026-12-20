package dev.dubr1k.gigaam.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dev.dubr1k.gigaam.R
import dev.dubr1k.gigaam.ui.theme.AccentPalette
import dev.dubr1k.gigaam.ui.theme.AppearanceStore

/**
 * Выбор акцента: шесть палитр и переключатель системных цветов.
 *
 * Кружки показывают настоящий градиент палитры (светлый вариант → тёмный),
 * поэтому выбор видно до применения, а не после.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppearanceSheet(
    accent: AccentPalette?,
    dynamicColor: Boolean,
    dynamicAvailable: Boolean,
    streaming: Boolean,
    versionName: String = "",
    onUpdates: () -> Unit = {},
    onCredits: () -> Unit = {},
    onAi: () -> Unit = {},
    onAccentChange: (AccentPalette?) -> Unit,
    onDynamicChange: (Boolean) -> Unit,
    onStreamingChange: (Boolean) -> Unit,
    onMicrophone: (() -> Unit)? = null,
    onDismiss: () -> Unit,
    transcriptScalePercent: Int = AppearanceStore.DEFAULT_TRANSCRIPT_SCALE_PERCENT,
    onTranscriptScaleChange: (Int) -> Unit = {},
) {
    // Полная высота сразу: половина шторки оставляла нижние настройки
    // за пределами экрана, и они выглядели как отсутствующие.
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheetState) {
        // Прокрутка: на невысоком экране низ шторки (переключатели и версия)
        // иначе обрезается.
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState()),
        ) {
            Text(
                text = stringResource(R.string.appearance_title),
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
            )
            Text(
                text = stringResource(R.string.appearance_hint),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
            )

            if (onMicrophone != null) {
                androidx.compose.material3.TextButton(onClick = onMicrophone, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.mic_title))
                }
            }
            AccentPalette.entries.chunked(3).forEach { row ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                ) {
                    row.forEach { palette ->
                        AccentOption(
                            palette = palette,
                            selected = palette == accent && !dynamicColor,
                            onClick = { onAccentChange(palette) },
                        )
                    }
                }
            }
            if (accent != null) {
                androidx.compose.material3.TextButton(
                    onClick = { onAccentChange(null) },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(stringResource(R.string.appearance_clear_accent)) }
            }

            HorizontalDivider(modifier = Modifier.padding(top = 12.dp))

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.appearance_dynamic),
                        style = MaterialTheme.typography.bodyLarge,
                    )
                    Text(
                        text = stringResource(
                            when {
                                !dynamicAvailable -> R.string.appearance_dynamic_unavailable
                                accent != null -> R.string.appearance_dynamic_locked
                                else -> R.string.appearance_dynamic_hint
                            },
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                val systemLabel = stringResource(R.string.appearance_dynamic)
                Switch(
                    modifier = Modifier.semantics { contentDescription = systemLabel },
                    checked = dynamicColor && dynamicAvailable,
                    onCheckedChange = onDynamicChange,
                    enabled = dynamicAvailable && accent == null,
                )
            }

            HorizontalDivider()

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.streaming_title),
                        style = MaterialTheme.typography.bodyLarge,
                    )
                    Text(
                        text = stringResource(R.string.streaming_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(checked = streaming, onCheckedChange = onStreamingChange)
            }

            HorizontalDivider()

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = stringResource(R.string.transcript_scale_title),
                    style = MaterialTheme.typography.bodyLarge,
                )
                Text(
                    text = stringResource(R.string.transcript_scale_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                TranscriptScaleSelector(
                    scalePercent = transcriptScalePercent,
                    onScaleChange = onTranscriptScaleChange,
                )
            }

            androidx.compose.material3.TextButton(onClick = onAi, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.note_ai))
            }
            // Номер сборки в интерфейсе: без него нельзя отличить новый APK от
            // старого, а жалоба «ничего не изменилось» оказывается про установку.
            if (versionName.isNotBlank()) {
                HorizontalDivider()
                androidx.compose.material3.TextButton(
                    onClick = onUpdates, modifier = Modifier.fillMaxWidth(),
                ) { Text(stringResource(R.string.updates_title)) }
                Text(
                    text = stringResource(R.string.version_label, versionName),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 4.dp, bottom = 4.dp),
                )
            }

            // Лицензии и источники всегда доступны из настроек, даже если
            // номер сборки не передан.
            HorizontalDivider()
            androidx.compose.material3.TextButton(
                onClick = onCredits,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 20.dp),
            ) { Text(stringResource(R.string.credits_title)) }
        }
    }
}

@Composable
private fun AccentOption(
    palette: AccentPalette,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val label = stringResource(palette.labelRes())
    val ring = if (selected) MaterialTheme.colorScheme.onSurface else Color.Transparent
    val border = if (selected) 3.dp else 1.dp
    val borderColor = if (selected) ring else MaterialTheme.colorScheme.outlineVariant

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .clip(MaterialTheme.shapes.large)
            // Semantics описывает кружок для экранного диктора, но клик
            // обрабатывает clickable: без него палитра не выбиралась вовсе.
            .clickable(onClick = onClick)
            .semantics {
                contentDescription = label
                this.selected = selected
            }
            .padding(8.dp),
    ) {
        Box(
            modifier = Modifier
                .size(56.dp)
                .clip(CircleShape)
                .background(Brush.linearGradient(listOf(palette.light, palette.dark)))
                .border(border, borderColor, CircleShape)
                .padding(0.dp),
            contentAlignment = Alignment.Center,
        ) {
            if (selected) {
                Text(
                    text = "✓",
                    color = Color.White,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                )
            }
        }
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            textAlign = TextAlign.Center,
            color = if (selected) {
                MaterialTheme.colorScheme.onSurface
            } else {
                MaterialTheme.colorScheme.onSurfaceVariant
            },
            modifier = Modifier.padding(top = 6.dp),
        )
    }
}

/** Подписи палитр в интерфейсе. */
fun AccentPalette.labelRes(): Int = when (this) {
    AccentPalette.LAVENDER -> R.string.accent_lavender
    AccentPalette.OCEAN -> R.string.accent_ocean
    AccentPalette.EMERALD -> R.string.accent_emerald
    AccentPalette.SUNSET -> R.string.accent_sunset
    AccentPalette.CHERRY -> R.string.accent_cherry
    AccentPalette.GRAPHITE -> R.string.accent_graphite
}
