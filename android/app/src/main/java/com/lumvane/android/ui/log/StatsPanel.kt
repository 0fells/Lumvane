@file:OptIn(ExperimentalMaterial3Api::class)

package com.lumvane.android.ui.log

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BarChart
import android.app.Application
import android.content.pm.PackageManager
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import com.lumvane.android.ui.components.AppCard
import kotlin.math.roundToInt
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.lumvane.android.R
import com.lumvane.android.service.formatBytes
import com.lumvane.android.ui.AppGraph
import com.lumvane.android.ui.components.EmptyState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class UsageRow(val id: String, val name: String, val up: Long, val down: Long, val detail: String? = null)

enum class StatsPeriod(val seconds: Long, val label: Int) {
    DAY(86_400L, R.string.stats_24h),
    WEEK(7 * 86_400L, R.string.stats_7d),
    MONTH(30 * 86_400L, R.string.stats_30d),
}

sealed interface StatsContent {
    data object Loading : StatsContent
    data object Failed : StatsContent
    data class Ready(val rows: List<UsageRow>) : StatsContent
}

data class StatsState(
    val period: StatsPeriod = StatsPeriod.DAY,
    val byApps: Boolean = false,
    val content: StatsContent = StatsContent.Loading,
)

class StatsViewModel(private val app: Application) : AndroidViewModel(app) {
    private val repos = AppGraph.repos(app)
    private val _state = MutableStateFlow(StatsState())
    val state: StateFlow<StatsState> = _state.asStateFlow()
    private var refreshJob: Job? = null

    init { refresh() }

    fun setPeriod(p: StatsPeriod) = refresh(_state.value.copy(period = p))
    fun setByApps(v: Boolean) = refresh(_state.value.copy(byApps = v))
    fun retry() = refresh(_state.value)

    private fun refresh(selection: StatsState = _state.value) {
        refreshJob?.cancel()
        val loading = selection.copy(content = StatsContent.Loading)
        _state.value = loading
        refreshJob = viewModelScope.launch {
            val to = System.currentTimeMillis() / 1000
            val from = to - selection.period.seconds
            val content = try {
                val rows = if (selection.byApps) {
                    repos.traffic.appUsage(from, to).map {
                        UsageRow("app:${it.processName}", appLabel(it.processName), it.up, it.down)
                    }
                } else {
                    profileUsage(from, to)
                }
                StatsContent.Ready(rows.sortedByDescending { it.up + it.down })
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                StatsContent.Failed
            }
            ensureActive()
            _state.value = loading.copy(content = content)
        }
    }

    private suspend fun profileUsage(from: Long, to: Long): List<UsageRow> {
        val metadata = repos.traffic.allConfigMeta().associateBy { it.profileId }
        val rows = repos.traffic.configUsage(from, to).map { usage ->
            val meta = metadata[usage.profileId]
            val name = meta?.name?.takeIf { it.isNotBlank() } ?: "#${usage.profileId}"
            val detail = listOfNotNull(meta?.groupName, meta?.serverAddress)
                .filter { it.isNotBlank() }
                .joinToString(" · ")
                .ifEmpty { null }
            UsageRow(usage.profileId.toString(), name, usage.up, usage.down, detail)
        }
        val names = rows.groupingBy { it.name }.eachCount()
        val labels = rows.groupingBy { it.name to it.detail }.eachCount()
        return rows.map { row ->
            when {
                names.getValue(row.name) == 1 -> row.copy(detail = null)
                row.detail == null -> row.copy(detail = "#${row.id}")
                labels.getValue(row.name to row.detail) > 1 -> row.copy(detail = "${row.detail} · #${row.id}")
                else -> row
            }
        }
    }

    private fun appLabel(process: String): String {
        val pm = app.packageManager
        return try {
            pm.getApplicationLabel(pm.getApplicationInfo(process, 0)).toString()
        } catch (_: PackageManager.NameNotFoundException) {
            process
        } catch (_: RuntimeException) {
            process
        }
    }
}

@Composable
fun StatsPanel(vm: StatsViewModel = viewModel()) {
    val s by vm.state.collectAsState()
    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            StatsPeriod.entries.forEach { p ->
                FilterChip(selected = s.period == p, onClick = { vm.setPeriod(p) }, label = { Text(stringResource(p.label), maxLines = 1, softWrap = false) })
            }
        }
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(selected = !s.byApps, onClick = { vm.setByApps(false) }, label = { Text(stringResource(R.string.stats_by_configs), maxLines = 1, softWrap = false) })
            FilterChip(selected = s.byApps, onClick = { vm.setByApps(true) }, label = { Text(stringResource(R.string.stats_by_apps), maxLines = 1, softWrap = false) })
        }
        when (val content = s.content) {
            StatsContent.Loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    CircularProgressIndicator()
                    Text(stringResource(R.string.stats_loading))
                }
            }
            StatsContent.Failed -> EmptyState(
                title = stringResource(R.string.stats_load_failed),
                text = stringResource(R.string.stats_load_failed_hint),
                actionLabel = stringResource(R.string.stats_retry),
                onAction = vm::retry,
            )
            is StatsContent.Ready -> if (content.rows.isEmpty()) {
                EmptyState(
                    text = stringResource(R.string.stats_empty_hint),
                    icon = Icons.Filled.BarChart,
                    title = stringResource(R.string.stats_empty),
                )
            } else {
                val totalUp = content.rows.sumOf { it.up }
                val totalDown = content.rows.sumOf { it.down }
                val total = (totalUp + totalDown).coerceAtLeast(1L)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TotalCard(stringResource(R.string.stats_col_up), formatBytes(totalUp), MaterialTheme.colorScheme.tertiary, Modifier.weight(1f))
                    TotalCard(stringResource(R.string.stats_col_down), formatBytes(totalDown), MaterialTheme.colorScheme.primary, Modifier.weight(1f))
                }
                Text(
                    stringResource(R.string.stats_share), style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    items(content.rows, key = { it.id }) { r -> UsageBar(r, total) }
                }
            }
        }
    }
}

@Composable
private fun TotalCard(label: String, value: String, accent: Color, modifier: Modifier) {
    AppCard(modifier) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(label, style = MaterialTheme.typography.labelMedium, color = accent)
            Text(value, style = MaterialTheme.typography.titleMedium, maxLines = 1)
        }
    }
}

@Composable
private fun UsageBar(r: UsageRow, total: Long) {
    val down = MaterialTheme.colorScheme.primary
    val up = MaterialTheme.colorScheme.tertiary
    val track = MaterialTheme.colorScheme.surfaceVariant
    val share = (r.up + r.down).toFloat() / total
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(r.name, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
            Text("${(share * 100).roundToInt()}%", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        r.detail?.let { detail ->
            Text(
                detail, maxLines = 2, overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Canvas(Modifier.fillMaxWidth().height(8.dp)) {
            val radius = CornerRadius(size.height / 2)
            drawRoundRect(track, size = size, cornerRadius = radius)
            val barW = (size.width * share).coerceAtLeast(if (r.up + r.down > 0) size.height else 0f)
            if (barW > 0f) {
                val sum = (r.up + r.down).coerceAtLeast(1L).toFloat()
                drawRoundRect(up, size = Size(barW, size.height), cornerRadius = radius)
                val downW = (barW * r.down / sum).coerceAtMost(barW)
                if (downW > 0f) drawRoundRect(down, size = Size(downW.coerceAtLeast(size.height).coerceAtMost(barW), size.height), cornerRadius = radius)
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Text("${stringResource(R.string.stats_col_up)}: ${formatBytes(r.up)}", style = MaterialTheme.typography.bodySmall, color = up)
            Text("${stringResource(R.string.stats_col_down)}: ${formatBytes(r.down)}", style = MaterialTheme.typography.bodySmall, color = down)
        }
    }
}
