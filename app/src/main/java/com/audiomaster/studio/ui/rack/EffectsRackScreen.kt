package com.audiomaster.studio.ui.rack

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.audiomaster.studio.domain.model.*
import com.audiomaster.studio.ui.components.*
import com.audiomaster.studio.ui.theme.StudioColors
import com.audiomaster.studio.ui.theme.StudioMonoStyle
import com.audiomaster.studio.viewmodel.StudioUiState

@Composable
fun EffectsRackScreen(
    state: StudioUiState,
    onSelectModule: (DspModuleType) -> Unit,
    onMoveModule: (fromIndex: Int, toIndex: Int) -> Unit,
    onUpdateDsp: (undoLabel: String?, (MasterDspChainState) -> MasterDspChainState) -> Unit,
    onApplyPreset: (String) -> Unit,
    onToggleAbBypass: () -> Unit,
    onToggleAbMatch: () -> Unit,
    onCaptureNoiseFromSelection: () -> Unit,
    onToggleLiveNoiseCapture: () -> Unit,
    modifier: Modifier = Modifier
) {
    val chain = state.dspChain
    val activeModule = state.selectedModule
    var presetMenuExpanded by remember { mutableStateOf(false) }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // Header: Mastering Preset Dropdown + Loudness-Matched A/B Controls
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Box(modifier = Modifier.weight(1f)) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(6.dp))
                        .background(StudioColors.CardSurface)
                        .border(1.dp, StudioColors.PanelBorder, RoundedCornerShape(6.dp))
                        .clickable { presetMenuExpanded = true }
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Icon(Icons.Default.Tune, null, tint = StudioColors.WarmthAmber, modifier = Modifier.size(16.dp))
                        Text("Mastering Presets", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    }
                    Icon(Icons.Default.ArrowDropDown, null, tint = StudioColors.TextSecondary, modifier = Modifier.size(18.dp))
                }
                DropdownMenu(
                    expanded = presetMenuExpanded,
                    onDismissRequest = { presetMenuExpanded = false },
                    modifier = Modifier.background(StudioColors.CardSurface)
                ) {
                    MasteringPresets.all.keys.forEach { name ->
                        DropdownMenuItem(
                            text = { Text(name, fontSize = 12.sp, color = StudioColors.TextPrimary) },
                            onClick = {
                                presetMenuExpanded = false
                                onApplyPreset(name)
                            }
                        )
                    }
                }
            }

            // A/B Loudness Match Toggle
            FilterChip(
                selected = chain.abLoudnessMatch,
                onClick = onToggleAbMatch,
                label = { Text("Match LUFS", fontSize = 10.sp) }
            )

            // Instant A/B Bypass Toggle
            Button(
                onClick = onToggleAbBypass,
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (chain.abBypassActive) StudioColors.BypassPurple else StudioColors.WarmthAmber,
                    contentColor = StudioColors.ChassisBg
                ),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                modifier = Modifier.height(34.dp)
            ) {
                Text(
                    if (chain.abBypassActive) "A: DRY" else "B: WET",
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }

        // Reorderable Signal Flow Chain Strip (Signal flows Left -> Right)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(8.dp))
                .background(StudioColors.RackSurface)
                .border(1.dp, StudioColors.PanelBorder, RoundedCornerShape(8.dp))
                .padding(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("MODULAR SIGNAL FLOW (LEFT -> RIGHT)", fontSize = 9.sp, fontWeight = FontWeight.Bold, color = StudioColors.TextMuted)
                val activeIdx = chain.moduleOrder.indexOf(activeModule)
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    SmallIconButton(
                        icon = Icons.AutoMirrored.Filled.ArrowBack,
                        enabled = activeIdx > 0,
                        onClick = { onMoveModule(activeIdx, activeIdx - 1) }
                    )
                    SmallIconButton(
                        icon = Icons.AutoMirrored.Filled.ArrowForward,
                        enabled = activeIdx in 0 until (chain.moduleOrder.lastIndex),
                        onClick = { onMoveModule(activeIdx, activeIdx + 1) }
                    )
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                chain.moduleOrder.forEachIndexed { idx, mod ->
                    val bypassed = chain.isModuleBypassed(mod)
                    val selected = mod == activeModule
                    ModuleSlotChip(
                        index = idx + 1,
                        module = mod,
                        selected = selected,
                        bypassed = bypassed,
                        onSelect = { onSelectModule(mod) },
                        onToggleBypass = {
                            onUpdateDsp("Toggle ${mod.shortName}") { it.withModuleBypassed(mod, !bypassed) }
                        }
                    )
                    if (idx < chain.moduleOrder.lastIndex) {
                        Text("→", color = StudioColors.TextMuted, fontSize = 12.sp)
                    }
                }
            }
        }

        // Active Module Detail Rack Panel
        when (activeModule) {
            DspModuleType.PARAMETRIC_EQ -> ParametricEqPanel(
                state = state,
                onUpdateEq = { eq -> onUpdateDsp(null) { it.copy(eq = eq) } }
            )
            DspModuleType.MULTIBAND_COMP -> MultibandCompressorPanel(
                state = state,
                onUpdateComp = { comp -> onUpdateDsp(null) { it.copy(compressor = comp) } }
            )
            DspModuleType.HARMONIC_SAT -> HarmonicSaturatorPanel(
                sat = chain.saturator,
                onUpdateSat = { sat -> onUpdateDsp(null) { it.copy(saturator = sat) } }
            )
            DspModuleType.STEREO_IMAGER -> StereoImagerPanel(
                imager = chain.imager,
                telemetry = state.telemetry,
                onUpdateImager = { img -> onUpdateDsp(null) { it.copy(imager = img) } }
            )
            DspModuleType.RESTORER -> AudioRestorerPanel(
                restorer = chain.restorer,
                hasNoiseProfile = state.hasNoiseProfile,
                isCapturingLive = state.isCapturingNoiseLive,
                onUpdateRestorer = { r -> onUpdateDsp(null) { it.copy(restorer = r) } },
                onCaptureFromSelection = onCaptureNoiseFromSelection,
                onToggleLiveCapture = onToggleLiveNoiseCapture
            )
            DspModuleType.TRUE_PEAK_LIMITER -> TruePeakLimiterPanel(
                limiter = chain.limiter,
                masterOutputGainDb = chain.masterOutputGainDb,
                telemetry = state.telemetry,
                abBypassActive = chain.abBypassActive,
                onUpdateLimiter = { lim -> onUpdateDsp(null) { it.copy(limiter = lim) } },
                onUpdateMasterGain = { g -> onUpdateDsp(null) { it.copy(masterOutputGainDb = g) } }
            )
        }
    }
}

@Composable
private fun ModuleSlotChip(
    index: Int,
    module: DspModuleType,
    selected: Boolean,
    bypassed: Boolean,
    onSelect: () -> Unit,
    onToggleBypass: () -> Unit
) {
    val borderColor = when {
        selected -> StudioColors.SpectrumCyan
        !bypassed -> StudioColors.PanelBorder
        else -> Color(0xFF1C212A)
    }
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(if (selected) StudioColors.SpectrumCyan.copy(alpha = 0.14f) else StudioColors.CardSurface)
            .border(1.2.dp, borderColor, RoundedCornerShape(8.dp))
            .clickable(onClick = onSelect)
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        // Power / Bypass LED dot
        Box(
            modifier = Modifier
                .size(12.dp)
                .clip(CircleShape)
                .background(if (bypassed) StudioColors.TextMuted.copy(alpha = 0.35f) else StudioColors.MeterGreen)
                .clickable(onClick = onToggleBypass)
        )
        Column {
            Text("#$index", fontSize = 8.sp, color = StudioColors.TextMuted)
            Text(
                text = module.shortName,
                fontFamily = FontFamily.Monospace,
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold,
                color = if (bypassed) StudioColors.TextMuted else StudioColors.TextPrimary
            )
        }
    }
}

@Composable
private fun SmallIconButton(icon: androidx.compose.ui.graphics.vector.ImageVector, enabled: Boolean, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .size(24.dp)
            .clip(RoundedCornerShape(4.dp))
            .background(StudioColors.CardSurface)
            .border(1.dp, StudioColors.PanelBorder, RoundedCornerShape(4.dp))
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Icon(icon, null, tint = if (enabled) StudioColors.TextPrimary else StudioColors.TextMuted, modifier = Modifier.size(14.dp))
    }
}

// region 1. 8-Band Parametric EQ Panel

@Composable
private fun ParametricEqPanel(
    state: StudioUiState,
    onUpdateEq: (ParametricEqState) -> Unit
) {
    val eq = state.dspChain.eq
    var selectedBand by remember { mutableIntStateOf(2) }
    val band = eq.bands.getOrElse(selectedBand) { EqBandState() }

    fun updateBand(idx: Int, transform: (EqBandState) -> EqBandState) {
        val nextBands = eq.bands.mapIndexed { i, b -> if (i == idx) transform(b) else b }
        onUpdateEq(eq.copy(bands = nextBands))
    }

    ModuleCard(
        title = "8-BAND PARAMETRIC EQ + REAL-TIME FFT",
        bypassed = eq.bypassed,
        onToggleBypass = { onUpdateEq(eq.copy(bypassed = !eq.bypassed)) }
    ) {
        // Interactive FFT + Analytical Magnitude Curve + Draggable Nodes
        EqSpectrumGraph(
            bands = eq.bands,
            selectedBandIndex = selectedBand,
            eqCurveDb = state.eqCurveDb,
            preSpectrum = state.telemetry.preEqSpectrum,
            postSpectrum = state.telemetry.postEqSpectrum,
            onSelectBand = { selectedBand = it },
            onDragBand = { idx, newFreq, newGain ->
                selectedBand = idx
                updateBand(idx) { it.copy(enabled = true, frequencyHz = newFreq, gainDb = newGain) }
            }
        )

        // Band selector pills (1..8)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            eq.bands.forEachIndexed { idx, b ->
                val isSel = idx == selectedBand
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(
                            when {
                                isSel -> StudioColors.SpectrumCyan.copy(alpha = 0.22f)
                                b.enabled -> StudioColors.RackSurface
                                else -> Color(0xFF101319)
                            }
                        )
                        .border(
                            1.dp,
                            if (isSel) StudioColors.SpectrumCyan else StudioColors.PanelBorder,
                            RoundedCornerShape(6.dp)
                        )
                        .clickable { selectedBand = idx }
                        .padding(horizontal = 9.dp, vertical = 5.dp)
                ) {
                    Text(
                        text = "B${idx + 1} ${formatFreqShort(b.frequencyHz)}",
                        fontFamily = FontFamily.Monospace,
                        fontSize = 10.sp,
                        color = if (b.enabled) StudioColors.TextPrimary else StudioColors.TextMuted
                    )
                }
            }
        }

        // Selected Band Filter Type & Enable Row
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            FilterChip(
                selected = band.enabled,
                onClick = { updateBand(selectedBand) { it.copy(enabled = !it.enabled) } },
                label = { Text(if (band.enabled) "ON" else "OFF", fontSize = 10.sp) }
            )
            EqFilterType.entries.forEach { ft ->
                FilterChip(
                    selected = band.type == ft,
                    onClick = { updateBand(selectedBand) { it.copy(type = ft) } },
                    label = { Text(ft.label, fontSize = 10.sp) }
                )
            }
        }

        // Tactile Rotary Knobs for Selected Band + EQ Output Trim
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceEvenly
        ) {
            RotaryKnob(
                label = "FREQ",
                value = band.frequencyHz,
                valueRange = 20f..20000f,
                defaultValue = 1000f,
                valueText = formatFreqShort(band.frequencyHz),
                onValueChange = { f -> updateBand(selectedBand) { it.copy(frequencyHz = f) } },
                logarithmic = true
            )
            RotaryKnob(
                label = "GAIN",
                value = band.gainDb,
                valueRange = -18f..18f,
                defaultValue = 0f,
                valueText = "%+.1f dB".format(band.gainDb),
                onValueChange = { g -> updateBand(selectedBand) { it.copy(gainDb = g) } },
                accentColor = StudioColors.WarmthAmber
            )
            RotaryKnob(
                label = "Q FACTOR",
                value = band.q,
                valueRange = 0.3f..16f,
                defaultValue = 1.0f,
                valueText = "%.2f".format(band.q),
                onValueChange = { q -> updateBand(selectedBand) { it.copy(q = q) } },
                logarithmic = true
            )
            RotaryKnob(
                label = "EQ OUT",
                value = eq.outputGainDb,
                valueRange = -12f..12f,
                defaultValue = 0f,
                valueText = "%+.1f dB".format(eq.outputGainDb),
                onValueChange = { g -> onUpdateEq(eq.copy(outputGainDb = g)) },
                accentColor = StudioColors.MeterGreen
            )
        }
    }
}

// endregion

// region 2. Single-Band & 4-Band Multiband Dynamic Compressor Panel

@Composable
private fun MultibandCompressorPanel(
    state: StudioUiState,
    onUpdateComp: (MultibandCompressorState) -> Unit
) {
    val comp = state.dspChain.compressor
    var selectedBand by remember { mutableIntStateOf(0) }
    val activeIdx = if (comp.multibandMode) selectedBand else 0
    val band = comp.bands.getOrElse(activeIdx) { CompressorBandState() }
    val bandNames = listOf("LOW", "LO-MID", "HI-MID", "HIGH")

    fun updateBand(idx: Int, transform: (CompressorBandState) -> CompressorBandState) {
        val next = comp.bands.mapIndexed { i, b -> if (i == idx) transform(b) else b }
        onUpdateComp(comp.copy(bands = next))
    }

    ModuleCard(
        title = "SINGLE / 4-BAND MULTIBAND COMPRESSOR (LR4)",
        bypassed = comp.bypassed,
        onToggleBypass = { onUpdateComp(comp.copy(bypassed = !comp.bypassed)) }
    ) {
        // Single-Band vs 4-Band Multiband Mode Switch
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            FilterChip(
                selected = !comp.multibandMode,
                onClick = { onUpdateComp(comp.copy(multibandMode = false)) },
                label = { Text("Single-Band", fontSize = 11.sp) }
            )
            FilterChip(
                selected = comp.multibandMode,
                onClick = { onUpdateComp(comp.copy(multibandMode = true)) },
                label = { Text("4-Band LR4 Multiband", fontSize = 11.sp) }
            )
        }

        // Real-Time Per-Band Gain Reduction Meters & Band Selector
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(8.dp))
                .background(Color(0xFF0A0D11))
                .border(1.dp, StudioColors.PanelBorder, RoundedCornerShape(8.dp))
                .padding(10.dp),
            horizontalArrangement = Arrangement.SpaceEvenly
        ) {
            val count = if (comp.multibandMode) 4 else 1
            for (i in 0 until count) {
                val isSel = i == activeIdx
                Column(
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(if (isSel) StudioColors.SpectrumCyan.copy(alpha = 0.12f) else Color.Transparent)
                        .border(1.dp, if (isSel) StudioColors.SpectrumCyan else Color.Transparent, RoundedCornerShape(6.dp))
                        .clickable { selectedBand = i }
                        .padding(horizontal = 10.dp, vertical = 4.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    GainReductionBar(
                        label = if (comp.multibandMode) bandNames[i] else "FULL",
                        gainReductionDb = state.telemetry.compGainReductionDb.getOrElse(i) { 0f }
                    )
                }
            }
        }

        // Crossover Frequencies (when in 4-band mode)
        if (comp.multibandMode) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly
            ) {
                val x0 = comp.crossoverHz.getOrElse(0) { 120f }
                val x1 = comp.crossoverHz.getOrElse(1) { 1200f }
                val x2 = comp.crossoverHz.getOrElse(2) { 6500f }
                RotaryKnob(
                    label = "X-OVER 1",
                    value = x0,
                    valueRange = 50f..450f,
                    defaultValue = 120f,
                    valueText = formatFreqShort(x0),
                    onValueChange = { v -> onUpdateComp(comp.copy(crossoverHz = listOf(v, x1, x2))) },
                    size = 46.dp,
                    logarithmic = true
                )
                RotaryKnob(
                    label = "X-OVER 2",
                    value = x1,
                    valueRange = 500f..4000f,
                    defaultValue = 1200f,
                    valueText = formatFreqShort(x1),
                    onValueChange = { v -> onUpdateComp(comp.copy(crossoverHz = listOf(x0, v, x2))) },
                    size = 46.dp,
                    logarithmic = true
                )
                RotaryKnob(
                    label = "X-OVER 3",
                    value = x2,
                    valueRange = 4200f..14000f,
                    defaultValue = 6500f,
                    valueText = formatFreqShort(x2),
                    onValueChange = { v -> onUpdateComp(comp.copy(crossoverHz = listOf(x0, x1, v))) },
                    size = 46.dp,
                    logarithmic = true
                )
            }

            // Band Solo / Mute / Bypass buttons
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("BAND: ${bandNames[activeIdx]}", style = StudioMonoStyle, color = StudioColors.SpectrumCyan)
                Spacer(Modifier.weight(1f))
                FilterChip(
                    selected = band.solo,
                    onClick = { updateBand(activeIdx) { it.copy(solo = !it.solo) } },
                    label = { Text("S", fontSize = 10.sp) }
                )
                FilterChip(
                    selected = band.muted,
                    onClick = { updateBand(activeIdx) { it.copy(muted = !it.muted) } },
                    label = { Text("M", fontSize = 10.sp) }
                )
                FilterChip(
                    selected = band.bypassed,
                    onClick = { updateBand(activeIdx) { it.copy(bypassed = !it.bypassed) } },
                    label = { Text("BYP", fontSize = 10.sp) }
                )
            }
        }

        // Dynamics Knobs (Threshold, Ratio, Attack, Release, Knee, Makeup Gain)
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
            RotaryKnob(
                label = "THRESH",
                value = band.thresholdDb,
                valueRange = -48f..0f,
                defaultValue = -18f,
                valueText = "%.1f dB".format(band.thresholdDb),
                onValueChange = { v -> updateBand(activeIdx) { it.copy(thresholdDb = v) } }
            )
            RotaryKnob(
                label = "RATIO",
                value = band.ratio,
                valueRange = 1f..20f,
                defaultValue = 3f,
                valueText = "%.1f:1".format(band.ratio),
                onValueChange = { v -> updateBand(activeIdx) { it.copy(ratio = v) } },
                logarithmic = true,
                accentColor = StudioColors.WarmthAmber
            )
            RotaryKnob(
                label = "KNEE",
                value = band.kneeDb,
                valueRange = 0f..18f,
                defaultValue = 6f,
                valueText = "%.1f dB".format(band.kneeDb),
                onValueChange = { v -> updateBand(activeIdx) { it.copy(kneeDb = v) } }
            )
        }

        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
            RotaryKnob(
                label = "ATTACK",
                value = band.attackMs,
                valueRange = 0.5f..150f,
                defaultValue = 12f,
                valueText = "%.1f ms".format(band.attackMs),
                onValueChange = { v -> updateBand(activeIdx) { it.copy(attackMs = v) } },
                logarithmic = true
            )
            RotaryKnob(
                label = "RELEASE",
                value = band.releaseMs,
                valueRange = 15f..1500f,
                defaultValue = 120f,
                valueText = "%.0f ms".format(band.releaseMs),
                onValueChange = { v -> updateBand(activeIdx) { it.copy(releaseMs = v) } },
                logarithmic = true
            )
            RotaryKnob(
                label = "MAKEUP",
                value = band.makeupGainDb,
                valueRange = -12f..18f,
                defaultValue = 0f,
                valueText = "%+.1f dB".format(band.makeupGainDb),
                onValueChange = { v -> updateBand(activeIdx) { it.copy(makeupGainDb = v) } },
                accentColor = StudioColors.MeterGreen
            )
        }
    }
}

// endregion

// region 3. Harmonic Saturation & Exciter Panel

@Composable
private fun HarmonicSaturatorPanel(
    sat: HarmonicSaturatorState,
    onUpdateSat: (HarmonicSaturatorState) -> Unit
) {
    ModuleCard(
        title = "HARMONIC SATURATION & EXCITER (2x OVERSAMPLED)",
        bypassed = sat.bypassed,
        onToggleBypass = { onUpdateSat(sat.copy(bypassed = !sat.bypassed)) }
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SaturationType.entries.forEach { mode ->
                FilterChip(
                    selected = sat.mode == mode,
                    onClick = { onUpdateSat(sat.copy(mode = mode)) },
                    label = { Text(mode.label, fontSize = 11.sp) }
                )
            }
        }

        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
            RotaryKnob(
                label = "DRIVE",
                value = sat.driveDb,
                valueRange = 0f..24f,
                defaultValue = 2.5f,
                valueText = "+%.1f dB".format(sat.driveDb),
                onValueChange = { v -> onUpdateSat(sat.copy(driveDb = v)) },
                accentColor = StudioColors.WarmthAmber
            )
            RotaryKnob(
                label = "WARMTH",
                value = sat.warmth,
                valueRange = 0f..1f,
                defaultValue = 0.35f,
                valueText = "${(sat.warmth * 100).toInt()}%",
                onValueChange = { v -> onUpdateSat(sat.copy(warmth = v)) },
                accentColor = StudioColors.WarmthAmber
            )
            RotaryKnob(
                label = "EXCITER",
                value = sat.exciterAmount,
                valueRange = 0f..1f,
                defaultValue = 0.15f,
                valueText = "${(sat.exciterAmount * 100).toInt()}%",
                onValueChange = { v -> onUpdateSat(sat.copy(exciterAmount = v)) },
                accentColor = StudioColors.SpectrumCyan
            )
        }

        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
            RotaryKnob(
                label = "EXC FREQ",
                value = sat.exciterFreqHz,
                valueRange = 1800f..11000f,
                defaultValue = 4500f,
                valueText = formatFreqShort(sat.exciterFreqHz),
                onValueChange = { v -> onUpdateSat(sat.copy(exciterFreqHz = v)) },
                logarithmic = true
            )
            RotaryKnob(
                label = "MIX",
                value = sat.mix,
                valueRange = 0f..1f,
                defaultValue = 0.85f,
                valueText = "${(sat.mix * 100).toInt()}%",
                onValueChange = { v -> onUpdateSat(sat.copy(mix = v)) }
            )
            RotaryKnob(
                label = "TRIM",
                value = sat.outputTrimDb,
                valueRange = -12f..12f,
                defaultValue = 0f,
                valueText = "%+.1f dB".format(sat.outputTrimDb),
                onValueChange = { v -> onUpdateSat(sat.copy(outputTrimDb = v)) },
                accentColor = StudioColors.MeterGreen
            )
        }
    }
}

// endregion

// region 4. Stereo Imager & Phase Analyzer Panel

@Composable
private fun StereoImagerPanel(
    imager: StereoImagerState,
    telemetry: LiveTelemetry,
    onUpdateImager: (StereoImagerState) -> Unit
) {
    ModuleCard(
        title = "STEREO IMAGER (M/S) & PHASE ANALYZER",
        bypassed = imager.bypassed,
        onToggleBypass = { onUpdateImager(imager.copy(bypassed = !imager.bypassed)) }
    ) {
        PhaseCorrelationAndGoniometer(
            phaseCorrelation = telemetry.phaseCorrelation,
            vectorscope = telemetry.vectorscope
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically
        ) {
            RotaryKnob(
                label = "M/S WIDTH",
                value = imager.width,
                valueRange = 0f..2f,
                defaultValue = 1.0f,
                valueText = "${(imager.width * 100).toInt()}%",
                onValueChange = { v -> onUpdateImager(imager.copy(width = v)) },
                accentColor = StudioColors.SpectrumCyan
            )
            RotaryKnob(
                label = "BALANCE",
                value = imager.balance,
                valueRange = -1f..1f,
                defaultValue = 0f,
                valueText = when {
                    imager.balance < -0.02f -> "L ${(-imager.balance * 100).toInt()}"
                    imager.balance > 0.02f -> "R ${(imager.balance * 100).toInt()}"
                    else -> "CENTER"
                },
                onValueChange = { v -> onUpdateImager(imager.copy(balance = v)) }
            )
            RotaryKnob(
                label = "BASS MONO",
                value = imager.bassMonoFreqHz,
                valueRange = 40f..350f,
                defaultValue = 120f,
                valueText = "${imager.bassMonoFreqHz.toInt()} Hz",
                onValueChange = { v -> onUpdateImager(imager.copy(bassMonoFreqHz = v)) },
                accentColor = StudioColors.WarmthAmber
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text("LR4 Sub-Bass Mono Maker (keeps low end phase-tight)", fontSize = 11.sp, color = StudioColors.TextSecondary)
            Switch(
                checked = imager.bassMonoEnabled,
                onCheckedChange = { onUpdateImager(imager.copy(bassMonoEnabled = it)) }
            )
        }
    }
}

// endregion

// region 5. Audio Restoration Panel

@Composable
private fun AudioRestorerPanel(
    restorer: AudioRestorerState,
    hasNoiseProfile: Boolean,
    isCapturingLive: Boolean,
    onUpdateRestorer: (AudioRestorerState) -> Unit,
    onCaptureFromSelection: () -> Unit,
    onToggleLiveCapture: () -> Unit
) {
    ModuleCard(
        title = "AUDIO RESTORATION (STFT DENOISE / DE-HUM / DE-CLICK)",
        bypassed = restorer.bypassed,
        onToggleBypass = { onUpdateRestorer(restorer.copy(bypassed = !restorer.bypassed)) }
    ) {
        // Noise Print Capture Controls
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Button(
                onClick = onCaptureFromSelection,
                colors = ButtonDefaults.buttonColors(containerColor = StudioColors.SpectrumCyan, contentColor = StudioColors.ChassisBg),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                modifier = Modifier.weight(1f)
            ) {
                Icon(Icons.Default.GraphicEq, null, modifier = Modifier.size(15.dp))
                Spacer(Modifier.width(4.dp))
                Text("Learn From Selection", fontSize = 11.sp)
            }
            OutlinedButton(
                onClick = onToggleLiveCapture,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                modifier = Modifier.weight(1f)
            ) {
                Text(
                    if (isCapturingLive) "Stop Live Print" else "Live Noise Print",
                    fontSize = 11.sp,
                    color = if (isCapturingLive) StudioColors.RecordRed else StudioColors.TextPrimary
                )
            }
        }

        Text(
            text = if (hasNoiseProfile) "Noise Print Status: Captured & Ready for STFT Wiener Attenuation"
            else "Noise Print Status: Select a quiet room-tone section and tap 'Learn From Selection'",
            fontSize = 10.sp,
            color = if (hasNoiseProfile) StudioColors.MeterGreen else StudioColors.WarmthAmber
        )

        // Sub-module enable toggles
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            FilterChip(
                selected = restorer.denoiseEnabled,
                onClick = { onUpdateRestorer(restorer.copy(denoiseEnabled = !restorer.denoiseEnabled)) },
                label = { Text("STFT Denoise", fontSize = 10.sp) }
            )
            FilterChip(
                selected = restorer.deHumEnabled,
                onClick = { onUpdateRestorer(restorer.copy(deHumEnabled = !restorer.deHumEnabled)) },
                label = { Text("De-Hum ${restorer.humFreqHz.toInt()}Hz", fontSize = 10.sp) }
            )
            FilterChip(
                selected = restorer.rumbleFilterEnabled,
                onClick = { onUpdateRestorer(restorer.copy(rumbleFilterEnabled = !restorer.rumbleFilterEnabled)) },
                label = { Text("Rumble HPF", fontSize = 10.sp) }
            )
            FilterChip(
                selected = restorer.deClickEnabled,
                onClick = { onUpdateRestorer(restorer.copy(deClickEnabled = !restorer.deClickEnabled)) },
                label = { Text("De-Click", fontSize = 10.sp) }
            )
        }

        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
            RotaryKnob(
                label = "DENOISE",
                value = restorer.denoiseStrength,
                valueRange = 0f..1f,
                defaultValue = 0.65f,
                valueText = "${(restorer.denoiseStrength * 100).toInt()}%",
                onValueChange = { v -> onUpdateRestorer(restorer.copy(denoiseStrength = v)) }
            )
            RotaryKnob(
                label = "SENSITIVITY",
                value = restorer.denoiseSensitivity,
                valueRange = 0.5f..3.5f,
                defaultValue = 1.5f,
                valueText = "%.2fx".format(restorer.denoiseSensitivity),
                onValueChange = { v -> onUpdateRestorer(restorer.copy(denoiseSensitivity = v)) }
            )
            RotaryKnob(
                label = "RUMBLE Hz",
                value = restorer.rumbleFreqHz,
                valueRange = 20f..120f,
                defaultValue = 35f,
                valueText = "${restorer.rumbleFreqHz.toInt()} Hz",
                onValueChange = { v -> onUpdateRestorer(restorer.copy(rumbleFreqHz = v)) },
                accentColor = StudioColors.WarmthAmber
            )
            RotaryKnob(
                label = "DE-CLICK",
                value = restorer.deClickThreshold,
                valueRange = 0.05f..1f,
                defaultValue = 0.35f,
                valueText = "${(restorer.deClickThreshold * 100).toInt()}%",
                onValueChange = { v -> onUpdateRestorer(restorer.copy(deClickThreshold = v)) }
            )
        }

        // 50 Hz / 60 Hz Mains Hum Selector
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Mains Hum Fundamental:", fontSize = 11.sp, color = StudioColors.TextSecondary)
            FilterChip(
                selected = restorer.humFreqHz < 55f,
                onClick = { onUpdateRestorer(restorer.copy(humFreqHz = 50f)) },
                label = { Text("50 Hz (EU/UK)", fontSize = 10.sp) }
            )
            FilterChip(
                selected = restorer.humFreqHz >= 55f,
                onClick = { onUpdateRestorer(restorer.copy(humFreqHz = 60f)) },
                label = { Text("60 Hz (US/JP)", fontSize = 10.sp) }
            )
        }
    }
}

// endregion

// region 6. True-Peak Limiter & Master Bus Panel

@Composable
private fun TruePeakLimiterPanel(
    limiter: TruePeakLimiterState,
    masterOutputGainDb: Float,
    telemetry: LiveTelemetry,
    abBypassActive: Boolean,
    onUpdateLimiter: (TruePeakLimiterState) -> Unit,
    onUpdateMasterGain: (Float) -> Unit
) {
    ModuleCard(
        title = "4x TRUE-PEAK LOOK-AHEAD MASTERING LIMITER",
        bypassed = limiter.bypassed,
        onToggleBypass = { onUpdateLimiter(limiter.copy(bypassed = !limiter.bypassed)) }
    ) {
        LufsMeterBridge(telemetry = telemetry, abBypassActive = abBypassActive)

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically
        ) {
            GainReductionBar(
                label = "LIM GR",
                gainReductionDb = telemetry.limiterGainReductionDb
            )
            RotaryKnob(
                label = "DRIVE",
                value = limiter.inputGainDb,
                valueRange = 0f..18f,
                defaultValue = 0f,
                valueText = "+%.1f dB".format(limiter.inputGainDb),
                onValueChange = { v -> onUpdateLimiter(limiter.copy(inputGainDb = v)) },
                accentColor = StudioColors.WarmthAmber
            )
            RotaryKnob(
                label = "CEILING",
                value = limiter.ceilingDb,
                valueRange = -6f..-0.1f,
                defaultValue = -1.0f,
                valueText = "%.1f dBTP".format(limiter.ceilingDb),
                onValueChange = { v -> onUpdateLimiter(limiter.copy(ceilingDb = v)) },
                accentColor = StudioColors.MeterRed
            )
            RotaryKnob(
                label = "RELEASE",
                value = limiter.releaseMs,
                valueRange = 10f..400f,
                defaultValue = 60f,
                valueText = "%.0f ms".format(limiter.releaseMs),
                onValueChange = { v -> onUpdateLimiter(limiter.copy(releaseMs = v)) },
                logarithmic = true
            )
            RotaryKnob(
                label = "OUT TRIM",
                value = masterOutputGainDb,
                valueRange = -18f..6f,
                defaultValue = 0f,
                valueText = "%+.1f dB".format(masterOutputGainDb),
                onValueChange = onUpdateMasterGain,
                accentColor = StudioColors.MeterGreen
            )
        }
    }
}

// endregion

@Composable
private fun ModuleCard(
    title: String,
    bypassed: Boolean,
    onToggleBypass: () -> Unit,
    content: @Composable ColumnScope.() -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(StudioColors.CardSurface)
            .border(1.dp, StudioColors.PanelBorder, RoundedCornerShape(10.dp))
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = title,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                color = if (bypassed) StudioColors.TextMuted else StudioColors.SpectrumCyan
            )
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(5.dp))
                    .background(if (bypassed) StudioColors.RackSurface else StudioColors.MeterGreen.copy(alpha = 0.2f))
                    .border(1.dp, if (bypassed) StudioColors.PanelBorder else StudioColors.MeterGreen, RoundedCornerShape(5.dp))
                    .clickable(onClick = onToggleBypass)
                    .padding(horizontal = 8.dp, vertical = 3.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = if (bypassed) "BYPASSED" else "ACTIVE",
                    fontFamily = FontFamily.Monospace,
                    fontSize = 9.sp,
                    fontWeight = FontWeight.Bold,
                    color = if (bypassed) StudioColors.TextMuted else StudioColors.MeterGreen
                )
            }
        }
        content()
    }
}

private fun formatFreqShort(hz: Float): String =
    if (hz >= 1000f) "%.1fk".format(hz / 1000f) else "${hz.toInt()}Hz"
