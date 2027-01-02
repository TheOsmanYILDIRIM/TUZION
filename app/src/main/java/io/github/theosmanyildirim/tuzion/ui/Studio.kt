package io.github.theosmanyildirim.tuzion.ui

import android.app.Activity
import android.graphics.Bitmap
import io.github.theosmanyildirim.tuzion.regional.RegionProject
import io.github.theosmanyildirim.tuzion.regional.RegionRenderInput
import io.github.theosmanyildirim.tuzion.regional.toRenderInput
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import android.app.WallpaperManager
import android.content.ComponentName
import android.content.Intent
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.theosmanyildirim.tuzion.R
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay

private object StudioTokens {
    val gap = 12.dp
    val inset = 16.dp
    val shape = RoundedCornerShape(16.dp)
    val light = lightColorScheme(primary = Color(0xFF5B42A4), onPrimary = Color.White,
        secondary = Color(0xFF365D92), onSecondary = Color.White,
        secondaryContainer = Color(0xFFE3E9FA), onSecondaryContainer = Color(0xFF243455),
        tertiary = Color(0xFF38678B), background = Color(0xFFF5F6FA), surface = Color(0xFFF5F6FA),
        surfaceVariant = Color(0xFFE9ECF4), onSurface = Color(0xFF182134),
        onSurfaceVariant = Color(0xFF4D566C), primaryContainer = Color(0xFFE8E0FF),
        onPrimaryContainer = Color(0xFF392277), outline = Color(0xFF828BA2))
    val dark = darkColorScheme(primary = Color(0xFFBDA8F5), onPrimary = Color(0xFF241545),
        secondary = Color(0xFF91C9F1), onSecondary = Color(0xFF102D47),
        secondaryContainer = Color(0xFF26364F), onSecondaryContainer = Color(0xFFDBE9FF),
        tertiary = Color(0xFF81C8ED), background = Color(0xFF101522), surface = Color(0xFF101522),
        surfaceVariant = Color(0xFF1C2536), onSurface = Color(0xFFE9EDF7),
        onSurfaceVariant = Color(0xFFB8C1D5), primaryContainer = Color(0xFF413365),
        onPrimaryContainer = Color(0xFFE8DDFF), outline = Color(0xFF727F97))
}

private enum class Page(val title: Int) {
    LIBRARY(R.string.nav_library), PLAYLISTS(R.string.nav_playlists), SETTINGS(R.string.nav_settings)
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
    var editorOpen by rememberSaveable { mutableStateOf(false) }
    var pendingApplyUri by rememberSaveable { mutableStateOf<String?>(null) }
    // Not reconstructed from a mutable library item after activity/process recreation.
    var pendingSnapshot by remember { mutableStateOf<LocalItem?>(null) }
    val snack = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val dark = theme == "dark" || (theme != "light" && isSystemInDarkTheme())
    SideEffect { onThemeChanged(dark) }
    val item = items.firstOrNull { it.uri == selected }
    val editing = page == Page.LIBRARY && editorOpen && item != null
    // Resume updates selection status, not the immutable decoded editor source.
    var photoLoading by remember(editing, selected, item?.kind, importRevision) { mutableStateOf(editing) }
    // Key the state object itself, not just the producer coroutine. A newly
    // selected item must never see the previous item's decoded bitmap.
    val photo by key(editing, selected, item?.kind, importRevision) {
        produceState<Bitmap?>(null) {
            if (editing && item != null) value = store.preview(item)
            photoLoading = false
        }
    }
    var project by remember(selected, editorOpen, importRevision) { mutableStateOf<RegionProject?>(null) }
    var savedProject by remember(selected, editorOpen, importRevision) { mutableStateOf<RegionProject?>(null) }
    var regionError by remember(selected, editorOpen, importRevision) { mutableStateOf(false) }
    var savingRegion by remember(selected, editorOpen, importRevision) { mutableStateOf(false) }
    var paintBusy by remember(selected, editorOpen) { mutableStateOf(false) }
    var loadRetry by remember(selected, editorOpen) { mutableIntStateOf(0) }
    val regionWrite = remember(store) { Mutex() }
    val regional = remember(project) { project?.toRenderInput() ?: RegionRenderInput() }
    val aspectMatches = project?.let { current ->
        photo?.let { image -> item != null && regionMatches(current, item.uri, image.width, image.height) }
    } == true
    val regionReady = item?.kind != "photo" || (aspectMatches && !photoLoading && !regionError)
    LaunchedEffect(editing, selected, photo, loadRetry, importRevision) {
        val target = item ?: return@LaunchedEffect
        val image = photo ?: return@LaunchedEffect
        if (!editing || target.kind != "photo") return@LaunchedEffect
        val current = project
        if (current != null) {
            if (!regionMatches(current, target.uri, image.width, image.height)) regionError = true
            return@LaunchedEffect
        }
        try {
            val loaded = store.loadRegion(target, image.width, image.height)
            if (selected == target.uri && editorOpen && project == null) {
                project = loaded
                savedProject = loaded
                regionError = false
            }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { if (selected == target.uri) regionError = true }
    }

    fun notify(message: Int) { scope.launch { snack.showSnackbar(resources.getString(message)) } }
    fun commitDraft() {
        if (!effectDirty) return
        items.firstOrNull { it.uri == selected }?.let { store.saveDraft(it, items) }
        effectDirty = false
    }
    fun stageEdit(value: LocalItem) {
        val n = value.normalized()
        if (selected != n.uri) return
        items = items.map { if (it.uri == n.uri) n.copy(regionSnapshot = it.regionSnapshot) else it }
        effectDirty = true
    }
    // Serialize immutable writes; a superseded write may leave an unreferenced immutable file,
    // but cannot overwrite the current item or publish any active pointer.
    suspend fun flushRegion(): Boolean = regionWrite.withLock {
        val target = items.firstOrNull { it.uri == selected } ?: return@withLock false
        if (target.kind != "photo") return@withLock true
        val snapshot = project ?: return@withLock false
        val image = photo ?: return@withLock false
        if (!regionMatches(snapshot, target.uri, image.width, image.height)) {
            regionError = true
            return@withLock false
        }
        if (savedProject === snapshot) {
            regionError = false
            return@withLock true
        }
        savingRegion = true
        try {
            val token = store.prepareRegion(snapshot)
            if (selected != target.uri || !editorOpen || project !== snapshot) return@withLock false
            val updated = items.firstOrNull { it.uri == target.uri }?.copy(regionSnapshot = token)
                ?: return@withLock false
            items = items.map { if (it.uri == updated.uri) updated else it }
            store.saveDraft(updated, items)
            savedProject = snapshot
            regionError = false
            effectDirty = false
            true
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) {
            if (selected == target.uri && project === snapshot) regionError = true
            false
        } finally { savingRegion = false }
    }

    fun stageRegion(next: RegionProject) {
        val prior = project ?: return
        if (next.sourceId != selected || next.sourceWidth != prior.sourceWidth ||
            next.sourceHeight != prior.sourceHeight || busy || pendingApplyUri != null) return
        project = next
    }
    LaunchedEffect(project, editorOpen, photo) {
        if (editorOpen && photo != null && project != null && project !== savedProject) {
            delay(450)
            flushRegion()
        }
    }
    fun retryRegion() {
        if (project == null) { regionError = false; loadRetry++ }
        else scope.launch { flushRegion() }
    }
    // Slider movement updates the scene immediately. Persist on release, with a trailing
    // debounce for accessibility actions or interrupted gestures.
    LaunchedEffect(item, selected, effectDirty) {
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
                        is ImportResult.Success -> { store.invalidateThumbnail(imported.item.uri); change(imported.item); importRevision++; editorOpen = true }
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
        val wasPending = pendingApplyUri
        val snapshot = confirmedSnapshot(pendingSnapshot, wasPending,
            wasPending != null && (result.resultCode == Activity.RESULT_OK || installed()))
        pendingApplyUri = null
        pendingSnapshot = null
        if (snapshot != null) commitSelection(snapshot)
        else if (wasPending != null) notify(R.string.apply_not_confirmed)
    }
    val applyWallpaper: (LocalItem) -> Unit = apply@{ requested ->
        if (busy || paintBusy || pendingApplyUri != null || !regionReady)
            return@apply
        commitDraft()
        scope.launch {
            busy = true
            try {
                if (selected != requested.uri || paintBusy || !flushRegion()) {
                    notify(R.string.region_save_error)
                    return@launch
                }
                val snapshot = items.firstOrNull { it.uri == requested.uri } ?: return@launch
                if (!store.canRead(snapshot)) {
                    notify(R.string.save_failed)
                } else if (installed()) {
                    // Existing wallpaper: one explicit tap changes the active scene, no system chooser.
                    val ok = store.saveActive(snapshot)
                    activeRevision++
                    notify(if (ok) R.string.saved_active else R.string.save_failed)
                } else {
                    pendingSnapshot = snapshot
                    pendingApplyUri = snapshot.uri
                    store.saveDraft(snapshot, items)
                    wallpaperPicker.launch(Intent(WallpaperManager.ACTION_CHANGE_LIVE_WALLPAPER)
                        .putExtra(WallpaperManager.EXTRA_LIVE_WALLPAPER_COMPONENT, component))
                }
            } catch (_: android.content.ActivityNotFoundException) {
                pendingApplyUri = null
                pendingSnapshot = null
                notify(R.string.service_unavailable)
            } catch (_: SecurityException) {
                pendingApplyUri = null
                pendingSnapshot = null
                notify(R.string.service_unavailable)
            } finally { busy = false }
        }
    }
    fun closeEditor() {
        if (busy || paintBusy || pendingApplyUri != null) return
        commitDraft()
        scope.launch {
            busy = true
            try {
                // A corrupt snapshot stays referenced; only a dirty unsaved project must
                // prevent leaving. Back is not a destructive recovery action.
                if (project !== savedProject && !flushRegion()) notify(R.string.region_save_error)
                else editorOpen = false
            } finally { busy = false }
        }
    }
    val flushDraft by rememberUpdatedState<() -> Unit>({ commitDraft() })
    DisposableEffect(store) { onDispose { flushDraft() } }
    BackHandler(enabled = editing) { if (!busy && !paintBusy && pendingApplyUri == null) closeEditor() }
    MaterialTheme(colorScheme = if (dark) StudioTokens.dark else StudioTokens.light) {
        Scaffold(
            snackbarHost = { SnackbarHost(snack) },
            bottomBar = {
                Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surface).navigationBarsPadding()) {
                    if (editing && item != null) {
                        Button(onClick = { applyWallpaper(item) },
                            enabled = !busy && !paintBusy && !savingRegion && pendingApplyUri == null &&
                                regionReady,
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp).heightIn(min = 48.dp),
                            shape = RoundedCornerShape(14.dp)) {
                            Text(stringResource(R.string.apply_wallpaper))
                        }
                    }
                if (!editing) NavigationBar(modifier = Modifier.height(64.dp), windowInsets = WindowInsets(0, 0, 0, 0),
                    containerColor = MaterialTheme.colorScheme.surfaceVariant,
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
            Box(Modifier.fillMaxSize().padding(insets)) {
                when (page) {
                    Page.LIBRARY -> {
                        if (editing && item != null) key(item.uri) {
                            val active = remember(item, activeRevision, resumeRevision) { store.activeMatches(item) }
                            FullPhotoEditor(item, photo, photoLoading, project, regional, regionError,
                                savingRegion || project !== savedProject, active,
                                busy || pendingApplyUri != null, paintBusy, ::closeEditor, ::stageEdit,
                                ::commitDraft, ::stageRegion, { paintBusy = it }, ::retryRegion)
                        } else {
                            LibraryGallery(items, selected, busy, store, importRevision, openPicker) { chosen ->
                                change(chosen)
                                editorOpen = true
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
        Text(stringResource(title), style = MaterialTheme.typography.headlineSmall)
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
    val importLabel = stringResource(R.string.import_media)
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(Modifier.size(48.dp).clip(RoundedCornerShape(12.dp)).background(Color(0xFF171F30)), contentAlignment = Alignment.Center) {
            Image(painterResource(R.drawable.tuzion_leaf_foreground), contentDescription = null, modifier = Modifier.fillMaxSize())
        }
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.app_name), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
            Text(stringResource(R.string.nav_library), style = MaterialTheme.typography.headlineSmall)
        }
    }
    Button(onClick = onImport, enabled = !busy, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
        shape = StudioTokens.shape) { Text(importLabel) }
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
internal fun itemName(item: LocalItem): String =
    item.name.ifBlank { stringResource(if (item.kind == "photo") R.string.photo else R.string.video) }

@Composable
private fun LibraryGallery(items: List<LocalItem>, selected: String?, busy: Boolean,
    store: SelectionStore, revision: Int, onImport: () -> Unit, onSelect: (LocalItem) -> Unit) {
    LazyVerticalGrid(columns = GridCells.Adaptive(144.dp), modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = StudioTokens.inset, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item(span = { GridItemSpan(maxLineSpan) }) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) { LibraryHeader(items.size, busy, onImport) }
        }
        if (items.isEmpty()) item(span = { GridItemSpan(maxLineSpan) }) { EmptyLibrary() }
        else {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Text(stringResource(R.string.collection), style = MaterialTheme.typography.titleMedium)
            }
            items(items.size, key = { items[it].uri }) { index ->
                val item = items[index]
                val chosen = selected == item.uri
                val thumbnail by produceState<Bitmap?>(null, item.uri, revision) {
                    value = store.thumbnail(item)
                }
                Card(onClick = { onSelect(item) }, enabled = !busy, modifier = Modifier.fillMaxWidth(),
                    shape = StudioTokens.shape,
                    colors = CardDefaults.cardColors(containerColor = if (chosen)
                        MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant)) {
                    Box(Modifier.fillMaxWidth().aspectRatio(1.2f).background(Color(0xFF202A3D)),
                        contentAlignment = Alignment.Center) {
                        val image = thumbnail
                        if (image != null) Image(image.asImageBitmap(), contentDescription = null,
                            modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                        else Canvas(Modifier.size(32.dp)) {
                            val ink = Color(0xFF8798B5)
                            drawRect(ink, Offset(2f, 2f), Size(size.width-4f,size.height-4f), style=Stroke(2.dp.toPx()))
                            drawLine(ink, Offset(3f,size.height*.72f),Offset(size.width*.48f,size.height*.37f),2.dp.toPx())
                            drawLine(ink, Offset(size.width*.48f,size.height*.37f),Offset(size.width-3f,size.height*.72f),2.dp.toPx())
                        }
                        if (item.kind == "video") Text("▶", color = Color.White, modifier = Modifier.align(Alignment.BottomEnd)
                            .padding(8.dp), style = MaterialTheme.typography.titleMedium)
                    }
                    Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text(itemName(item), style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(stringResource(if (chosen) R.string.selected_draft else if (item.kind == "photo") R.string.photo else R.string.video),
                            style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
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
