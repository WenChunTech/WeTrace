package com.wetrace.app.ui.components

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.DateRangePicker
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDateRangePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.wetrace.app.data.model.DateRange
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

/** 让自定义日期范围可以在 rememberSaveable 中保存与恢复。 */
val DateRangeSaver: Saver<DateRange, Any> = listSaver(
    save = { listOf(it.key, it.startDate?.toString().orEmpty(), it.endDate?.toString().orEmpty()) },
    restore = { DateRange.fromKey(it.getOrNull(0), it.getOrNull(1), it.getOrNull(2)) },
)

/**
 * 自定义起止日期选择器。DatePicker 使用 UTC 零点毫秒，这里统一按 UTC 与 LocalDate 互转，
 * 再由 DateRange 按本地时区换算查询边界。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WeDateRangePickerDialog(
    initialRange: DateRange,
    onDismiss: () -> Unit,
    onConfirm: (DateRange) -> Unit,
) {
    val today = LocalDate.now()
    val initialStart = initialRange.startDate ?: today.minusDays(29)
    val initialEnd = initialRange.endDate ?: today
    val state = rememberDateRangePickerState(
        initialSelectedStartDateMillis = initialStart.toPickerMillis(),
        initialSelectedEndDateMillis = initialEnd.toPickerMillis(),
    )
    DatePickerDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            TextButton(
                onClick = {
                    val start = state.selectedStartDateMillis?.toLocalDate()
                    val end = state.selectedEndDateMillis?.toLocalDate() ?: start
                    if (start != null && end != null) onConfirm(DateRange.custom(start, end))
                },
                enabled = state.selectedStartDateMillis != null && state.selectedEndDateMillis != null,
            ) {
                Text("确定")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        },
    ) {
        DateRangePicker(
            state = state,
            modifier = Modifier.weight(1f),
            showModeToggle = false,
            title = {
                Text(
                    text = "自定义时间范围",
                    style = MaterialTheme.typography.labelMedium,
                    modifier = Modifier.padding(start = 24.dp, top = 16.dp),
                )
            },
            headline = {
                Text(
                    text = "选择开始与结束日期",
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.padding(start = 24.dp, bottom = 12.dp),
                )
            },
        )
    }
}

private fun LocalDate.toPickerMillis(): Long =
    atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()

private fun Long.toLocalDate(): LocalDate =
    Instant.ofEpochMilli(this).atZone(ZoneOffset.UTC).toLocalDate()
