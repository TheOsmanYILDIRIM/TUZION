package io.github.theosmanyildirim.tuzion.ui

import android.app.Activity
import android.app.WallpaperManager
import android.content.ComponentName
import android.content.Intent
import android.os.Build
import androidx.compose.ui.platform.LocalConfiguration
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
import kotlinx.coroutines.delay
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
    data class Ready(val photo: Bitmap) : Preview {
        val bitmap = photo.asImageBitmap()
    }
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
    var effectDirty by remember { mutableStateOf(false) }
    var pendingApplyUri by rememberSaveable { mutableStateOf<String?>(null) }
    val snack = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val dark = theme == "dark" || (theme != "light" && isSystemInDarkTheme())
    SideEffect { onThemeChanged(dark) }
    val item = items.firstOrNull { it.uri == selected }

    fun notify(message: Int) { scope.launch { snack.showSnackbar(resources.getString(message)) } }
    fun commitDraft() {
        if (!effectDirty) return
        items.firstOrNull { it.uri == selected }?.let { store.saveDraft(it, items) }
        effectDirty = false
    }
    fun stageEffects(value: LocalItem) {
        val n = value.normalized()
        if (selected != n.uri) return
        items = items.map { if (it.uri == n.uri) it.copy(effects = n.effects) else it }
        effectDirty = true
    }
    // Slider movement updates the scene immediately. Persist on release, with a trailing
    // debounce for accessibility actions or interrupted gestures.
    LaunchedEffect(item?.effects, selected, effectDirty) {
        if (effectDirty) { delay(350); commitDraft() }
    }
    fun change(value: LocalItem) {
        commitDraft()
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
    val component = remember(context) {
        ComponentName(context, "io.github.theosmanyildirim.tuzion.wallpaper.TuzionWallpaperService")
    }
    fun installed(): Boolean {
        val manager = WallpaperManager.getInstance(context)
        return runCatching {
            manager.wallpaperInfo?.component == component ||
                (Build.VERSION.SDK_INT >= 34 &&
                    manager.getWallpaperInfo(WallpaperManager.FLAG_LOCK)?.component == component)
        }.getOrDefault(false)
    }
    fun commitSelection(snapshot: LocalItem) {
        scope.launch {
            busy = true
            try {
                val ok = store.saveActive(snapshot)
                activeRevision++
                notify(if (ok) R.string.saved_active else R.string.save_failed)
            } finally { busy = false }
        }
    }
    val wallpaperPicker = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val snapshot = items.firstOrNull { it.uri == pendingApplyUri }
        pendingApplyUri = null
        // Some OEM previews report CANCELED even after installing a new component.
        // This chooser is launched only if our component was not already installed.
        if (snapshot != null && (result.resultCode == Activity.RESULT_OK || installed())) {
            commitSelection(snapshot)
        } else if (snapshot != null) {
            notify(R.string.apply_not_confirmed)
        }
    }
    val applyWallpaper: (LocalItem) -> Unit = { snapshot ->
        commitDraft()
        scope.launch {
            busy = true
            try {
                if (!store.canRead(snapshot)) {
                    notify(R.string.save_failed)
                } else if (installed()) {
                    // Existing wallpaper: one explicit tap changes the active scene, no system chooser.
                    val ok = store.saveActive(snapshot)
                    activeRevision++
                    notify(if (ok) R.string.saved_active else R.string.save_failed)
                } else {
                    pendingApplyUri = snapshot.uri
                    store.saveDraft(snapshot, items)
                    wallpaperPicker.launch(Intent(WallpaperManager.ACTION_CHANGE_LIVE_WALLPAPER)
                        .putExtra(WallpaperManager.EXTRA_LIVE_WALLPAPER_COMPONENT, component))
                }
            } catch (_: android.content.ActivityNotFoundException) {
                pendingApplyUri = null
                notify(R.string.service_unavailable)
            } catch (_: SecurityException) {
                pendingApplyUri = null
                notify(R.string.service_unavailable)
            } finally { busy = false }
        }
    }
    MaterialTheme(colorScheme = if (dark) StudioTokens.dark else StudioTokens.light) {
        Scaffold(
            snackbarHost = { SnackbarHost(snack) },
            bottomBar = {
                Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface)) {
                    if (page == Page.LIBRARY && item != null) {
                        Button(onClick = { applyWallpaper(item) },
                            enabled = !busy && pendingApplyUri == null,
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)) {
                            Text(stringResource(R.string.apply_wallpaper))
                        }
                    }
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
                                        Editor(item, resumeRevision, importRevision, store, active, busy, ::change, ::stageEffects, ::commitDraft)
                                    } else EmptyLibrary()
                                    Spacer(Modifier.height(StudioTokens.gap))
                                }
                            }
                        } else {
                            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 10.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                if (item == null) {
                                    LibraryHeader(items.size, busy, openPicker)
                                    EmptyLibrary()
                                } else {
                                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween) {
                                        Text(stringResource(R.string.nav_library), style = MaterialTheme.typography.titleLarge)
                                        TextButton(onClick = openPicker, enabled = !busy) {
                                            Text(stringResource(R.string.add_media))
                                        }
                                    }
                                    key(item.uri) {
                                        Editor(item, resumeRevision, importRevision, store, active, busy, ::change, ::stageEffects, ::commitDraft)
                                    }
                                }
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
                    }
                }
            }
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
private fun Editor(item: LocalItem, resumeRevision: Int, importRevision: Int, store: SelectionStore,
                   active: Boolean, busy: Boolean, onChange: (LocalItem) -> Unit,
                   onEffectEdit: (LocalItem) -> Unit, onEffectCommit: () -> Unit) {
    var scrub by rememberSaveable { mutableFloatStateOf(0f) }
    var landscape by rememberSaveable { mutableStateOf(false) }
    var testing by rememberSaveable { mutableStateOf(false) }
    var advanced by rememberSaveable { mutableStateOf(false) }
    val configuration = LocalConfiguration.current
    val ratio = minOf(configuration.screenWidthDp, configuration.screenHeightDp).toFloat() /
        maxOf(configuration.screenWidthDp, configuration.screenHeightDp).coerceAtLeast(1)
    val aspect = if (landscape) 1f / ratio.coerceAtLeast(.3f) else ratio.coerceAtLeast(.3f)
    val preview by produceState<Preview>(Preview.Loading, item.uri, item.kind, resumeRevision, importRevision) {
        value = Preview.Loading
        val bitmap: Bitmap? = store.preview(item)
        value = if (bitmap == null) Preview.Missing else Preview.Ready(bitmap)
    }
    val ready = preview as? Preview.Ready
    val horizontal = ready?.bitmap?.let { it.width.toFloat() / it.height > aspect + .001f } == true
    val vertical = ready?.bitmap?.let { it.width.toFloat() / it.height < aspect - .001f } == true
    val chipColors = FilterChipDefaults.filterChipColors(
        selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
        selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer)
    Card(shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(itemName(item), style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(stringResource(if (active) R.string.active_matches else if (item.kind == "video") R.string.video_still else R.string.photo_preview),
                style = MaterialTheme.typography.labelMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FilterChip(selected = !landscape, onClick = { landscape = false },
                    colors = chipColors, label = { Text(stringResource(R.string.portrait)) })
                FilterChip(selected = landscape, onClick = { landscape = true },
                    colors = chipColors, label = { Text(stringResource(R.string.landscape)) })
            }
            when (val p = preview) {
                Preview.Loading -> Box(Modifier.fillMaxWidth().height(96.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                Preview.Missing -> Text(stringResource(R.string.preview_missing), style = MaterialTheme.typography.bodySmall)
                is Preview.Ready -> {
                    if (!testing) {
                        if (item.kind == "photo") {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly,
                                verticalAlignment = Alignment.Top) {
                                FrameTile(p.bitmap, item, 0f, aspect, R.string.left_page)
                                FrameTile(p.bitmap, item, 1f, aspect, R.string.right_page)
                            }
                            Panorama(p.bitmap, item, 0f, aspect, showLegend = false)
                            if (horizontal) {
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                    Column(Modifier.weight(1f)) {
                                        SliderControl(R.string.left_page, item.start,
                                            { onChange(item.copy(start = minOf(it, item.end))) }, busy)
                                    }
                                    Column(Modifier.weight(1f)) {
                                        SliderControl(R.string.right_page, item.end,
                                            { onChange(item.copy(end = maxOf(it, item.start))) }, busy)
                                    }
                                }
                            }
                            if (vertical) SliderControl(R.string.vertical_anchor, item.y, { onChange(item.copy(y = it)) }, busy)
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp),
                                verticalAlignment = Alignment.CenterVertically) {
                                TextButton(onClick = { onChange(item.copy(start = 0f, end = 1f, y = .5f)) },
                                    enabled = !busy && horizontal, modifier = Modifier.weight(1f)) {
                                    Text(stringResource(R.string.full_scroll))
                                }
                                TextButton(onClick = { onChange(item.copy(start = .5f, end = .5f, y = .5f)) },
                                    enabled = !busy, modifier = Modifier.weight(1f)) {
                                    Text(stringResource(R.string.reset_crop))
                                }
                            }
                        } else {
                            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                                FrameTile(p.bitmap, item, 0f, aspect, R.string.video_still)
                            }
                            Text(stringResource(R.string.video_crop_later), style = MaterialTheme.typography.bodySmall)
                            if (horizontal) {
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                    Column(Modifier.weight(1f)) {
                                        SliderControl(R.string.left_page, item.start, { onChange(item.copy(start = minOf(it, item.end))) }, busy)
                                    }
                                    Column(Modifier.weight(1f)) {
                                        SliderControl(R.string.right_page, item.end, { onChange(item.copy(end = maxOf(it, item.start))) }, busy)
                                    }
                                }
                            }
                            if (vertical) SliderControl(R.string.vertical_anchor, item.y, { onChange(item.copy(y = it)) }, busy)
                        }
                    } else {
                        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                            FrameTile(p.bitmap, item, scrub, aspect, R.string.scrub)
                        }
                        SliderControl(R.string.scrub, scrub, { scrub = it }, busy)
                        Text(stringResource(R.string.crop_hint), style = MaterialTheme.typography.bodySmall)
                    }
                    if (horizontal && item.kind == "photo") {
                        OutlinedButton(onClick = { testing = !testing; scrub = 0f }, modifier = Modifier.fillMaxWidth()) {
                            Text(stringResource(if (testing) R.string.edit_framing else R.string.test_scroll))
                        }
                    }
                }
            }
            TextButton(onClick = { advanced = !advanced }, modifier = Modifier.align(Alignment.CenterHorizontally)) {
                Text(stringResource(R.string.advanced_settings))
            }
            if (advanced) {
                Text(stringResource(R.string.fps_title), style = MaterialTheme.typography.labelLarge)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(15, 30, 60).forEach { fps ->
                        FilterChip(selected = item.fps == fps, enabled = !busy, colors = chipColors,
                            onClick = { onChange(item.copy(fps = fps)) },
                            label = { Text(stringResource(R.string.fps_value, fps)) })
                    }
                }
                Text(stringResource(R.string.fps_hint), style = MaterialTheme.typography.bodySmall)
            }
        }
    }
    if (item.kind == "photo") {
        PhotoEffectsEditor(item, ready?.photo, aspect, if (testing) scrub else 0f, busy,
            { effects -> onEffectEdit(item.copy(effects = effects)) }, onEffectCommit)
    }
}

@Composable
private fun FrameTile(image: ImageBitmap, item: LocalItem, scrub: Float, aspect: Float, label: Int) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        val description = stringResource(label)
        Box(Modifier.height(if (aspect > 1f) 56.dp else 128.dp).aspectRatio(aspect, matchHeightConstraintsFirst = true)
            .clip(RoundedCornerShape(10.dp)).background(MaterialTheme.colorScheme.surface)
            .semantics { contentDescription = description }) {
            CropCanvas(image, item, scrub)
        }
        Text(description, style = MaterialTheme.typography.labelMedium, maxLines = 1)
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
        modifier = Modifier.fillMaxWidth().semantics { contentDescription = text },
        colors = SliderDefaults.colors(inactiveTrackColor = MaterialTheme.colorScheme.outlineVariant))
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
private fun Panorama(image: ImageBitmap, item: LocalItem, scrub: Float, aspect: Float, showLegend: Boolean = true) {
    val label = stringResource(R.string.panorama_description)
    val currentColor = MaterialTheme.colorScheme.primary
    Canvas(Modifier.fillMaxWidth().height(82.dp).clip(RoundedCornerShape(10.dp)).background(MaterialTheme.colorScheme.surface)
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
        if (showLegend) outline(item.start + (item.end - item.start) * scrub, currentColor, 2.dp.toPx())
    }
    if (showLegend) Text(stringResource(R.string.panorama_legend), style = MaterialTheme.typography.bodySmall)
}
