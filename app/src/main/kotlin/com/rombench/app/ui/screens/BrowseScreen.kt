package com.rombench.app.ui.screens

import android.graphics.Bitmap
import android.media.MediaPlayer
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.rombench.app.viewmodel.BrowseEntry
import com.rombench.app.viewmodel.BrowserViewModel
import com.rombench.app.viewmodel.OpenedFile
import com.rombench.core.assets.AssetPreviewer
import kotlinx.coroutines.delay

@Composable
fun BrowseScreen(vm: BrowserViewModel) {
    val state by vm.state.collectAsState()
    val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) vm.setRoot(uri)
    }
    val canGoBack = state.opened != null || state.openingName != null || state.path.size > 1
    BackHandler(enabled = canGoBack) { vm.goUp() }

    Column(Modifier.fillMaxSize()) {
        state.error?.let { err ->
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)
            ) {
                Row(Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(err, color = MaterialTheme.colorScheme.onErrorContainer, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                    TextButton(onClick = vm::clearError) { Text("OK") }
                }
            }
        }
        when {
            state.rootUri == null -> EmptyRoot { folderPicker.launch(null) }
            state.opened != null -> Viewer(state.opened!!, vm)
            state.openingName != null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    CircularProgressIndicator()
                    Spacer(Modifier.height(12.dp))
                    Text("Decoding ${state.openingName}…", style = MaterialTheme.typography.bodyMedium)
                }
            }
            else -> FolderList(state.path, state.entries, state.loading, state.filter, vm) { folderPicker.launch(null) }
        }
    }
}

@Composable
private fun EmptyRoot(onPick: () -> Unit) {
    Column(
        Modifier.fillMaxSize().padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Icon(Icons.Default.FolderOpen, contentDescription = null, modifier = Modifier.size(56.dp), tint = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.height(12.dp))
        Text("Browse game files", style = MaterialTheme.typography.titleLarge)
        Spacer(Modifier.height(6.dp))
        Text(
            "Pick an extracted RomFS (or any folder). Tap a file to see inside it: textures show as pictures, sounds play, and binary XML and level files show as text. Nothing is changed.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(16.dp))
        Button(onClick = onPick) { Text("Pick Folder") }
    }
}

@Composable
private fun FolderList(
    path: List<Pair<String, String>>,
    entries: List<BrowseEntry>,
    loading: Boolean,
    filter: String,
    vm: BrowserViewModel,
    onPickRoot: () -> Unit
) {
    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically) {
                path.forEachIndexed { i, (_, name) ->
                    if (i > 0) Text("›", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    TextButton(onClick = { vm.jumpTo(i) }, contentPadding = PaddingValues(horizontal = 6.dp)) {
                        Text(name, maxLines = 1)
                    }
                }
            }
            IconButton(onClick = onPickRoot) { Icon(Icons.Default.FolderOpen, contentDescription = "Pick another folder") }
        }
        OutlinedTextField(
            value = filter,
            onValueChange = vm::setFilter,
            placeholder = { Text("Filter by name") },
            leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp)
        )
        if (loading) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 4.dp))
        val shown = remember(entries, filter) {
            if (filter.isBlank()) entries else entries.filter { it.name.contains(filter.trim(), ignoreCase = true) }
        }
        Text(
            "${shown.count { it.isDirectory }} folders • ${shown.count { !it.isDirectory }} files",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)
        )
        LazyColumn(Modifier.fillMaxSize()) {
            items(shown, key = { it.documentId }) { e ->
                EntryRow(e, vm) { if (e.isDirectory) vm.openFolder(e) else vm.open(e) }
            }
        }
    }
}

@Composable
private fun EntryRow(e: BrowseEntry, vm: BrowserViewModel, onClick: () -> Unit) {
    val thumb by produceState<Bitmap?>(null, e.uri) { if (!e.isDirectory) value = vm.thumbnail(e) }
    val category by produceState(AssetPreviewer.Category.OTHER, e.uri) { if (!e.isDirectory) value = vm.category(e) }
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(Modifier.size(44.dp), contentAlignment = Alignment.Center) {
            val t = thumb
            if (t != null) {
                Checkerboard(Modifier.matchParentSize())
                Image(
                    t.asImageBitmap(), contentDescription = null, contentScale = ContentScale.Fit,
                    filterQuality = FilterQuality.None, modifier = Modifier.matchParentSize()
                )
            } else {
                val icon = when {
                    e.isDirectory -> Icons.Default.Folder
                    category == AssetPreviewer.Category.IMAGE -> Icons.Default.Image
                    category == AssetPreviewer.Category.AUDIO -> Icons.Default.MusicNote
                    category == AssetPreviewer.Category.TEXT -> Icons.Default.Description
                    else -> Icons.AutoMirrored.Filled.InsertDriveFile
                }
                Icon(icon, contentDescription = null, tint = if (e.isDirectory) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(e.name, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyLarge)
            if (!e.isDirectory) Text(AssetPreviewer.sizeLabel(e.size), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun Viewer(o: OpenedFile, vm: BrowserViewModel) {
    val saver = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        if (uri != null) vm.exportOpened(uri)
    }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = vm::closeFile) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back") }
            Column(Modifier.weight(1f)) {
                Text(o.name, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
                Text(o.info, maxLines = 2, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            val exportName = vm.suggestedExportName()
            if (exportName != null) {
                IconButton(onClick = { saver.launch(exportName) }) { Icon(Icons.Default.Save, contentDescription = "Save as $exportName") }
            }
        }
        HorizontalDivider()
        when (o) {
            is OpenedFile.Image -> ZoomableImage(o.bitmap)
            is OpenedFile.Sprites -> SpriteGrid(o.sprites)
            is OpenedFile.Audio -> AudioPlayer(o)
            is OpenedFile.Text -> MonoText(o.text + if (o.truncated) "\n\n… (truncated)" else "", wrap = true)
            is OpenedFile.Hex -> MonoText(o.dump, wrap = false)
        }
    }
}

@Composable
private fun Checkerboard(modifier: Modifier) {
    Canvas(modifier) {
        val cell = 8.dp.toPx()
        val light = Color(0xFF3A3A44); val dark = Color(0xFF2A2A32)
        drawRect(dark)
        var y = 0f; var row = 0
        while (y < size.height) {
            var x = if (row % 2 == 0) 0f else cell
            while (x < size.width) {
                drawRect(light, Offset(x, y), Size(cell, cell)); x += cell * 2
            }
            y += cell; row++
        }
    }
}

@Composable
private fun ZoomableImage(bmp: Bitmap) {
    var scale by remember(bmp) { mutableFloatStateOf(1f) }
    var offset by remember(bmp) { mutableStateOf(Offset.Zero) }
    Box(
        Modifier.fillMaxSize().pointerInput(bmp) {
            detectTransformGestures { _, pan, zoom, _ ->
                scale = (scale * zoom).coerceIn(0.5f, 16f)
                offset += pan
            }
        },
        contentAlignment = Alignment.Center
    ) {
        Checkerboard(Modifier.matchParentSize())
        Image(
            bmp.asImageBitmap(), contentDescription = null, contentScale = ContentScale.Fit,
            filterQuality = FilterQuality.None,
            modifier = Modifier.fillMaxSize().padding(8.dp).graphicsLayer {
                scaleX = scale; scaleY = scale; translationX = offset.x; translationY = offset.y
            }
        )
        Text(
            "${bmp.width}×${bmp.height} • pinch to zoom",
            style = MaterialTheme.typography.labelSmall,
            color = Color.White,
            modifier = Modifier.align(Alignment.BottomCenter).background(Color(0x99000000)).padding(horizontal = 8.dp, vertical = 2.dp)
        )
    }
}

@Composable
private fun SpriteGrid(sprites: List<Pair<String, Bitmap>>) {
    LazyVerticalGrid(columns = GridCells.Adaptive(110.dp), modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(8.dp)) {
        items(sprites) { (name, bmp) ->
            Column(Modifier.padding(4.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Box(Modifier.size(100.dp)) {
                    Checkerboard(Modifier.matchParentSize())
                    Image(bmp.asImageBitmap(), contentDescription = name, contentScale = ContentScale.Fit,
                        filterQuality = FilterQuality.None, modifier = Modifier.matchParentSize().padding(4.dp))
                }
                Text(name.substringAfterLast('/'), style = MaterialTheme.typography.labelSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
private fun AudioPlayer(o: OpenedFile.Audio) {
    val player = remember(o.file) {
        runCatching { MediaPlayer().apply { setDataSource(o.file.absolutePath); prepare() } }.getOrNull()
    }
    var playing by remember(player) { mutableStateOf(false) }
    var pos by remember(player) { mutableIntStateOf(0) }
    var loop by remember(player) { mutableStateOf(false) }
    val duration = player?.duration ?: 0
    DisposableEffect(player) {
        player?.setOnCompletionListener { playing = false; pos = 0 }
        onDispose { player?.release() }
    }
    LaunchedEffect(player, playing) {
        while (playing && player != null) { pos = player.currentPosition; delay(200) }
    }
    Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        if (player == null) {
            Text("This audio could not be played.", color = MaterialTheme.colorScheme.error)
            return@Column
        }
        Icon(Icons.Default.MusicNote, contentDescription = null, modifier = Modifier.size(64.dp), tint = MaterialTheme.colorScheme.primary)
        Spacer(Modifier.height(16.dp))
        Slider(
            value = if (duration > 0) pos.toFloat() / duration else 0f,
            onValueChange = { f -> pos = (f * duration).toInt(); player.seekTo(pos) }
        )
        Text("${fmt(pos)} / ${fmt(duration)}", style = MaterialTheme.typography.labelMedium)
        Spacer(Modifier.height(12.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            FilledIconButton(onClick = {
                if (playing) player.pause() else player.start()
                playing = !playing
            }, modifier = Modifier.size(64.dp)) {
                Icon(if (playing) Icons.Default.Pause else Icons.Default.PlayArrow, contentDescription = if (playing) "Pause" else "Play", modifier = Modifier.size(36.dp))
            }
            Spacer(Modifier.width(16.dp))
            FilterChip(selected = loop, onClick = { loop = !loop; player.isLooping = loop }, label = { Text("Loop") })
        }
    }
}

private fun fmt(ms: Int): String { val s = ms / 1000; return "%d:%02d".format(s / 60, s % 60) }

@Composable
private fun MonoText(text: String, wrap: Boolean) {
    val v = rememberScrollState()
    val h = rememberScrollState()
    SelectionContainer {
        Text(
            text,
            fontFamily = FontFamily.Monospace,
            fontSize = if (wrap) 13.sp else 11.sp,
            softWrap = wrap,
            modifier = Modifier.fillMaxSize().verticalScroll(v).let { if (wrap) it else it.horizontalScroll(h) }.padding(12.dp)
        )
    }
}
