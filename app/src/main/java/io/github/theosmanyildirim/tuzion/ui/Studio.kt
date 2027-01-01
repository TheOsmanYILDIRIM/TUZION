package io.github.theosmanyildirim.tuzion.ui

import android.app.Activity
import android.app.WallpaperManager
import android.content.ComponentName
import android.content.Intent
import android.graphics.Bitmap
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import io.github.theosmanyildirim.tuzion.R
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

private object StudioTokens {
    val gap = 16.dp
    val inset = 20.dp
    val shape = RoundedCornerShape(24.dp)
    val light = lightColorScheme(primary = Color(0xFF235D54), onPrimary = Color.White,
        background = Color(0xFFF6F5F1), surface = Color(0xFFF6F5F1),
        surfaceVariant = Color(0xFFE2E8E1), onSurface = Color(0xFF17221F),
        onSurfaceVariant = Color(0xFF414D48), primaryContainer = Color(0xFFCBE8DF),
        onPrimaryContainer = Color(0xFF10382E))
    val dark = darkColorScheme(primary = Color(0xFF9ED6C6), onPrimary = Color(0xFF10372E),
        background = Color(0xFF121715), surface = Color(0xFF121715),
        surfaceVariant = Color(0xFF29332F), onSurface = Color(0xFFE7EEE9),
        onSurfaceVariant = Color(0xFFBECBC4), primaryContainer = Color(0xFF27594C),
        onPrimaryContainer = Color(0xFFC9F1E4))
}

private enum class Page(val title: Int) {
    LIBRARY(R.string.nav_library), PLAYLISTS(R.string.nav_playlists), SETTINGS(R.string.nav_settings)
}
private sealed interface Preview {
    data object Loading : Preview
    data object Missing : Preview
    data class Ready(val bitmap: ImageBitmap) : Preview
}

@Composable
internal fun Studio(resumeRevision: Int, onThemeChanged: (Boolean) -> Unit) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val store = remember(context.applicationContext) { SelectionStore(context) }
    var items by remember(store) { mutableStateOf(store.list()) }
    var selected by remember(store) { mutableStateOf(store.draftUri()?.let { uri -> items.firstOrNull { it.uri == uri }?.uri } ?: items.firstOrNull()?.uri) }
    var theme by remember(store) { mutableStateOf(store.theme()) }
    var page by rememberSaveable { mutableStateOf(Page.LIBRARY) }
    var busy by remember { mutableStateOf(false) }
    var activeRevision by remember { mutableIntStateOf(0) }
    var importRevision by remember { mutableIntStateOf(0) }
    var confirm by remember { mutableStateOf<LocalItem?>(null) }
    val snack = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val dark = theme == "dark" || (theme != "light" && isSystemInDarkTheme())
    SideEffect { onThemeChanged(dark) }
    val item = items.firstOrNull { it.uri == selected }

    fun notify(message: Int) { scope.launch { snack.showSnackbar(resources.getString(message)) } }
    fun change(value: LocalItem) {
        val n = value.normalized()
        items = if (items.any { it.uri == n.uri }) items.map { if (it.uri == n.uri) n else it } else items + n
        selected = n.uri
        store.saveDraft(n, items)
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val data = result.data
        val uri = data?.data
        if (result.resultCode == Activity.RESULT_OK && uri != null) {
            scope.launch {
                busy = true
                try {
                    when (val imported = store.importItem(uri, data?.flags ?: 0, items)) {
                        is ImportResult.Success -> { change(imported.item); importRevision++ }
                        is ImportResult.Error -> notify(when (imported.failure) {
                            ImportFailure.INVALID -> R.string.import_invalid
                            ImportFailure.PERMISSION -> R.string.import_permission
                            ImportFailure.UNREADABLE -> R.string.import_unreadable
                            ImportFailure.CAPACITY -> R.string.import_capacity
                        })
                    }
                } finally { busy = false }
            }
        } else if (result.resultCode == Activity.RESULT_OK) notify(R.string.import_invalid)
        // User cancellation deliberately changes nothing.
    }
    val openPicker: () -> Unit = {
        try {
            picker.launch(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "*/*"
                putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("image/*", "video/*"))
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
            })
        } catch (_: Exception) { notify(R.string.picker_unavailable) }
    }
    val systemPreview: () -> Unit = {
        try {
            val component = ComponentName(context, "io.github.theosmanyildirim.tuzion.wallpaper.TuzionWallpaperService")
            @Suppress("DEPRECATION")
            context.packageManager.getServiceInfo(component, 0)
            context.startActivity(Intent(WallpaperManager.ACTION_CHANGE_LIVE_WALLPAPER)
                .putExtra(WallpaperManager.EXTRA_LIVE_WALLPAPER_COMPONENT, component))
        } catch (_: Exception) { notify(R.string.service_unavailable) }
        // No active selection writes here, including when the system chooser is cancelled.
    }
    MaterialTheme(colorScheme = if (dark) StudioTokens.dark else StudioTokens.light) {
        Scaffold(
            snackbarHost = { SnackbarHost(snack) },
            bottomBar = {
                NavigationBar(containerColor = MaterialTheme.colorScheme.surfaceVariant,
                    contentColor = MaterialTheme.colorScheme.onSurfaceVariant) {
                    Page.entries.forEach { destination ->
                        NavigationBarItem(selected = page == destination, onClick = { page = destination },
                            icon = { NavigationGlyph(destination) },
                            label = { Text(stringResource(destination.title)) },
                            colors = NavigationBarItemDefaults.colors(
                                selectedIconColor = MaterialTheme.colorScheme.onPrimaryContainer,
                                selectedTextColor = MaterialTheme.colorScheme.onSurface,
                                indicatorColor = MaterialTheme.colorScheme.primaryContainer,
                                unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant))
                    }
                }
            }
        ) { insets ->
            BoxWithConstraints(Modifier.fillMaxSize().padding(insets)) {
                val wide = maxWidth >= 660.dp
                when (page) {
                    Page.LIBRARY -> {
                        // Re-read active state on explicit save or return from another activity.
                        val active = remember(item, activeRevision, resumeRevision) { item?.let(store::activeMatches) == true }
                        if (wide) {
                            Row(Modifier.fillMaxSize().padding(horizontal = StudioTokens.inset),
                                horizontalArrangement = Arrangement.spacedBy(StudioTokens.gap)) {
                                Column(Modifier.weight(.9f).fillMaxHeight().verticalScroll(rememberScrollState()),
                                    verticalArrangement = Arrangement.spacedBy(StudioTokens.gap)) {
                                    LibraryHeader(items.size, busy, openPicker)
                                    LibraryItems(items, selected, busy, ::change)
                                    Spacer(Modifier.height(StudioTokens.gap))
                                }
                                Column(Modifier.weight(1.1f).fillMaxHeight().verticalScroll(rememberScrollState()),
                                    verticalArrangement = Arrangement.spacedBy(StudioTokens.gap)) {
                                    Spacer(Modifier.height(8.dp))
                                    if (item != null) key(item.uri) {
                                        Editor(item, resumeRevision, importRevision, store, active, busy, ::change,
                                            { confirm = item }, systemPreview)
                                    } else EmptyLibrary()
                                    Spacer(Modifier.height(StudioTokens.gap))
                                }
                            }
                        } else {
                            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(StudioTokens.inset),
                                verticalArrangement = Arrangement.spacedBy(StudioTokens.gap)) {
                                LibraryHeader(items.size, busy, openPicker)
                                if (item != null) key(item.uri) {
                                    Editor(item, resumeRevision, importRevision, store, active, busy, ::change,
                                        { confirm = item }, systemPreview)
                                } else EmptyLibrary()
                                LibraryItems(items, selected, busy, ::change)
                            }
                        }
                    }
                    Page.PLAYLISTS -> Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(StudioTokens.inset),
                        verticalArrangement = Arrangement.spacedBy(StudioTokens.gap)) {
                        Heading(R.string.nav_playlists, R.string.playlist_intro)
                        Panel { Text(stringResource(R.string.playlist_later), style = MaterialTheme.typography.bodyLarge) }
                    }
                    Page.SETTINGS -> Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(StudioTokens.inset),
                        verticalArrangement = Arrangement.spacedBy(StudioTokens.gap)) {
                        Heading(R.string.nav_settings, R.string.settings_intro)
                        Panel {
                            Text(stringResource(R.string.appearance), style = MaterialTheme.typography.titleMedium)
                            listOf("system" to R.string.theme_system, "light" to R.string.theme_light, "dark" to R.string.theme_dark).forEach { (value, label) ->
                                ChoiceRow(stringResource(label), theme == value, true) { theme = value; store.setTheme(value) }
                            }
                        }
                        Panel {
                            Text(stringResource(R.string.privacy_title), style = MaterialTheme.typography.titleMedium)
                            Text(stringResource(R.string.privacy_body))
                            Text(stringResource(R.string.language_body))
                        }
                    }
                }
            }
        }
        confirm?.let { snapshot ->
            AlertDialog(onDismissRequest = { confirm = null },
                title = { Text(stringResource(R.string.save_title)) },
                text = { Text(stringResource(R.string.save_explanation)) },
                confirmButton = {
                    Button(enabled = !busy, onClick = {
                        confirm = null
                        scope.launch {
                            busy = true
                            try {
                                val ok = store.saveActive(snapshot)
                                activeRevision++
                                notify(if (ok) R.string.saved_active else R.string.save_failed)
                            } finally { busy = false }
                        }
                    }) { Text(stringResource(R.string.save_active)) }
                },
                dismissButton = { TextButton(onClick = { confirm = null }) { Text(stringResource(R.string.cancel)) } })
        }
    }
}

@Composable
private fun NavigationGlyph(page: Page) {
    val color = LocalContentColor.current
    Canvas(Modifier.size(24.dp)) {
        val w = size.width; val h = size.height
        val stroke = 1.8.dp.toPx()
        when (page) {
            Page.LIBRARY -> {
                for (x in 0..1) for (y in 0..1)
                    drawRect(color, Offset(w * (.17f + .37f * x), h * (.17f + .37f * y)),
                        Size(w * .29f, h * .29f), style = Stroke(stroke))
            }
            Page.PLAYLISTS -> for (y in 0..2) {
                val yy = h * (.25f + .25f * y)
                drawCircle(color, stroke, Offset(w * .19f, yy))
                drawLine(color, Offset(w * .34f, yy), Offset(w * .84f, yy), stroke)
            }
            Page.SETTINGS -> for (y in 0..2) {
                val yy = h * (.25f + .25f * y)
                drawLine(color, Offset(w * .16f, yy), Offset(w * .84f, yy), stroke)
                drawCircle(color, stroke * 1.8f, Offset(w * (if (y == 1) .64f else .38f), yy))
            }
        }
    }
}

@Composable
private fun Heading(title: Int, subtitle: Int) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(stringResource(R.string.app_name), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        Text(stringResource(title), style = MaterialTheme.typography.headlineLarge)
        Text(stringResource(subtitle), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
@Composable
private fun Panel(content: @Composable ColumnScope.() -> Unit) {
    Card(shape = StudioTokens.shape, colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
        Column(Modifier.fillMaxWidth().padding(StudioTokens.gap), verticalArrangement = Arrangement.spacedBy(12.dp), content = content)
    }
}
@Composable
private fun LibraryHeader(count: Int, busy: Boolean, onImport: () -> Unit) {
    Heading(R.string.nav_library, R.string.library_intro)
    Button(onClick = onImport, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.import_media)) }
    if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
    Text(stringResource(R.string.item_count, count), style = MaterialTheme.typography.labelLarge)
}
@Composable
private fun EmptyLibrary() {
    Panel {
        Text(stringResource(R.string.empty_title), style = MaterialTheme.typography.titleLarge)
        Text(stringResource(R.string.empty_body))
    }
}
@Composable
private fun itemName(item: LocalItem): String =
    item.name.ifBlank { stringResource(if (item.kind == "photo") R.string.photo else R.string.video) }

@Composable
private fun LibraryItems(items: List<LocalItem>, selected: String?, busy: Boolean, onSelect: (LocalItem) -> Unit) {
    if (items.isEmpty()) return
    Text(stringResource(R.string.collection), style = MaterialTheme.typography.titleLarge)
    items.forEach { item ->
        val chosen = selected == item.uri
        Card(onClick = { onSelect(item) }, enabled = !busy, modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = if (chosen) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant)) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(itemName(item), style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(stringResource(if (item.kind == "photo") R.string.photo else R.string.video), style = MaterialTheme.typography.labelMedium)
                if (chosen) Text(stringResource(R.string.selected_draft), style = MaterialTheme.typography.labelMedium)
            }
        }
    }
}

@Composable
private fun Editor(item: LocalItem, resumeRevision: Int, importRevision: Int, store: SelectionStore, active: Boolean, busy: Boolean,
                   onChange: (LocalItem) -> Unit, save: () -> Unit, previewSystem: () -> Unit) {
    var scrub by rememberSaveable { mutableFloatStateOf(0f) }
    var landscape by rememberSaveable { mutableStateOf(false) }
    val preview by produceState<Preview>(Preview.Loading, item.uri, item.kind, resumeRevision, importRevision) {
        value = Preview.Loading
        val bitmap: Bitmap? = store.preview(item)
        value = if (bitmap == null) Preview.Missing else Preview.Ready(bitmap.asImageBitmap())
    }
    Panel {
        Text(itemName(item), style = MaterialTheme.typography.titleLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Text(stringResource(if (item.kind == "video") R.string.video_still else R.string.photo_preview), style = MaterialTheme.typography.labelMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(selected = !landscape, onClick = { landscape = false }, label = { Text(stringResource(R.string.portrait)) })
            FilterChip(selected = landscape, onClick = { landscape = true }, label = { Text(stringResource(R.string.landscape)) })
        }
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            val description = stringResource(R.string.crop_preview_description)
            val frame = Modifier.widthIn(max = if (landscape) 380.dp else 184.dp)
                .fillMaxWidth().aspectRatio(if (landscape) 16f / 9f else 9f / 16f)
                .clip(RoundedCornerShape(16.dp)).background(MaterialTheme.colorScheme.surface)
                .semantics { contentDescription = description }
            Box(frame, contentAlignment = Alignment.Center) {
                when (val p = preview) {
                    Preview.Loading -> CircularProgressIndicator()
                    Preview.Missing -> Text(stringResource(R.string.preview_missing), Modifier.padding(12.dp), style = MaterialTheme.typography.bodySmall)
                    is Preview.Ready -> CropCanvas(p.bitmap, item, scrub)
                }
            }
        }
        if (preview is Preview.Ready) {
            val p = preview as Preview.Ready
            Panorama(p.bitmap, item, scrub, if (landscape) 16f/9f else 9f/16f)
        }
        SliderControl(R.string.scrub, scrub, { scrub = it }, busy)
        Text(stringResource(R.string.crop_hint), style = MaterialTheme.typography.bodySmall)
    }
    Panel {
        Text(stringResource(R.string.framing), style = MaterialTheme.typography.titleMedium)
        SliderControl(R.string.start_anchor, item.start, { onChange(item.copy(start = it)) }, busy)
        SliderControl(R.string.end_anchor, item.end, { onChange(item.copy(end = it)) }, busy)
        SliderControl(R.string.vertical_anchor, item.y, { onChange(item.copy(y = it)) }, busy)
        OutlinedButton(enabled = !busy, onClick = { onChange(item.copy(start = .5f, end = .5f, y = .5f)) }) {
            Text(stringResource(R.string.reset_crop))
        }
        Text(stringResource(R.string.fps_title), style = MaterialTheme.typography.titleMedium)
        listOf(15, 30, 60).forEach { fps ->
            ChoiceRow(stringResource(R.string.fps_value, fps), item.fps == fps, !busy) { onChange(item.copy(fps = fps)) }
        }
        Text(stringResource(R.string.fps_hint), style = MaterialTheme.typography.bodySmall)
    }
    Panel {
        Text(stringResource(if (active) R.string.active_matches else R.string.draft_only), style = MaterialTheme.typography.titleMedium)
        Text(stringResource(R.string.apply_hint), style = MaterialTheme.typography.bodyMedium)
        Button(onClick = save, enabled = !busy && preview is Preview.Ready && !active, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.save_active))
        }
        OutlinedButton(onClick = previewSystem, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
            Text(stringResource(R.string.system_preview))
        }
    }
}
@Composable
private fun ChoiceRow(label: String, selected: Boolean, enabled: Boolean, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).selectable(selected = selected, enabled = enabled,
        role = Role.RadioButton, onClick = onClick), verticalAlignment = Alignment.CenterVertically) {
        RadioButton(selected = selected, enabled = enabled, onClick = null)
        Spacer(Modifier.width(12.dp))
        Text(label)
    }
}
@Composable
private fun SliderControl(label: Int, value: Float, onChange: (Float) -> Unit, busy: Boolean) {
    val text = stringResource(label)
    Text(stringResource(R.string.slider_value, text, (value * 100).roundToInt()), style = MaterialTheme.typography.labelLarge)
    Slider(value = value, onValueChange = onChange, enabled = !busy,
        modifier = Modifier.fillMaxWidth().semantics { contentDescription = text })
}

private data class Crop(val x: Float, val y: Float, val w: Float, val h: Float)
private fun crop(image: ImageBitmap, aspect: Float, x: Float, y: Float): Crop {
    val iw = image.width.toFloat(); val ih = image.height.toFloat()
    val w = minOf(iw, ih * aspect); val h = minOf(ih, iw / aspect)
    return Crop((iw - w) * LocalItem.anchor(x), (ih - h) * LocalItem.anchor(y), w, h)
}
@Composable
private fun CropCanvas(image: ImageBitmap, item: LocalItem, scrub: Float) {
    Canvas(Modifier.fillMaxSize()) {
        if (size.width <= 0f || size.height <= 0f) return@Canvas
        val rect = crop(image, size.width / size.height, item.start + (item.end - item.start) * scrub, item.y)
        val sw = rect.w.roundToInt().coerceIn(1, image.width)
        val sh = rect.h.roundToInt().coerceIn(1, image.height)
        drawImage(image, srcOffset = IntOffset(rect.x.roundToInt().coerceIn(0, image.width - sw),
            rect.y.roundToInt().coerceIn(0, image.height - sh)), srcSize = IntSize(sw, sh),
            dstSize = IntSize(size.width.roundToInt().coerceAtLeast(1), size.height.roundToInt().coerceAtLeast(1)))
    }
}
@Composable
private fun Panorama(image: ImageBitmap, item: LocalItem, scrub: Float, aspect: Float) {
    val label = stringResource(R.string.panorama_description)
    val currentColor = MaterialTheme.colorScheme.primary
    Canvas(Modifier.fillMaxWidth().height(104.dp).clip(RoundedCornerShape(10.dp)).background(MaterialTheme.colorScheme.surface)
        .semantics { contentDescription = label }) {
        if (size.width <= 0f || size.height <= 0f) return@Canvas
        val scale = minOf(size.width / image.width, size.height / image.height)
        val w = (image.width * scale).roundToInt().coerceAtLeast(1)
        val h = (image.height * scale).roundToInt().coerceAtLeast(1)
        val ox = ((size.width - w) / 2).roundToInt(); val oy = ((size.height - h) / 2).roundToInt()
        drawImage(image, srcOffset = IntOffset.Zero, srcSize = IntSize(image.width, image.height), dstOffset = IntOffset(ox, oy), dstSize = IntSize(w, h))
        fun outline(anchor: Float, color: Color, thickness: Float) {
            val c = crop(image, aspect, anchor, item.y)
            val top = Offset(ox + c.x * scale, oy + c.y * scale)
            val dims = Size(c.w * scale, c.h * scale)
            drawRect(Color.Black, top, dims, style = Stroke(thickness + 2.dp.toPx()))
            drawRect(color, top, dims, style = Stroke(thickness))
        }
        outline(item.start, Color.White, 1.dp.toPx())
        outline(item.end, Color(0xFFFFD583), 1.dp.toPx())
        outline(item.start + (item.end - item.start) * scrub, currentColor, 2.dp.toPx())
    }
    Text(stringResource(R.string.panorama_legend), style = MaterialTheme.typography.bodySmall)
}
