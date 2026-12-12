package com.medsnap.app.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.medsnap.app.R
import com.medsnap.app.ai.count.CountingEngineHolder
import com.medsnap.app.ai.known.KnownPhotoStore
import com.medsnap.app.data.prefs.AppSettings
import com.medsnap.app.data.prefs.SettingsStore
import com.medsnap.app.domain.flags.FlagThresholds
import com.medsnap.app.domain.tuning.ModelTuning
import com.medsnap.app.ui.components.BackButton
import com.medsnap.app.ui.components.CardTitle
import com.medsnap.app.ui.components.MsCard
import com.medsnap.app.ui.components.MsTopBar
import com.medsnap.app.ui.components.PagePadding
import com.medsnap.app.ui.theme.Ms
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.util.Locale
import javax.inject.Inject
import kotlin.math.roundToInt

@HiltViewModel
class ModelSettingsViewModel @Inject constructor(
    private val store: SettingsStore,
    private val engines: CountingEngineHolder,
    known: KnownPhotoStore,
) : ViewModel() {
    val settings: StateFlow<AppSettings> = store.settings.stateIn(viewModelScope, SharingStarted.Eagerly, AppSettings())
    val modelVersion = engines.version
    val knownNames: List<String> = known.photos.map { it.name }
    /** The confidence shipped with the model, used while the owner has not set one. */
    val modelConfidence: Float get() = engines.engine.defaultConfidence ?: 0.35f

    fun setTuning(t: ModelTuning) { viewModelScope.launch { store.setTuning(t) } }
    fun setThresholds(t: FlagThresholds) { viewModelScope.launch { store.setThresholds(t) } }
    fun resetAll() {
        viewModelScope.launch { store.setTuning(ModelTuning.DEFAULT); store.setThresholds(FlagThresholds()) }
    }
}

/**
 * Settings > Model settings: every number the photo scan uses, each with what it does, so the owner can try
 * one change at a time on the same photo and keep what works.
 */
@Composable
fun ModelSettingsScreen(onBack: () -> Unit, vm: ModelSettingsViewModel = hiltViewModel()) {
    val s by vm.settings.collectAsStateWithLifecycle()
    val version by vm.modelVersion.collectAsStateWithLifecycle()
    val t = s.tuning
    val f = s.thresholds
    val d = ModelTuning.DEFAULT
    val fd = FlagThresholds()

    Scaffold(topBar = { MsTopBar(title = { Text(stringResource(R.string.model_settings)) }, navigationIcon = { BackButton(onBack) }) }) { pad ->
        Column(Modifier.padding(pad).verticalScroll(rememberScrollState()).padding(PagePadding), verticalArrangement = Arrangement.spacedBy(13.dp)) {
            MsCard {
                CardTitle(stringResource(R.string.model_version, version), sub = stringResource(R.string.ms_intro))
            }

            Group(stringResource(R.string.ms_finding)) {
                Setting(
                    stringResource(R.string.ms_conf), stringResource(R.string.ms_conf_desc),
                    (t.detectConfidence ?: vm.modelConfidence.toDouble()), 0.15f..0.80f, fmt2(vm.modelConfidence.toDouble()),
                ) { vm.setTuning(t.copy(detectConfidence = it)) }
                Setting(stringResource(R.string.ms_iou), stringResource(R.string.ms_iou_desc), t.overlapIou, 0.30f..0.80f, fmt2(d.overlapIou)) {
                    vm.setTuning(t.copy(overlapIou = it))
                }
            }

            Group(stringResource(R.string.ms_group)) {
                SwitchSetting(stringResource(R.string.ms_zoom), stringResource(R.string.ms_zoom_desc), t.zoomEnabled) { vm.setTuning(t.copy(zoomEnabled = it)) }
                if (t.zoomEnabled) {
                    Setting(stringResource(R.string.ms_zoom_share), stringResource(R.string.ms_zoom_share_desc), t.zoomStripShare, 0.30f..0.90f, fmt2(d.zoomStripShare)) {
                        vm.setTuning(t.copy(zoomStripShare = it))
                    }
                    Setting(stringResource(R.string.ms_zoom_below), stringResource(R.string.ms_zoom_below_desc), t.zoomBelow, 0.20f..1.00f, fmt2(d.zoomBelow)) {
                        vm.setTuning(t.copy(zoomBelow = it))
                    }
                }
                Setting(
                    stringResource(R.string.ms_photo_size), stringResource(R.string.ms_photo_size_desc),
                    t.maxPhotoSide.toDouble(), 1200f..4000f, "${d.maxPhotoSide} px", steps = 13, format = { "${it.roundToInt()} px" },
                ) { vm.setTuning(t.copy(maxPhotoSide = (it / 200).roundToInt() * 200)) }
            }

            Group(stringResource(R.string.ms_naming)) {
                Setting(stringResource(R.string.ms_alone), stringResource(R.string.ms_alone_desc), t.modelAloneMin, 0.30f..0.95f, fmt2(d.modelAloneMin)) {
                    vm.setTuning(t.copy(modelAloneMin = it))
                }
                Setting(stringResource(R.string.ms_agree), stringResource(R.string.ms_agree_desc), t.agreeMargin, 0f..0.30f, fmt2(d.agreeMargin)) {
                    vm.setTuning(t.copy(agreeMargin = it))
                }
                SwitchSetting(stringResource(R.string.ms_stock), stringResource(R.string.ms_stock_desc), t.inStockOnly) { vm.setTuning(t.copy(inStockOnly = it)) }
            }

            Group(stringResource(R.string.ms_colours)) {
                Setting(stringResource(R.string.th_green), stringResource(R.string.ms_green_desc), f.green, 0.5f..1f, fmt2(fd.green)) { vm.setThresholds(f.copy(green = it)) }
                Setting(stringResource(R.string.th_yellow), stringResource(R.string.ms_yellow_desc), f.yellow, 0.3f..0.9f, fmt2(fd.yellow)) { vm.setThresholds(f.copy(yellow = it)) }
                Setting(stringResource(R.string.th_lead), stringResource(R.string.ms_lead_desc), f.minLead, 0f..0.3f, fmt2(fd.minLead)) { vm.setThresholds(f.copy(minLead = it)) }
                Setting(stringResource(R.string.th_model), stringResource(R.string.ms_count_conf_desc), f.modelConfidence, 0.2f..0.95f, fmt2(fd.modelConfidence)) {
                    vm.setThresholds(f.copy(modelConfidence = it))
                }
            }

            Group(stringResource(R.string.ms_known)) {
                SwitchSetting(stringResource(R.string.ms_known_use), stringResource(R.string.ms_known_desc), t.knownPhotos) { vm.setTuning(t.copy(knownPhotos = it)) }
                vm.knownNames.forEach { Text("• $it", fontSize = 12.sp, color = Ms.muted) }
            }

            TextButton(onClick = vm::resetAll, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.ms_reset_all)) }
        }
    }
}

private fun fmt2(v: Double) = String.format(Locale.US, "%.2f", v)

@Composable
private fun Group(title: String, content: @Composable () -> Unit) {
    MsCard {
        CardTitle(title)
        Column(Modifier.padding(top = 6.dp)) { content() }
    }
}

/** Name and value, a slider, then what the setting does and its default. Saves when the finger lifts. */
@Composable
private fun Setting(
    title: String,
    description: String,
    value: Double,
    range: ClosedFloatingPointRange<Float>,
    default: String,
    steps: Int = 0,
    format: (Float) -> String = { String.format(Locale.US, "%.2f", it) },
    onChange: (Double) -> Unit,
) {
    var local by remember(value) { mutableFloatStateOf(value.toFloat().coerceIn(range)) }
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(title, Modifier.weight(1f), fontSize = 13.sp, fontWeight = FontWeight.Bold, color = Ms.ink)
            Text(format(local), fontSize = 13.sp, fontWeight = FontWeight.Bold, color = Ms.primary)
        }
        Slider(value = local, onValueChange = { local = it }, onValueChangeFinished = { onChange(local.toDouble()) }, valueRange = range, steps = steps)
        Text(description, fontSize = 12.sp, color = Ms.muted, lineHeight = 17.sp)
        Text(stringResource(R.string.ms_default, default), Modifier.padding(top = 2.dp), fontSize = 11.sp, color = Ms.muted)
    }
    HorizontalDivider(color = Ms.line)
}

@Composable
private fun SwitchSetting(title: String, description: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 10.dp)) {
            Text(title, fontSize = 13.sp, fontWeight = FontWeight.Bold, color = Ms.ink)
            Text(description, Modifier.padding(top = 3.dp), fontSize = 12.sp, color = Ms.muted, lineHeight = 17.sp)
        }
        Switch(checked, onChange)
    }
    HorizontalDivider(color = Ms.line)
}
