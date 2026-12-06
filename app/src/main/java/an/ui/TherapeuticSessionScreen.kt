package an.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import an.audio.AudioComfortProfile
import an.dynamics.GroundingRescueState
import an.graphics.TherapeuticSurfaceView
import an.haptics.HapticComfortLevel
import an.protocol.SessionTimeScale
import an.protocol.TwentyBlockCurriculum
import an.session.SessionUiSnapshot
import an.session.Thera60SessionController
import kotlin.math.roundToInt

/**
 * Сверхлёгкие векторные иконки (без громоздкого и устаревшего пакета material-icons-extended).
 */
private object TheraIcons {
    val PlayArrow: ImageVector by lazy {
        ImageVector.Builder("PlayArrow", 24.dp, 24.dp, 24f, 24f).apply {
            path(fill = SolidColor(Color.White)) {
                moveTo(8f, 6f)
                lineTo(18.5f, 12f)
                lineTo(8f, 18f)
                close()
            }
        }.build()
    }

    val Pause: ImageVector by lazy {
        ImageVector.Builder("Pause", 24.dp, 24.dp, 24f, 24f).apply {
            path(fill = SolidColor(Color.White)) {
                moveTo(6.5f, 5.5f)
                lineTo(10f, 5.5f)
                lineTo(10f, 18.5f)
                lineTo(6.5f, 18.5f)
                close()
                moveTo(14f, 5.5f)
                lineTo(17.5f, 5.5f)
                lineTo(17.5f, 18.5f)
                lineTo(14f, 18.5f)
                close()
            }
        }.build()
    }

    val Close: ImageVector by lazy {
        ImageVector.Builder("Close", 24.dp, 24.dp, 24f, 24f).apply {
            path(
                stroke = SolidColor(Color.White),
                strokeLineWidth = 2.1f,
                strokeLineCap = StrokeCap.Round
            ) {
                moveTo(6f, 6f)
                lineTo(18f, 18f)
                moveTo(18f, 6f)
                lineTo(6f, 18f)
            }
        }.build()
    }

    val Tune: ImageVector by lazy {
        ImageVector.Builder("Tune", 24.dp, 24.dp, 24f, 24f).apply {
            path(
                stroke = SolidColor(Color.White),
                strokeLineWidth = 1.9f,
                strokeLineCap = StrokeCap.Round
            ) {
                moveTo(4f, 6f)
                lineTo(13f, 6f)
                moveTo(17f, 6f)
                lineTo(20f, 6f)
                moveTo(15f, 4f)
                lineTo(15f, 8f)

                moveTo(4f, 12f)
                lineTo(7f, 12f)
                moveTo(11f, 12f)
                lineTo(20f, 12f)
                moveTo(9f, 10f)
                lineTo(9f, 14f)

                moveTo(4f, 18f)
                lineTo(14f, 18f)
                moveTo(18f, 18f)
                lineTo(20f, 18f)
                moveTo(16f, 16f)
                lineTo(16f, 20f)
            }
        }.build()
    }

    val Shield: ImageVector by lazy {
        ImageVector.Builder("Shield", 24.dp, 24.dp, 24f, 24f).apply {
            path(
                stroke = SolidColor(Color.White),
                strokeLineWidth = 1.9f,
                strokeLineJoin = StrokeJoin.Round
            ) {
                moveTo(12f, 3f)
                lineTo(5f, 6f)
                lineTo(5f, 11.5f)
                curveTo(5f, 16f, 8f, 19.8f, 12f, 21f)
                curveTo(16f, 19.8f, 19f, 16f, 19f, 11.5f)
                lineTo(19f, 6f)
                close()
            }
        }.build()
    }

    val Refresh: ImageVector by lazy {
        ImageVector.Builder("Refresh", 24.dp, 24.dp, 24f, 24f).apply {
            path(
                stroke = SolidColor(Color.White),
                strokeLineWidth = 2.0f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round
            ) {
                moveTo(20f, 11f)
                arcTo(8f, 8f, 0f, isMoreThanHalf = true, isPositiveArc = false, 18.2f, 16.8f)
                moveTo(20f, 5f)
                lineTo(20f, 11f)
                lineTo(14f, 11f)
            }
        }.build()
    }
}

/**
 * Клинически выверенный Compose-экран сессии `an`:
 * - Не перегружает внимание пациента цифрами во время выхода из ДПДР/депрессии;
 * - Обеспечивает постоянный быстрый доступ к кнопке безопасного мягкого заземления;
 * - Позволяет калибровать длительность 20-блочной программы, темп дыхания, LRA-тактику, аудио
 *   и просматривать инженерную 60.000 Гц телеметрию устройства.
 */
@Composable
fun TherapeuticSessionScreen(
    controller: Thera60SessionController,
    modifier: Modifier = Modifier
) {
    val ui by controller.uiState.collectAsState()
    var showSettingsPanel by remember { mutableStateOf(false) }
    var showEngineeringTelemetry by remember { mutableStateOf(false) }
    var hudDimmed by remember { mutableStateOf(false) }

    Box(modifier = modifier.fillMaxSize().background(Color(0xFF080B10))) {
        // 1. Полноэкранная аппаратная поверхность @ 60.000 Hz
        AndroidView(
            factory = { ctx ->
                TherapeuticSurfaceView(ctx).also { view ->
                    controller.attachSurfaceView(view)
                }
            },
            modifier = Modifier.fillMaxSize()
        )

        // Невидимая зона короткого нажатия сверху для мягкого скрытия/возврата HUD
        Box(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .height(84.dp)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null
                ) { hudDimmed = !hudDimmed }
        )

        // 2. Верхний спокойный HUD
        AnimatedVisibility(
            visible = !hudDimmed || ui.isCompleted || showSettingsPanel,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.TopCenter)
                .windowInsetsPadding(WindowInsets.statusBars)
                .padding(horizontal = 16.dp, vertical = 12.dp)
        ) {
            TopCalmHeader(
                ui = ui,
                showTelemetry = showEngineeringTelemetry,
                onTogglePause = controller::togglePause,
                onOpenSettings = { showSettingsPanel = !showSettingsPanel },
                onToggleTelemetry = { showEngineeringTelemetry = !showEngineeringTelemetry }
            )
        }

        // 3. Нижняя зона: соматическая подсказка + кнопка мягкого заземления
        AnimatedVisibility(
            visible = !showSettingsPanel,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .windowInsetsPadding(WindowInsets.navigationBars)
                .padding(horizontal = 18.dp, vertical = 18.dp)
        ) {
            BottomGroundingDock(
                ui = ui,
                hudDimmed = hudDimmed,
                onToggleRescue = controller::toggleGroundingRescue,
                onRestartSession = controller::restartSession
            )
        }

        // 4. Шторка калибровки и навигации по 20 блокам
        AnimatedVisibility(
            visible = showSettingsPanel,
            enter = slideInVertically { it / 2 } + fadeIn(),
            exit = slideOutVertically { it / 2 } + fadeOut(),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .windowInsetsPadding(WindowInsets.navigationBars)
        ) {
            SessionCalibrationSheet(
                ui = ui,
                showTelemetry = showEngineeringTelemetry,
                onClose = { showSettingsPanel = false },
                onToggleTelemetry = { showEngineeringTelemetry = !showEngineeringTelemetry },
                onSelectTimeScale = controller::setTimeScale,
                onSelectHapticLevel = controller::setHapticComfortLevel,
                onSelectAudioProfile = controller::setAudioProfile,
                onChangeRespirationBpm = controller::setRespirationBpm,
                onJumpToBlock = { blockId ->
                    controller.seekToBlock(blockId)
                    showSettingsPanel = false
                },
                onRecalibrateGyro = controller::recalibratePostureBaseline,
                onRestart = {
                    controller.restartSession()
                    showSettingsPanel = false
                }
            )
        }
    }
}

@Composable
private fun TopCalmHeader(
    ui: SessionUiSnapshot,
    showTelemetry: Boolean,
    onTogglePause: () -> Unit,
    onOpenSettings: () -> Unit,
    onToggleTelemetry: () -> Unit
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Surface(
                color = Color(0x66121720),
                shape = RoundedCornerShape(20.dp),
                modifier = Modifier
                    .weight(1f)
                    .border(0.6.dp, Color(0x33D8E2EC), RoundedCornerShape(20.dp))
                    .clickable { onToggleTelemetry() }
            ) {
                Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 9.dp)) {
                    Text(
                        text = ui.blockTitleRu,
                        color = Color(0xFFE6ECF2),
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1
                    )
                    Spacer(Modifier.height(4.dp))
                    LinearProgressIndicator(
                        progress = { ui.sessionProgress },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(3.dp)
                            .clip(RoundedCornerShape(2.dp)),
                        color = Color(0xFFE0B482),
                        trackColor = Color(0x28FFFFFF)
                    )
                }
            }

            Spacer(Modifier.width(10.dp))

            IconButton(
                onClick = onTogglePause,
                modifier = Modifier
                    .size(42.dp)
                    .clip(CircleShape)
                    .background(Color(0x66121720))
                    .border(0.6.dp, Color(0x33D8E2EC), CircleShape)
            ) {
                Icon(
                    imageVector = if (ui.isPaused) TheraIcons.PlayArrow else TheraIcons.Pause,
                    contentDescription = "Пауза / Продолжить",
                    tint = Color(0xFFE6ECF2)
                )
            }

            Spacer(Modifier.width(8.dp))

            IconButton(
                onClick = onOpenSettings,
                modifier = Modifier
                    .size(42.dp)
                    .clip(CircleShape)
                    .background(Color(0x66121720))
                    .border(0.6.dp, Color(0x33D8E2EC), CircleShape)
            ) {
                Icon(
                    imageVector = TheraIcons.Tune,
                    contentDescription = "Настройки сессии",
                    tint = Color(0xFFE6ECF2)
                )
            }
        }

        AnimatedVisibility(visible = showTelemetry) {
            Surface(
                color = Color(0x880B0F16),
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .padding(top = 8.dp)
                    .fillMaxWidth()
                    .border(0.5.dp, Color(0x3393C5FD), RoundedCornerShape(14.dp))
            ) {
                val veilPct = (ui.veilDensity * 100f).roundToInt()
                Text(
                    text = "Lock: ${ui.displayLockStatus.name} | " +
                        "${"%.1f".format(ui.measuredFps)} Hz (avg ${"%.2f".format(ui.avgJitterMs)} / max ${"%.2f".format(ui.maxJitterMs)} ms) | " +
                        "Thermal: ${ui.thermalTier.name}\n" +
                        "Block ${ui.activeBlockId}/20 | D=${"%.2f".format(ui.fractalDimensionD)} | " +
                        "Sun=${"%.1f".format(ui.sunElevationDeg)}° | Veil=$veilPct% | " +
                        "Clamps=${ui.safetyClampedCount} | LRA=${if (ui.supportsLraPrimitives) "HW" else "Wave"} | " +
                        "${ui.formattedElapsed}/${ui.formattedTotal}",
                    color = Color(0xFFBFD7ED),
                    fontSize = 11.sp,
                    lineHeight = 15.sp,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                )
            }
        }
    }
}

@Composable
private fun BottomGroundingDock(
    ui: SessionUiSnapshot,
    hudDimmed: Boolean,
    onToggleRescue: () -> Unit,
    onRestartSession: () -> Unit
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        if (ui.isCompleted) {
            Surface(
                color = Color(0xCC131922),
                shape = RoundedCornerShape(24.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .border(0.8.dp, Color(0x55E0B482), RoundedCornerShape(24.dp))
            ) {
                Column(
                    modifier = Modifier.padding(20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        text = "Все 20 ступеней завершены",
                        color = Color(0xFFF3ECE4),
                        fontSize = 17.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = "Посмотри на комнату вокруг себя: назови про себя 3 физических предмета, " +
                            "почувствуй температуру воздуха кожей и вес тела на опоре. Ты здесь.",
                        color = Color(0xFFCFD8E3),
                        fontSize = 14.sp,
                        lineHeight = 20.sp,
                        textAlign = TextAlign.Center
                    )
                    Spacer(Modifier.height(14.dp))
                    Button(
                        onClick = onRestartSession,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = Color(0xFFE0B482),
                            contentColor = Color(0xFF14181F)
                        ),
                        shape = RoundedCornerShape(16.dp)
                    ) {
                        Icon(TheraIcons.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Пройти мягко ещё раз", fontWeight = FontWeight.Medium)
                    }
                }
            }
            return
        }

        AnimatedVisibility(visible = !hudDimmed, enter = fadeIn(), exit = fadeOut()) {
            Surface(
                color = Color(0x66121720),
                shape = RoundedCornerShape(20.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .border(0.6.dp, Color(0x28FFFFFF), RoundedCornerShape(20.dp))
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    if (ui.showBreathCue) {
                        val phaseWord = if (ui.breathIsInhale) "Мягкий вдох (4с)" else "Свободный выдох (6с)"
                        Text(
                            text = phaseWord,
                            color = Color(0xFFE8C69D),
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        Spacer(Modifier.height(4.dp))
                    }
                    val promptText = if (ui.rescueState != GroundingRescueState.INACTIVE) {
                        "Безопасное заземление: двигаться и следить глазами не нужно. Просто дыши со светом и слушай прибой."
                    } else {
                        ui.somaticPromptRu
                    }
                    Text(
                        text = promptText,
                        color = Color(0xFFE3EAF2),
                        fontSize = 13.5.sp,
                        lineHeight = 19.sp,
                        textAlign = TextAlign.Center
                    )
                }
            }
        }

        Spacer(Modifier.height(10.dp))

        val rescueActive = ui.rescueState != GroundingRescueState.INACTIVE
        Surface(
            color = if (rescueActive) Color(0xAA29433B) else Color(0x7A18202B),
            shape = RoundedCornerShape(24.dp),
            modifier = Modifier
                .border(
                    width = 0.8.dp,
                    color = if (rescueActive) Color(0xFF7FD1AE) else Color(0x44E0B482),
                    shape = RoundedCornerShape(24.dp)
                )
                .clip(RoundedCornerShape(24.dp))
                .clickable { onToggleRescue() }
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 18.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = TheraIcons.Shield,
                    contentDescription = null,
                    tint = if (rescueActive) Color(0xFF9DE8C7) else Color(0xFFE0B482),
                    modifier = Modifier.size(18.dp)
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = if (rescueActive) {
                        "Мягко вернуться к программе"
                    } else {
                        "Мне не по себе · Заземли меня"
                    },
                    color = Color(0xFFF0F4F8),
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium
                )
            }
        }
    }
}

@Composable
private fun SessionCalibrationSheet(
    ui: SessionUiSnapshot,
    showTelemetry: Boolean,
    onClose: () -> Unit,
    onToggleTelemetry: () -> Unit,
    onSelectTimeScale: (SessionTimeScale) -> Unit,
    onSelectHapticLevel: (HapticComfortLevel) -> Unit,
    onSelectAudioProfile: (AudioComfortProfile) -> Unit,
    onChangeRespirationBpm: (Float) -> Unit,
    onJumpToBlock: (Int) -> Unit,
    onRecalibrateGyro: () -> Unit,
    onRestart: () -> Unit
) {
    Surface(
        color = Color(0xF011161F),
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        modifier = Modifier
            .fillMaxWidth()
            .border(0.8.dp, Color(0x33FFFFFF), RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp))
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 540.dp)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 18.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Калибровка сессии · ${ui.macroPhase.titleRu}",
                    color = Color(0xFFF1F5F9),
                    fontSize = 15.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f)
                )
                IconButton(onClick = onClose) {
                    Icon(TheraIcons.Close, contentDescription = "Закрыть", tint = Color(0xFFCBD5E1))
                }
            }

            SectionTitle("Длительность 20-блочной программы")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SessionTimeScale.entries.forEach { scale ->
                    FilterChip(
                        selected = ui.timeScale == scale,
                        onClick = { onSelectTimeScale(scale) },
                        label = { Text(scale.labelRu, fontSize = 12.sp) },
                        colors = darkChipColors()
                    )
                }
            }

            Spacer(Modifier.height(12.dp))
            SectionTitle("Темп резонансного дыхания: ${"%.1f".format(ui.respirationBpm)} вд/мин (0.1 Гц = 6.0)")
            Slider(
                value = ui.respirationBpm,
                onValueChange = onChangeRespirationBpm,
                valueRange = 4.8f..6.8f,
                colors = SliderDefaults.colors(
                    thumbColor = Color(0xFFE0B482),
                    activeTrackColor = Color(0xFFE0B482),
                    inactiveTrackColor = Color(0x33FFFFFF)
                )
            )

            Spacer(Modifier.height(10.dp))
            SectionTitle("Тактильный отклик LRA (S23 Ultra)")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                HapticComfortLevel.entries.forEach { level ->
                    FilterChip(
                        selected = ui.hapticLevel == level,
                        onClick = { onSelectHapticLevel(level) },
                        label = { Text(level.labelRu, fontSize = 12.sp) },
                        colors = darkChipColors()
                    )
                }
            }

            Spacer(Modifier.height(10.dp))
            SectionTitle("Аудиосопровождение 1/f + ЭМДР")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AudioComfortProfile.entries.forEach { audio ->
                    FilterChip(
                        selected = ui.audioProfile == audio,
                        onClick = { onSelectAudioProfile(audio) },
                        label = { Text(audio.labelRu, fontSize = 12.sp) },
                        colors = darkChipColors()
                    )
                }
            }

            Spacer(Modifier.height(14.dp))
            SectionTitle("Быстрый переход к любому из 20 блоков")
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                TwentyBlockCurriculum.blocks.forEach { block ->
                    val active = block.blockId == ui.activeBlockId
                    FilterChip(
                        selected = active,
                        onClick = { onJumpToBlock(block.blockId) },
                        label = {
                            Text(
                                text = "%02d".format(block.blockId),
                                fontSize = 12.sp,
                                fontWeight = if (active) FontWeight.Bold else FontWeight.Normal
                            )
                        },
                        colors = darkChipColors()
                    )
                }
            }

            Spacer(Modifier.height(16.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = showTelemetry,
                    onClick = onToggleTelemetry,
                    label = { Text("Телеметрия 60 Гц", fontSize = 12.sp) },
                    colors = darkChipColors()
                )
                FilterChip(
                    selected = false,
                    onClick = onRecalibrateGyro,
                    label = { Text("Обнулить позу (лёжа/сидя)", fontSize = 12.sp) },
                    colors = darkChipColors()
                )
                FilterChip(
                    selected = false,
                    onClick = onRestart,
                    label = { Text("Сначала", fontSize = 12.sp) },
                    colors = darkChipColors()
                )
            }
            Spacer(Modifier.height(18.dp))
        }
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        text = text,
        color = Color(0xFFAAB8C7),
        fontSize = 12.5.sp,
        fontWeight = FontWeight.Medium,
        modifier = Modifier.padding(bottom = 6.dp)
    )
}

@Composable
private fun darkChipColors() = FilterChipDefaults.filterChipColors(
    containerColor = Color(0xFF1A222E),
    labelColor = Color(0xFFD5DFEA),
    selectedContainerColor = Color(0xFF3A3127),
    selectedLabelColor = Color(0xFFF7DEC0)
)