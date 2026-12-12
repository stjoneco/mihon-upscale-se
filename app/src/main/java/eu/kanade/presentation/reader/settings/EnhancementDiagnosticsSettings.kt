package eu.kanade.presentation.reader.settings

import android.util.AtomicFile
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences
import eu.kanade.tachiyomi.util.storage.getUriCompat
import eu.kanade.tachiyomi.util.system.toShareIntent
import eu.kanade.tachiyomi.util.waifu2x.DiagnosticSummary
import eu.kanade.tachiyomi.util.waifu2x.EnhancementDiagnostics
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.components.CheckboxItem
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.util.collectAsState
import java.util.Locale

@Composable
internal fun EnhancementDiagnosticsSettings(preferences: ReaderPreferences) {
    val enabledPref = preferences.enhancementDiagnosticsEnabled()
    val enabled by enabledPref.collectAsState()
    val state by EnhancementDiagnostics.state.collectAsState()
    val context = LocalContext.current
    val view = LocalView.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var summary by remember { mutableStateOf<DiagnosticSummary?>(null) }

    CheckboxItem(
        label = stringResource(MR.strings.reader_diagnostics),
        checked = enabled,
        onClick = {
            if (enabled) EnhancementDiagnostics.stop()
            enabledPref.set(!enabled)
        },
    )

    LaunchedEffect(state) {
        summary = if (state == EnhancementDiagnostics.State.STOPPED) {
            withContext(Dispatchers.Default) { EnhancementDiagnostics.snapshot()?.summary() }
        } else {
            null
        }
    }
    if (!enabled && state == EnhancementDiagnostics.State.EMPTY) return

    if (state == EnhancementDiagnostics.State.RUNNING) {
        TextButton(onClick = EnhancementDiagnostics::stop) {
            Text(stringResource(MR.strings.reader_diagnostics_stop))
        }
    } else if (enabled) {
        TextButton(
            enabled = !busy,
            onClick = {
                failed = false
                val mode = view.display?.mode
                EnhancementDiagnostics.start(
                    context, preferences, mode?.refreshRate, mode?.let { "${it.physicalWidth}x${it.physicalHeight}" },
                )
            },
        ) {
            Text(stringResource(MR.strings.reader_diagnostics_start))
        }
    }

    summary?.let {
        val unknown = "—"
        val rate = it.pagesPerSecond?.let { rate -> String.format(Locale.getDefault(), "%.2f", rate) } ?: unknown
        val early = if (it.eligible > 0 && it.dropped == 0) {
            "${it.early * 100 / it.eligible}% (${it.early}/${it.eligible})"
        } else {
            unknown
        }
        Text(
            text = stringResource(
                MR.strings.reader_diagnostics_summary,
                it.engine ?: unknown, it.model ?: unknown, it.processed.toString(), it.presented.toString(),
                it.skipped.toString(), it.cancelled.toString(), it.errors.toString(), it.medianMs?.toString() ?: unknown,
                it.p95Ms?.toString() ?: unknown, rate, it.firstImprovedMs?.toString() ?: unknown, early, it.dropped.toString(),
            ),
            modifier = Modifier.padding(horizontal = 16.dp),
        )
    }
    if (state == EnhancementDiagnostics.State.STOPPED) {
        TextButton(
            enabled = !busy,
            onClick = {
                busy = true
                failed = false
                scope.launch {
                    try {
                        val intent = withContext(Dispatchers.IO) {
                            val snapshot = EnhancementDiagnostics.snapshot() ?: return@withContext null
                            EnhancementDiagnostics.export(context, snapshot).getUriCompat(context)
                                .toShareIntent(context, "text/csv")
                        }
                        if (intent != null) context.startActivity(intent)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        failed = true
                    } finally {
                        busy = false
                    }
                }
            },
        ) {
            Text(stringResource(MR.strings.reader_diagnostics_export))
        }
    }
    TextButton(
        enabled = !busy,
        onClick = {
            EnhancementDiagnostics.clear()
            failed = false
            busy = true
            scope.launch {
                try {
                    withContext(Dispatchers.IO) { AtomicFile(EnhancementDiagnostics.exportFile(context)).delete() }
                } finally {
                    busy = false
                }
            }
        },
    ) {
        Text(stringResource(MR.strings.reader_diagnostics_clear))
    }
    if (failed) Text(stringResource(MR.strings.reader_diagnostics_export_error), modifier = Modifier.padding(horizontal = 16.dp))
}
