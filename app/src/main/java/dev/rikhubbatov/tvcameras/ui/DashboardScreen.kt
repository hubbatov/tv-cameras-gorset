package dev.rikhubbatov.tvcameras.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.media3.ui.AspectRatioFrameLayout
import dev.rikhubbatov.tvcameras.R
import dev.rikhubbatov.tvcameras.data.AppSettings
import dev.rikhubbatov.tvcameras.data.CameraRepository
import dev.rikhubbatov.tvcameras.data.PortalClient
import dev.rikhubbatov.tvcameras.data.PortalConfig
import dev.rikhubbatov.tvcameras.data.SavedCamera
import dev.rikhubbatov.tvcameras.data.SettingsStore
import dev.rikhubbatov.tvcameras.data.SnapshotFetcher
import dev.rikhubbatov.tvcameras.player.CameraPlayer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.min
import kotlin.math.sqrt

/** Как часто обновляются снимки в сетке. */
private const val SNAPSHOT_INTERVAL_MS = 5_000L

/** Пауза перед созданием плеера: даём освободиться аппаратному декодеру. */
private const val PLAYER_START_DELAY_MS = 1_200L

/**
 * Минимальный размер плитки, при котором ещё видно, что на кадре.
 * Если он не влезает по высоте — включаем прокрутку.
 */
private val MIN_TILE_WIDTH = 140.dp
private val MIN_TILE_HEIGHT = 96.dp

private data class CameraUi(
    val id: String,
    val name: String,
    /** Подпись, заданная пользователем; если null — короткое имя с портала. */
    val title: String? = null,
    val streamUrl: String? = null,
    val frame: ImageBitmap? = null,
    val frameError: String? = null,
) {
    /** Что показываем на плитке. */
    fun label(objectName: String): String = title ?: cameraShortName(name, objectName)
}

private data class GridLayout(
    val columns: Int,
    val tileWidth: Dp,
    val tileHeight: Dp,
    val fits: Boolean,
)

@Composable
fun DashboardScreen() {
    val context = LocalContext.current

    var cameras by remember { mutableStateOf<List<CameraUi>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var fatalError by remember { mutableStateOf<String?>(null) }
    var objectName by remember { mutableStateOf("") }
    var configuredObjectId by remember { mutableStateOf("") }
    var portal by remember { mutableStateOf<PortalClient?>(null) }
    var snapshotsEnabled by remember { mutableStateOf(false) }
    var fullscreenId by remember { mutableStateOf<String?>(null) }
    var settingsOpen by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        val config = PortalConfig.load(context)
        if (config == null) {
            // Запасной режим: статический список потоков без снимков.
            cameras =
                CameraRepository.load(context).map {
                    CameraUi(id = it.id, name = it.name, streamUrl = it.url.ifBlank { null })
                }
            loading = false
            return@LaunchedEffect
        }

        objectName = config.objectName
        configuredObjectId = config.objectId.toString()
        val client = PortalClient(config)
        portal = client
        snapshotsEnabled = true

        // Пользователь уже настроил объект и камеры — берём их из настроек.
        val saved = SettingsStore.load(context)
        if (saved != null) {
            objectName = saved.objectName.ifBlank { config.objectName }
            configuredObjectId = saved.objectId.ifBlank { config.objectId.toString() }
            cameras = saved.cameras.map { CameraUi(id = it.id, name = it.name, title = it.title) }
            loading = false
            return@LaunchedEffect
        }

        try {
            val remote = client.loadCameras()
            cameras = remote.map { CameraUi(id = it.id, name = it.name) }
        } catch (e: Exception) {
            fatalError = e.message ?: "Не удалось подключиться к порталу"
        } finally {
            loading = false
        }
    }

    // Снимки кадров: по одному JPEG на камеру каждые несколько секунд.
    val lifecycleOwner = LocalLifecycleOwner.current
    val portalRef = rememberUpdatedState(portal)
    val camerasRef = rememberUpdatedState(cameras)
    val fullscreenRef = rememberUpdatedState(fullscreenId)
    val settingsRef = rememberUpdatedState(settingsOpen)
    val cameraIds = cameras.map { it.id }

    LaunchedEffect(cameraIds, snapshotsEnabled) {
        if (!snapshotsEnabled || cameraIds.isEmpty()) return@LaunchedEffect
        // Снимки нужны только когда экран виден. При паузе/стопе цикл
        // останавливается: иначе приложение продолжает тянуть JPEG в фоне,
        // нагружая CPU и трафик, хотя пользователь ушёл с дашборда.
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (isActive) {
                val client = portalRef.value
                if (client == null) {
                    delay(2_000)
                    continue
                }
                // В фуллскрине и настройках снимки не нужны: не занимаем канал.
                if (fullscreenRef.value != null || settingsRef.value) {
                    delay(1_000)
                    continue
                }

                val frames =
                    coroutineScope {
                        camerasRef.value
                            .map { camera ->
                                async(Dispatchers.IO) { camera.id to loadFrame(client, camera.id) }
                            }.awaitAll()
                    }.toMap()

                cameras =
                    cameras.map { camera ->
                        val frame = frames[camera.id]
                        if (frame != null) {
                            camera.copy(frame = frame, frameError = null)
                        } else {
                            camera.copy(frameError = "Нет снимка")
                        }
                    }
                delay(SNAPSHOT_INTERVAL_MS)
            }
        }
    }

    if (settingsOpen) {
        val client = portal
        if (client != null) {
            SettingsScreen(
                client = client,
                currentObjectId = configuredObjectId,
                currentSelection = cameras.map { SavedCamera(it.id, it.name, it.title) },
                onClose = { settingsOpen = false },
                onSave = { target, selection ->
                    SettingsStore.save(
                        context,
                        AppSettings(
                            objectId = target.id,
                            objectName = target.name,
                            cameras = selection,
                        ),
                    )
                    configuredObjectId = target.id
                    objectName = target.name
                    cameras = selection.map { CameraUi(id = it.id, name = it.name, title = it.title) }
                    fullscreenId = null
                    settingsOpen = false
                },
            )
            return
        }
    }

    val fullscreenCamera = cameras.firstOrNull { it.id == fullscreenId }
    if (fullscreenCamera != null) {
        FullscreenCamera(
            camera = fullscreenCamera,
            client = portal,
            onClose = { fullscreenId = null },
        )
        return
    }

    Box(
        modifier =
            Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background),
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(horizontal = 28.dp, vertical = 16.dp),
        ) {
            Header(
                cameraCount = cameras.size,
                objectName = objectName,
                showSettings = portal != null,
                onOpenSettings = { settingsOpen = true },
            )
            Spacer(Modifier.height(12.dp))

            when {
                loading -> {
                    Box(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .weight(1f),
                        contentAlignment = Alignment.Center,
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
                            Spacer(Modifier.height(16.dp))
                            Text(
                                text = "Подключаемся к порталу…",
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                style = MaterialTheme.typography.bodyLarge,
                            )
                        }
                    }
                }

                fatalError != null -> {
                    ErrorState(
                        message = fatalError!!,
                        modifier = Modifier.weight(1f),
                    )
                }

                cameras.isEmpty() -> {
                    EmptyState(modifier = Modifier.weight(1f))
                }

                else -> {
                    CameraGrid(
                        cameras = cameras,
                        objectName = objectName,
                        snapshotsEnabled = snapshotsEnabled,
                        onOpen = { fullscreenId = it },
                    )
                }
            }
        }
    }
}

private suspend fun loadFrame(
    client: PortalClient,
    cameraId: String,
): ImageBitmap? {
    repeat(2) { attempt ->
        val url =
            runCatching {
                client.snapshotUrl(cameraId, forceRefresh = attempt > 0)
            }.getOrNull() ?: return null
        val bitmap = SnapshotFetcher.fetchJpeg(url, targetWidth = 640)
        if (bitmap != null) return bitmap.asImageBitmap()
    }
    return null
}

/**
 * Подбирает раскладку сетки.
 *
 * Правило: чем больше камер, тем больше колонок, максимум 4.
 * Пока все плитки влезают по высоте — растягиваем их на весь экран
 * (плитки могут быть не 16:9). Если не влезают — оставляем прокрутку,
 * а плитки рисуем в пропорции 16:9.
 */
private fun chooseGridLayout(
    count: Int,
    availableWidth: Dp,
    availableHeight: Dp,
    gap: Dp,
): GridLayout {
    if (count <= 0) {
        return GridLayout(columns = 1, tileWidth = availableWidth, tileHeight = availableHeight, fits = true)
    }

    // 1 → 1, 2–4 → 2, 5–9 → 3, 10+ → 4.
    val columns = ceil(sqrt(count.toDouble())).toInt().coerceIn(1, 4).coerceAtMost(count)
    val rows = (count + columns - 1) / columns

    val tileWidth = (availableWidth - gap * (columns - 1)) / columns
    val tileHeight = (availableHeight - gap * (rows - 1)) / rows
    val fits = tileWidth >= MIN_TILE_WIDTH && tileHeight >= MIN_TILE_HEIGHT

    return GridLayout(
        columns = columns,
        tileWidth = tileWidth,
        tileHeight = tileHeight,
        fits = fits,
    )
}

@Composable
private fun Header(
    cameraCount: Int,
    objectName: String,
    showSettings: Boolean,
    onOpenSettings: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column {
            Text(
                text = "Камеры",
                style = MaterialTheme.typography.headlineMedium,
                color = MaterialTheme.colorScheme.onBackground,
            )
            val subtitle =
                buildString {
                    if (objectName.isNotBlank()) append(objectName)
                    if (cameraCount > 0) {
                        if (isNotEmpty()) append(" · ")
                        append("$cameraCount камер")
                    }
                }
            if (subtitle.isNotBlank()) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Spacer(Modifier.weight(1f))

        Clock()
        if (showSettings) {
            Spacer(Modifier.width(20.dp))
            IconPill(
                iconRes = R.drawable.ic_settings,
                contentDescription = "Настройки",
                onClick = onOpenSettings,
            )
        }
    }
}

@Composable
private fun Clock() {
    var now by remember { mutableStateOf(System.currentTimeMillis()) }
    val lifecycleOwner = LocalLifecycleOwner.current
    LaunchedEffect(Unit) {
        // Часы тикают только пока экран виден: тиканье в фоне будит
        // main-поток каждую секунду без всякой пользы.
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                delay(1_000)
                now = System.currentTimeMillis()
            }
        }
    }
    val timeFormat = remember { SimpleDateFormat("HH:mm", Locale.getDefault()) }
    val dateFormat = remember { SimpleDateFormat("d MMMM, EEEE", Locale("ru", "RU")) }
    val date = Date(now)

    Column(horizontalAlignment = Alignment.End) {
        Text(
            text = timeFormat.format(date),
            style = MaterialTheme.typography.headlineMedium,
            color = MaterialTheme.colorScheme.onBackground,
        )
        Text(
            text = dateFormat.format(date),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun CameraGrid(
    cameras: List<CameraUi>,
    objectName: String,
    snapshotsEnabled: Boolean,
    onOpen: (String) -> Unit,
) {
    val firstFocus = remember { FocusRequester() }
    val cameraIds = cameras.map { it.id }

    LaunchedEffect(cameraIds) {
        if (cameras.isNotEmpty()) {
            delay(300)
            runCatching { firstFocus.requestFocus() }
        }
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val gap = 16.dp
        val layout =
            chooseGridLayout(
                count = cameras.size,
                availableWidth = maxWidth,
                availableHeight = maxHeight,
                gap = gap,
            )

        if (layout.fits) {
            val rows = cameras.chunked(layout.columns)
            Column(
                modifier = Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(gap),
            ) {
                rows.forEachIndexed { rowIndex, row ->
                    Row(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .weight(1f),
                        horizontalArrangement = Arrangement.spacedBy(gap),
                    ) {
                        row.forEachIndexed { columnIndex, camera ->
                            val index = rowIndex * layout.columns + columnIndex
                            CameraTile(
                                camera = camera,
                                label = camera.label(objectName),
                                snapshotsEnabled = snapshotsEnabled,
                                modifier =
                                    Modifier
                                        .weight(1f)
                                        .fillMaxHeight()
                                        .then(
                                            if (index == 0) {
                                                Modifier.focusRequester(firstFocus)
                                            } else {
                                                Modifier
                                            },
                                        ),
                                onClick = { onOpen(camera.id) },
                            )
                        }
                        // Неполный последний ряд: держим ширину плиток такой же,
                        // как в остальных рядах.
                        repeat(layout.columns - row.size) {
                            Spacer(Modifier.weight(1f))
                        }
                    }
                }
            }
        } else {
            // Камер слишком много — только в этом случае разрешаем прокрутку.
            LazyVerticalGrid(
                columns = GridCells.Fixed(layout.columns),
                modifier = Modifier.fillMaxSize(),
                horizontalArrangement = Arrangement.spacedBy(gap),
                verticalArrangement = Arrangement.spacedBy(gap),
                contentPadding = PaddingValues(bottom = 16.dp),
            ) {
                itemsIndexed(cameras, key = { _, camera -> camera.id }) { index, camera ->
                    CameraTile(
                        camera = camera,
                        label = camera.label(objectName),
                        snapshotsEnabled = snapshotsEnabled,
                        modifier =
                            Modifier.aspectRatio(16f / 9f + 0.12f).then(
                                if (index == 0) Modifier.focusRequester(firstFocus) else Modifier,
                            ),
                        onClick = { onOpen(camera.id) },
                    )
                }
            }
        }
    }
}

@Composable
private fun CameraTile(
    camera: CameraUi,
    label: String,
    snapshotsEnabled: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(
        targetValue = if (focused) 1.03f else 1f,
        label = "tileScale",
    )
    val shape = RoundedCornerShape(14.dp)
    val frame = camera.frame

    Column(
        modifier =
            modifier
                .scale(scale)
                .clip(shape)
                .background(
                    if (focused) {
                        MaterialTheme.colorScheme.surfaceVariant
                    } else {
                        MaterialTheme.colorScheme.surface
                    },
                ).border(
                    width = if (focused) 3.dp else 1.dp,
                    color = if (focused) MaterialTheme.colorScheme.primary else Color(0xFF2A2A34),
                    shape = shape,
                ).onFocusChanged { focused = it.isFocused }
                .clickable(onClick = onClick)
                .padding(6.dp),
    ) {
        Box(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color.Black),
        ) {
            when {
                frame != null -> {
                    Image(
                        bitmap = frame,
                        contentDescription = camera.name,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                }

                !snapshotsEnabled && camera.streamUrl != null -> {
                    TileMessage("")
                }

                else -> {
                    TileMessage(camera.frameError ?: "Получаем снимок…")
                }
            }
        }

        Spacer(Modifier.height(6.dp))

        Row(
            modifier = Modifier.height(22.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier =
                    Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(
                            if (frame != null) Color(0xFF35C759) else Color(0xFF8A8A96),
                        ),
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun FullscreenCamera(
    camera: CameraUi,
    client: PortalClient?,
    onClose: () -> Unit,
) {
    BackHandler(onBack = onClose)

    var url by remember(camera.id) { mutableStateOf(camera.streamUrl) }
    var error by remember(camera.id) { mutableStateOf<String?>(null) }
    var attempt by remember(camera.id) { mutableIntStateOf(0) }

    LaunchedEffect(camera.id, attempt) {
        // Ссылка от снимков (/jh/) видеопоток уже не открывает,
        // поэтому для фуллскрина всегда запрашиваем свежий токен.
        if (attempt == 0 && url != null) return@LaunchedEffect
        val backoff =
            when (attempt) {
                0 -> 0L
                1 -> 2_000L
                2 -> 5_000L
                else -> 10_000L
            }
        if (backoff > 0) delay(backoff)
        val fetched =
            client
                ?.let { runCatching { it.streamUrl(camera.id, forceRefresh = true) }.getOrNull() }
        if (fetched != null) {
            url = fetched
            error = null
        } else {
            error = "Не удалось получить ссылку на поток"
        }
    }

    val currentUrl = url
    Box(
        modifier =
            Modifier
                .fillMaxSize()
                .background(Color.Black),
    ) {
        if (currentUrl != null) {
            CameraPlayer(
                url = currentUrl,
                modifier = Modifier.fillMaxSize(),
                muted = false,
                startDelayMs = PLAYER_START_DELAY_MS,
                resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT,
                onError = { attempt += 1 },
            )
        } else {
            Column(
                modifier =
                    Modifier
                        .fillMaxSize()
                        .padding(32.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.height(16.dp))
                Text(
                    text = error ?: "Подключаемся к камере…",
                    color = Color(0xFFCCCCCC),
                    style = MaterialTheme.typography.bodyLarge,
                    textAlign = TextAlign.Center,
                )
            }
        }

        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .align(Alignment.TopCenter)
                    .background(
                        Brush.verticalGradient(
                            listOf(Color(0xCC000000), Color(0x00000000)),
                        ),
                    ).padding(horizontal = 32.dp, vertical = 24.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = camera.name,
                style = MaterialTheme.typography.headlineSmall,
                color = Color.White,
            )
            Spacer(Modifier.weight(1f))
        }
    }
}

@Composable
private fun TileMessage(text: String) {
    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall,
            color = Color(0xFF9A9AAA),
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(12.dp),
        )
    }
}

@Composable
private fun ErrorState(
    message: String,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier.fillMaxWidth(),
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                text = "Нет связи с порталом",
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onBackground,
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text = message,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.widthIn(max = 700.dp),
            )
            Spacer(Modifier.height(12.dp))
            Text(
                text = "Проверьте доступ к forpost.gorcom.ru и данные в portal.json",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun EmptyState(modifier: Modifier = Modifier) {
    Box(
        modifier = modifier.fillMaxWidth(),
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                text = "Камеры не настроены",
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onBackground,
            )
            Spacer(Modifier.height(8.dp))
            Text(
                text = "Укажите данные портала в portal.json или список потоков в cameras.json",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
    }
}
