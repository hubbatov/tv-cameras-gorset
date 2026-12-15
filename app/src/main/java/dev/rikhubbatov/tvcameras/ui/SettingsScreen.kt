package dev.rikhubbatov.tvcameras.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.rikhubbatov.tvcameras.data.PortalClient
import dev.rikhubbatov.tvcameras.data.PortalObject
import dev.rikhubbatov.tvcameras.data.RemoteCamera
import dev.rikhubbatov.tvcameras.data.SavedCamera
import dev.rikhubbatov.tvcameras.data.SnapshotFetcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import androidx.compose.foundation.lazy.grid.itemsIndexed as gridItems

private enum class SettingsStep { Objects, Cameras }

/** Ширина миниатюры в пикселях: плитка в настройках мелкая, больше не нужно. */
private const val THUMB_WIDTH_PX = 360

/** Сколько миниатюр держим в памяти, остальные вытесняются. */
private const val MAX_THUMBS = 64

/**
 * Экран настроек: выбор объекта и камер для главного экрана.
 *
 * Камеры показываются плитками со снимками — так видно, что за камера,
 * а не только её название. Навигация пультом: OK — выбрать объект /
 * отметить камеру, «Назад» — вернуться к списку объектов, ещё раз — закрыть.
 */
@Composable
fun SettingsScreen(
    client: PortalClient,
    currentObjectId: String,
    currentSelection: List<SavedCamera>,
    onClose: () -> Unit,
    onSave: (PortalObject, List<SavedCamera>) -> Unit,
) {
    val scope = rememberCoroutineScope()

    var step by remember { mutableStateOf(SettingsStep.Objects) }
    var objects by remember { mutableStateOf<List<PortalObject>>(emptyList()) }
    var objectsLoading by remember { mutableStateOf(true) }
    var objectsError by remember { mutableStateOf<String?>(null) }

    var selectedObject by remember { mutableStateOf<PortalObject?>(null) }
    var cameras by remember { mutableStateOf<List<RemoteCamera>>(emptyList()) }
    var camerasLoading by remember { mutableStateOf(false) }
    var camerasError by remember { mutableStateOf<String?>(null) }

    // Порядок в списке — порядок плиток на главном экране.
    var selection by remember { mutableStateOf(currentSelection) }

    // Подписи, заданные вручную: id камеры → название. Живут отдельно от
    // выбора, чтобы можно было переименовать камеру до её выбора.
    var titles by remember {
        mutableStateOf(
            currentSelection.mapNotNull { camera -> camera.title?.let { camera.id to it } }.toMap(),
        )
    }
    var renaming by remember { mutableStateOf<RemoteCamera?>(null) }

    // Снимки для плиток. Грузим только видимые: сетка ленивая.
    val thumbs = remember { mutableStateMapOf<String, ImageBitmap>() }
    val thumbsLoading = remember { mutableStateMapOf<String, Boolean>() }
    val thumbsFailed = remember { mutableStateMapOf<String, Boolean>() }
    // Шлюз камер не любит много параллельных подключений — не больше трёх.
    val thumbSemaphore = remember { Semaphore(3) }

    fun requestThumb(camera: RemoteCamera) {
        if (thumbs.containsKey(camera.id) || thumbsLoading[camera.id] == true) return
        thumbsLoading[camera.id] = true
        scope.launch {
            try {
                thumbSemaphore.withPermit {
                    repeat(2) { attempt ->
                        val url =
                            runCatching {
                                client.snapshotUrl(camera.id, forceRefresh = attempt > 0)
                            }.getOrNull()
                        val bitmap = url?.let { SnapshotFetcher.fetchJpeg(it, THUMB_WIDTH_PX) }
                        if (bitmap != null) {
                            if (thumbs.size >= MAX_THUMBS) {
                                thumbs.keys.firstOrNull()?.let { thumbs.remove(it) }
                                thumbsFailed.remove(camera.id)
                            }
                            thumbs[camera.id] = bitmap.asImageBitmap()
                            thumbsFailed[camera.id] = false
                            return@launch
                        }
                        if (attempt == 0) delay(1_500)
                    }
                    thumbsFailed[camera.id] = true
                }
            } finally {
                thumbsLoading[camera.id] = false
            }
        }
    }

    fun loadObjects() {
        objectsLoading = true
        objectsError = null
        scope.launch {
            try {
                // Текущий объект — первым в списке: до него не нужно листать 200 адресов.
                objects = client.loadObjects().sortedByDescending { it.id == currentObjectId }
            } catch (e: Exception) {
                objectsError = e.message ?: "Не удалось загрузить список объектов"
            } finally {
                objectsLoading = false
            }
        }
    }

    fun loadCameras(target: PortalObject) {
        selectedObject = target
        step = SettingsStep.Cameras
        camerasLoading = true
        camerasError = null
        cameras = emptyList()
        thumbs.clear()
        thumbsLoading.clear()
        thumbsFailed.clear()
        // При смене объекта старый выбор камер к нему уже не относится.
        if (target.id != currentObjectId) {
            selection = emptyList()
            titles = emptyMap()
        }
        scope.launch {
            try {
                cameras = client.loadObjectCameras(target.id)
            } catch (e: Exception) {
                camerasError = e.message ?: "Не удалось загрузить камеры объекта"
            } finally {
                camerasLoading = false
            }
        }
    }

    fun toggle(camera: RemoteCamera) {
        selection =
            if (selection.any { it.id == camera.id }) {
                selection.filterNot { it.id == camera.id }
            } else {
                selection + SavedCamera(id = camera.id, name = camera.name, title = titles[camera.id])
            }
    }

    LaunchedEffect(Unit) { loadObjects() }

    BackHandler {
        if (step == SettingsStep.Cameras) step = SettingsStep.Objects else onClose()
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
                    .padding(horizontal = 32.dp, vertical = 20.dp),
        ) {
            SettingsHeader(
                step = step,
                objectName = selectedObject?.name,
                selectionCount = selection.size,
                onClear = { selection = emptyList() },
                onBack = {
                    if (step == SettingsStep.Cameras) step = SettingsStep.Objects else onClose()
                },
                onSave = { selectedObject?.let { onSave(it, selection) } },
            )
            Spacer(Modifier.height(16.dp))

            when (step) {
                SettingsStep.Objects -> {
                    ObjectsStep(
                        objects = objects,
                        loading = objectsLoading,
                        error = objectsError,
                        currentObjectId = currentObjectId,
                        onRetry = ::loadObjects,
                        onPick = { loadCameras(it) },
                    )
                }

                SettingsStep.Cameras -> {
                    CamerasStep(
                        cameras = cameras,
                        objectName = selectedObject?.name.orEmpty(),
                        loading = camerasLoading,
                        error = camerasError,
                        selection = selection,
                        titles = titles,
                        thumbs = thumbs,
                        thumbsFailed = thumbsFailed,
                        onRetry = { selectedObject?.let { loadCameras(it) } },
                        onToggle = ::toggle,
                        onNeedThumb = ::requestThumb,
                        onRename = { renaming = it },
                    )
                }
            }
        }

        // Долгое нажатие по плитке — смена подписи.
        val renameTarget = renaming
        if (renameTarget != null) {
            // Фон не закрывает диалог по OK: долгое нажатие на плитке
            // отпускается уже поверх диалога и мгновенно его закрывало.
            Box(
                modifier =
                    Modifier
                        .fillMaxSize()
                        .background(Color(0xCC000000)),
                contentAlignment = Alignment.Center,
            ) {
                RenameDialog(
                    initial =
                        titles[renameTarget.id]
                            ?: cameraShortName(renameTarget.name, selectedObject?.name.orEmpty()),
                    cameraName = renameTarget.name,
                    onDismiss = { renaming = null },
                    onConfirm = { newTitle ->
                        titles =
                            if (newTitle.isBlank()) {
                                titles - renameTarget.id
                            } else {
                                titles + (renameTarget.id to newTitle)
                            }
                        selection =
                            selection.map { camera ->
                                if (camera.id == renameTarget.id) {
                                    camera.copy(title = newTitle.takeIf { it.isNotBlank() })
                                } else {
                                    camera
                                }
                            }
                        renaming = null
                    },
                )
            }
        }
    }
}

@Composable
private fun SettingsHeader(
    step: SettingsStep,
    objectName: String?,
    selectionCount: Int,
    onClear: () -> Unit,
    onBack: () -> Unit,
    onSave: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column {
            Text(
                text = "Настройки",
                style = MaterialTheme.typography.headlineMedium,
                color = MaterialTheme.colorScheme.onBackground,
            )
            Text(
                text =
                    when {
                        step == SettingsStep.Objects -> "Выберите объект"
                        objectName != null -> "$objectName · выбрано $selectionCount"
                        else -> "Выбор камер"
                    },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.weight(1f))

        if (step == SettingsStep.Cameras) {
            FocusPill(
                text = "Очистить",
                enabled = selectionCount > 0,
                onClick = onClear,
            )
            Spacer(Modifier.width(12.dp))
            FocusPill(
                text = if (selectionCount > 0) "Сохранить · $selectionCount" else "Сохранить",
                enabled = selectionCount > 0,
                onClick = onSave,
            )
            Spacer(Modifier.width(12.dp))
        }
        FocusPill(
            text = if (step == SettingsStep.Cameras) "К объектам" else "Закрыть",
            onClick = onBack,
        )
    }
}

@Composable
private fun ObjectsStep(
    objects: List<PortalObject>,
    loading: Boolean,
    error: String?,
    currentObjectId: String,
    onRetry: () -> Unit,
    onPick: (PortalObject) -> Unit,
) {
    when {
        loading -> {
            SettingsMessage("Загружаем список объектов…", spinner = true)
        }

        error != null -> {
            SettingsError(message = error, onRetry = onRetry)
        }

        objects.isEmpty() -> {
            SettingsMessage("Портал не вернул список объектов")
        }

        else -> {
            val firstFocus = remember { FocusRequester() }
            LaunchedEffect(objects.size) {
                delay(250)
                runCatching { firstFocus.requestFocus() }
            }

            LazyVerticalGrid(
                columns = GridCells.Fixed(2),
                modifier = Modifier.fillMaxSize(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                gridItems(objects, key = { _, obj -> obj.id }) { index, obj ->
                    ObjectCard(
                        obj = obj,
                        isCurrent = obj.id == currentObjectId,
                        modifier = if (index == 0) Modifier.focusRequester(firstFocus) else Modifier,
                        onClick = { onPick(obj) },
                    )
                }
            }
        }
    }
}

@Composable
private fun ObjectCard(
    obj: PortalObject,
    isCurrent: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(12.dp)

    Row(
        modifier =
            modifier
                .fillMaxWidth()
                .clip(shape)
                .background(
                    if (focused) {
                        MaterialTheme.colorScheme.surfaceVariant
                    } else {
                        MaterialTheme.colorScheme.surface
                    },
                ).border(
                    width = if (focused) 2.dp else 1.dp,
                    color = if (focused) MaterialTheme.colorScheme.primary else Color(0xFF26262F),
                    shape = shape,
                ).onFocusChanged { focused = it.isFocused }
                .clickable(onClick = onClick)
                .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = obj.name,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (isCurrent) {
            Spacer(Modifier.width(12.dp))
            Text(
                text = "текущий",
                style = MaterialTheme.typography.labelSmall,
                color = Color(0xFFFFC107),
            )
        }
    }
}

@Composable
private fun CamerasStep(
    cameras: List<RemoteCamera>,
    objectName: String,
    loading: Boolean,
    error: String?,
    selection: List<SavedCamera>,
    titles: Map<String, String>,
    thumbs: Map<String, ImageBitmap>,
    thumbsFailed: Map<String, Boolean>,
    onRetry: () -> Unit,
    onToggle: (RemoteCamera) -> Unit,
    onNeedThumb: (RemoteCamera) -> Unit,
    onRename: (RemoteCamera) -> Unit,
) {
    when {
        loading -> {
            SettingsMessage("Загружаем камеры…", spinner = true)
        }

        error != null -> {
            SettingsError(message = error, onRetry = onRetry)
        }

        cameras.isEmpty() -> {
            SettingsMessage("На этом объекте нет камер")
        }

        else -> {
            val firstFocus = remember { FocusRequester() }
            LaunchedEffect(cameras.size) {
                delay(250)
                runCatching { firstFocus.requestFocus() }
            }

            // 5 колонок — на экране ТВ видно около четырёх рядов плиток.
            LazyVerticalGrid(
                columns = GridCells.Fixed(5),
                modifier = Modifier.fillMaxSize(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                contentPadding = PaddingValues(bottom = 12.dp),
            ) {
                gridItems(cameras, key = { _, camera -> camera.id }) { index, camera ->
                    val order = selection.indexOfFirst { it.id == camera.id }
                    CameraSelectTile(
                        camera = camera,
                        label = titles[camera.id] ?: cameraShortName(camera.name, objectName),
                        order = if (order >= 0) order + 1 else 0,
                        frame = thumbs[camera.id],
                        failed = thumbsFailed[camera.id] == true,
                        modifier = if (index == 0) Modifier.focusRequester(firstFocus) else Modifier,
                        onNeedThumb = { onNeedThumb(camera) },
                        onClick = { onToggle(camera) },
                        onLongClick = { onRename(camera) },
                    )
                }
            }
        }
    }
}

@Composable
private fun CameraSelectTile(
    camera: RemoteCamera,
    label: String,
    order: Int,
    frame: ImageBitmap?,
    failed: Boolean,
    modifier: Modifier = Modifier,
    onNeedThumb: () -> Unit,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    // Плитка появилась на экране — просим снимок (один раз на камеру).
    LaunchedEffect(camera.id) { onNeedThumb() }

    var focused by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(
        targetValue = if (focused) 1.05f else 1f,
        label = "selectTileScale",
    )
    val selected = order > 0
    val shape = RoundedCornerShape(10.dp)

    Box(
        modifier =
            modifier
                .fillMaxWidth()
                .aspectRatio(16f / 9f)
                .scale(scale)
                .clip(shape)
                .background(Color(0xFF101014))
                .border(
                    width =
                        if (focused) {
                            3.dp
                        } else if (selected) {
                            2.dp
                        } else {
                            1.dp
                        },
                    color =
                        when {
                            focused -> MaterialTheme.colorScheme.primary
                            selected -> Color(0xFF35C759)
                            else -> Color(0xFF2A2A34)
                        },
                    shape = shape,
                ).onFocusChanged { focused = it.isFocused }
                // Короткое нажатие — выбрать камеру, долгое — сменить подпись.
                .tvPressable(onClick = onClick, onLongClick = onLongClick),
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

            failed -> {
                TileHint("Нет снимка")
            }

            else -> {
                TileHint("Загружаем…")
            }
        }

        // Затемнение снизу, чтобы имя читалось на любом кадре.
        Box(
            modifier =
                Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(Color.Transparent, Color(0x00000000), Color(0xCC000000)),
                        ),
                    ),
        )

        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            color = Color.White,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier =
                Modifier
                    .align(Alignment.BottomStart)
                    .padding(horizontal = 8.dp, vertical = 6.dp)
                    .padding(end = if (selected) 34.dp else 0.dp),
        )

        // Отметка выбора.
        Box(
            modifier =
                Modifier
                    .align(Alignment.TopStart)
                    .padding(6.dp)
                    .size(20.dp)
                    .clip(CircleShape)
                    .background(if (selected) Color(0xFF35C759) else Color(0x99000000))
                    .border(
                        width = 2.dp,
                        color = if (selected) Color(0xFF35C759) else Color(0xFFBBBBD0),
                        shape = CircleShape,
                    ),
            contentAlignment = Alignment.Center,
        ) {
            if (selected) {
                Text(
                    text = "✓",
                    color = Color.White,
                    style = MaterialTheme.typography.labelSmall,
                )
            }
        }

        // Порядок плитки на главном экране.
        if (selected) {
            Box(
                modifier =
                    Modifier
                        .align(Alignment.TopEnd)
                        .padding(6.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(Color(0xCC000000))
                        .padding(horizontal = 6.dp, vertical = 2.dp),
            ) {
                Text(
                    text = "№$order",
                    style = MaterialTheme.typography.labelSmall,
                    color = Color(0xFF35C759),
                )
            }
        }
    }
}

@Composable
private fun TileHint(text: String) {
    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = Color(0xFF9A9AAA),
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(8.dp),
        )
    }
}

@Composable
private fun SettingsMessage(
    text: String,
    spinner: Boolean = false,
) {
    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            if (spinner) {
                CircularProgressIndicator(color = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.height(16.dp))
            }
            Text(
                text = text,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
    }
}

@Composable
private fun SettingsError(
    message: String,
    onRetry: () -> Unit,
) {
    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                text = "Не удалось загрузить данные",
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
            Spacer(Modifier.height(16.dp))
            FocusPill(text = "Повторить", onClick = onRetry)
        }
    }
}
