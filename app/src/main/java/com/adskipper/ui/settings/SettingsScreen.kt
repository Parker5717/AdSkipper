package com.adskipper.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.adskipper.data.AdSkipperSettings
import java.util.Locale
import kotlin.math.roundToInt

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    settings: AdSkipperSettings,
    onBack: () -> Unit,
    onDetectionEnabledChange: (Boolean) -> Unit,
    onIgnoreHashtagsChange: (Boolean) -> Unit,
    onBannerCaptureButtonChange: (Boolean) -> Unit,
    onRequiredFramesChange: (Int) -> Unit,
    onSeekStepChange: (Float) -> Unit,
    onAddKeyword: (String) -> Unit,
    onRemoveKeyword: (String) -> Unit,
    onResetKeywords: () -> Unit,
    onAddExcludedKeyword: (String) -> Unit,
    onRemoveExcludedKeyword: (String) -> Unit,
    onResetExcludedKeywords: () -> Unit,
    onResetStats: () -> Unit,
) {
    Scaffold(modifier = Modifier.fillMaxSize()) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = onBack) {
                    Text("← Назад")
                }
            }

            Text(
                text = "Настройки",
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Bold,
            )
            Text(
                text = "Ключевые слова, чувствительность и статистика",
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            SettingsCard(title = "Детекция") {
                SwitchRow(
                    title = "Детекция включена",
                    hint = "Выключите, чтобы AdSkipper перестал искать рекламу, не отключая сервис.",
                    checked = settings.detectionEnabled,
                    onCheckedChange = onDetectionEnabledChange,
                )
                SwitchRow(
                    title = "Игнорировать хештеги",
                    hint = "Слова с # в подписи (например, #рубап) не считаются рекламой.",
                    checked = settings.ignoreHashtags,
                    onCheckedChange = onIgnoreHashtagsChange,
                )
                SwitchRow(
                    title = "Кнопка разметки баннера",
                    hint = "Показывать кнопку ◎ поверх TikTok, чтобы добавлять шаблоны баннеров.",
                    checked = settings.bannerCaptureButtonEnabled,
                    onCheckedChange = onBannerCaptureButtonChange,
                )
                Text(
                    text = "Совпадений подряд: ${settings.requiredConsecutiveFrames}",
                    style = MaterialTheme.typography.bodyLarge,
                )
                Slider(
                    value = settings.requiredConsecutiveFrames.toFloat(),
                    onValueChange = { onRequiredFramesChange(it.roundToInt()) },
                    valueRange = 1f..5f,
                    steps = 3,
                )
                Text(
                    text = "Сколько OCR-кадров подряд должно совпасть. 1 — быстрее, " +
                        "но больше ложных срабатываний.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            SettingsCard(title = "Ключевые слова") {
                Text(
                    text = "Слова, при которых запускается перемотка. " +
                        "Нажмите на слово, чтобы удалить.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                KeywordEditor(
                    keywords = settings.keywords.sorted(),
                    emptyText = "Список пуст — детекция не сработает.",
                    inputLabel = "Новое слово",
                    addLabel = "Добавить",
                    onAdd = onAddKeyword,
                    onRemove = onRemoveKeyword,
                )
                TextButton(onClick = onResetKeywords) {
                    Text("Сбросить к стандартным")
                }
            }

            SettingsCard(title = "Исключения") {
                Text(
                    text = "Если в распознанном тексте есть одно из этих слов, " +
                        "реклама не срабатывает. Например: обзор, инструкция.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                KeywordEditor(
                    keywords = settings.excludedKeywords.sorted(),
                    emptyText = "Исключений нет.",
                    inputLabel = "Слово-исключение",
                    addLabel = "Добавить",
                    onAdd = onAddExcludedKeyword,
                    onRemove = onRemoveExcludedKeyword,
                )
                TextButton(onClick = onResetExcludedKeywords) {
                    Text("Очистить исключения")
                }
            }

            SettingsCard(title = "Перемотка") {
                Text(
                    text = "Шаг перемотки: ${(settings.seekStep * 100f).roundToInt()}%",
                    style = MaterialTheme.typography.bodyLarge,
                )
                Slider(
                    value = settings.seekStep,
                    onValueChange = { onSeekStepChange((it * 100f).roundToInt() / 100f) },
                    valueRange = 0.02f..0.20f,
                    steps = 17,
                )
                Text(
                    text = "Сколько длины ролика прибавлять за один шаг " +
                        "перед бинарным поиском границы.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            SettingsCard(title = "Статистика") {
                StatRow("Найдено реклам", settings.stats.adsDetected.toString())
                StatRow("Запущено перемоток", settings.stats.seeksStarted.toString())
                StatRow("Успешно завершено", settings.stats.seeksCompleted.toString())
                StatRow(
                    "Последний конец рекламы",
                    settings.stats.lastEndFraction?.let {
                        String.format(Locale.ROOT, "%.1f%%", it * 100f)
                    } ?: "—",
                )
                StatRow("Probes в последней попытке", settings.stats.lastProbes.toString())
                OutlinedButton(
                    onClick = onResetStats,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Сбросить статистику")
                }
            }

            Text(
                text = "Версия 0.9.4 · этап 9: тумблер кнопки",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun SettingsCard(
    title: String,
    content: @Composable ColumnScope.() -> Unit,
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
            )
            content()
        }
    }
}

@Composable
private fun SwitchRow(
    title: String,
    hint: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
            )
            Text(
                text = hint,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun KeywordEditor(
    keywords: List<String>,
    emptyText: String,
    inputLabel: String,
    addLabel: String,
    onAdd: (String) -> Unit,
    onRemove: (String) -> Unit,
) {
    var input by rememberSaveable { mutableStateOf("") }
    val submit = {
        val value = input.trim()
        if (value.isNotEmpty()) {
            onAdd(value)
            input = ""
        }
    }

    if (keywords.isEmpty()) {
        Text(
            text = emptyText,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    } else {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            keywords.forEach { keyword ->
                AssistChip(
                    onClick = { onRemove(keyword) },
                    label = { Text("$keyword  ×") },
                )
            }
        }
        Text(
            text = "Нажмите на слово, чтобы удалить.",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }

    Row(verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(
            value = input,
            onValueChange = { input = it },
            label = { Text(inputLabel) },
            singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { submit() }),
            modifier = Modifier.weight(1f),
        )
        Button(
            onClick = submit,
            enabled = input.isNotBlank(),
            modifier = Modifier.padding(start = 8.dp),
        ) {
            Text(addLabel)
        }
    }
}

@Composable
private fun StatRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium,
        )
    }
}
