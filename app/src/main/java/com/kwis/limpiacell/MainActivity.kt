@file:OptIn(ExperimentalMaterial3Api::class)

package com.kwis.limpiacell

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.text.format.Formatter
import android.util.LruCache
import android.util.Size
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { LimpiacellTheme { App() } }
    }
}

private val Brand = Color(0xFF00A86B)

@Composable
fun LimpiacellTheme(content: @Composable () -> Unit) {
    val scheme = if (isSystemInDarkTheme()) {
        darkColorScheme(primary = Color(0xFF4CD9A0), onPrimary = Color(0xFF003823))
    } else {
        lightColorScheme(primary = Brand, onPrimary = Color.White, primaryContainer = Color(0xFFD5F5E6))
    }
    MaterialTheme(colorScheme = scheme, content = content)
}

enum class Screen { HOME, PHOTOS, VIDEOS, CONTACTS }

object Perms {
    val media: Array<String> = if (Build.VERSION.SDK_INT >= 33) {
        arrayOf(
            Manifest.permission.READ_MEDIA_IMAGES,
            Manifest.permission.READ_MEDIA_VIDEO,
            Manifest.permission.READ_MEDIA_AUDIO,
        )
    } else {
        arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
    }
    val contacts = arrayOf(Manifest.permission.READ_CONTACTS, Manifest.permission.WRITE_CONTACTS)

    fun has(ctx: Context, p: Array<String>) =
        p.all { ContextCompat.checkSelfPermission(ctx, it) == PackageManager.PERMISSION_GRANTED }

    fun hasMedia(ctx: Context): Boolean = if (Build.VERSION.SDK_INT >= 33) {
        has(ctx, arrayOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO))
    } else has(ctx, media)
}

fun fmt(ctx: Context, b: Long): String = Formatter.formatShortFileSize(ctx, b)

@Composable
fun App(vm: MainViewModel = viewModel()) {
    val ctx = LocalContext.current
    var screen by rememberSaveable { mutableStateOf(Screen.HOME) }
    var hasMedia by remember { mutableStateOf(Perms.hasMedia(ctx)) }
    val mediaLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        hasMedia = Perms.hasMedia(ctx)
        vm.refreshStorage()
    }
    LaunchedEffect(Unit) {
        if (!hasMedia) mediaLauncher.launch(Perms.media) else vm.refreshStorage()
    }
    BackHandler(enabled = screen != Screen.HOME) { screen = Screen.HOME }

    val trashLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) { vm.onTrashResult(it.resultCode == Activity.RESULT_OK) }
    val trash: (Collection<Uri>) -> Unit = { uris ->
        vm.trashRequest(uris)?.let { trashLauncher.launch(IntentSenderRequest.Builder(it).build()) }
    }
    val goHome = { screen = Screen.HOME }

    when {
        !hasMedia && screen != Screen.CONTACTS -> Scaffold { pad ->
            Box(Modifier.padding(pad)) {
                StartPrompt(
                    "Limpiacell necesita ver tus fotos y videos para encontrar lo que ocupa espacio. " +
                        "Elige \"Permitir todo\" cuando Android te pregunte.",
                    "Dar permiso"
                ) { mediaLauncher.launch(Perms.media) }
            }
        }
        screen == Screen.HOME -> HomeScreen(vm) { screen = it }
        screen == Screen.PHOTOS -> PhotosScreen(vm, trash, goHome)
        screen == Screen.VIDEOS -> VideosScreen(vm, trash, goHome)
        else -> ContactsScreen(vm, goHome)
    }
}

// ---------------- Inicio ----------------

@Composable
fun HomeScreen(vm: MainViewModel, go: (Screen) -> Unit) {
    val ctx = LocalContext.current
    val s = vm.storage
    Scaffold(topBar = { TopAppBar(title = { Text("Limpiacell", fontWeight = FontWeight.Bold) }) }) { pad ->
        Column(
            Modifier
                .padding(pad)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp)) {
                    Text("Almacenamiento", style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(8.dp))
                    if (s == null) {
                        CircularProgressIndicator()
                    } else {
                        val frac = if (s.total > 0) s.used.toFloat() / s.total else 0f
                        Text(
                            "${fmt(ctx, s.used)} usados de ${fmt(ctx, s.total)}",
                            style = MaterialTheme.typography.headlineSmall,
                            fontWeight = FontWeight.Bold
                        )
                        Spacer(Modifier.height(10.dp))
                        LinearProgressIndicator(
                            progress = { frac },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(10.dp)
                                .clip(RoundedCornerShape(5.dp))
                        )
                        Spacer(Modifier.height(12.dp))
                        StorageRow("📷 Fotos (${s.imageCount})", fmt(ctx, s.images))
                        StorageRow("🎬 Videos (${s.videoCount})", fmt(ctx, s.videos))
                        StorageRow("🎵 Música y audio", fmt(ctx, s.audio))
                        StorageRow("📦 Apps, sistema y otros", fmt(ctx, s.other))
                        StorageRow("✅ Libre", fmt(ctx, s.free))
                    }
                }
            }
            FeatureCard("📷", "Fotos repetidas", "Copias idénticas y fotos parecidas. Te sugiero la mejor de cada grupo.") {
                go(Screen.PHOTOS)
            }
            FeatureCard("🎬", "Videos pesados", "Los videos que más espacio ocupan, del más grande al más pequeño.") {
                go(Screen.VIDEOS)
            }
            FeatureCard("👥", "Contactos repetidos", "Contactos con el mismo número o el mismo nombre.") {
                go(Screen.CONTACTS)
            }
            Text(
                "Todo se analiza dentro de tu teléfono, sin internet. Nada se borra sin que lo confirmes.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
fun StorageRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
        Text(label, Modifier.weight(1f))
        Text(value, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
fun FeatureCard(emoji: String, title: String, desc: String, onClick: () -> Unit) {
    Card(onClick = onClick, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(emoji, fontSize = 32.sp)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Text(desc, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

// ---------------- Comunes ----------------

private val thumbCache = object : LruCache<Uri, Bitmap>(32 * 1024 * 1024) {
    override fun sizeOf(key: Uri, value: Bitmap): Int = value.byteCount
}

@Composable
fun Thumb(uri: Uri, modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    val bmp by produceState<Bitmap?>(thumbCache.get(uri), uri) {
        if (value == null) {
            value = withContext(Dispatchers.IO) {
                runCatching { ctx.contentResolver.loadThumbnail(uri, Size(300, 300), null) }
                    .getOrNull()?.also { thumbCache.put(uri, it) }
            }
        }
    }
    Box(modifier.background(MaterialTheme.colorScheme.surfaceVariant)) {
        bmp?.let {
            Image(it.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        }
    }
}

@Composable
fun BackBar(title: String, back: () -> Unit) {
    TopAppBar(
        title = { Text(title) },
        navigationIcon = {
            IconButton(onClick = back) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Atrás") }
        }
    )
}

@Composable
fun Busy(text: String, progress: Float?) {
    Column(
        Modifier.fillMaxSize().padding(32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        if (progress != null) {
            LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
        } else {
            CircularProgressIndicator()
        }
        Spacer(Modifier.height(16.dp))
        Text(text, textAlign = TextAlign.Center)
    }
}

@Composable
fun StartPrompt(text: String, button: String, onClick: () -> Unit) {
    Column(
        Modifier.fillMaxSize().padding(32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(text, textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyLarge)
        Spacer(Modifier.height(20.dp))
        Button(onClick = onClick) { Text(button) }
    }
}

@Composable
fun EmptyState(text: String, onRetry: () -> Unit) {
    Column(
        Modifier.fillMaxSize().padding(32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text("✨", fontSize = 48.sp)
        Spacer(Modifier.height(8.dp))
        Text(text, textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyLarge)
        Spacer(Modifier.height(16.dp))
        OutlinedButton(onClick = onRetry) { Text("Buscar otra vez") }
    }
}

@Composable
fun TrashBar(text: String, onClick: () -> Unit) {
    Surface(tonalElevation = 3.dp) {
        Button(
            onClick = onClick,
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(16.dp),
            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
        ) {
            Icon(Icons.Default.Delete, null)
            Spacer(Modifier.width(8.dp))
            Text(text)
        }
    }
}

@Composable
fun SelectDot(selected: Boolean, modifier: Modifier = Modifier) {
    Box(
        modifier
            .size(26.dp)
            .clip(CircleShape)
            .background(if (selected) MaterialTheme.colorScheme.error else Color.White.copy(alpha = 0.7f))
            .border(2.dp, Color.White, CircleShape),
        contentAlignment = Alignment.Center
    ) {
        if (selected) Icon(Icons.Default.Check, null, tint = Color.White, modifier = Modifier.size(16.dp))
    }
}

// ---------------- Fotos ----------------

@Composable
fun PhotosScreen(vm: MainViewModel, trash: (Collection<Uri>) -> Unit, back: () -> Unit) {
    val ctx = LocalContext.current
    val groups = vm.photoGroups
    val selected = vm.selectedPhotos
    val selSize = groups.orEmpty().flatMap { it.photos }.filter { it.item.uri in selected }.sumOf { it.item.size }
    Scaffold(
        topBar = { BackBar("Fotos repetidas", back) },
        bottomBar = {
            if (!vm.photoBusy && !groups.isNullOrEmpty() && selected.isNotEmpty()) {
                TrashBar("Mover ${selected.size} a la papelera · ${fmt(ctx, selSize)}") { trash(selected) }
            }
        }
    ) { pad ->
        Box(Modifier.padding(pad).fillMaxSize()) {
            when {
                vm.photoBusy -> Busy(vm.photoStatus.ifEmpty { "Preparando…" }, vm.photoProgress)
                groups == null -> StartPrompt(
                    "Busco copias idénticas y fotos parecidas (ráfagas, fotos casi iguales) y te sugiero cuál guardar.",
                    "Buscar fotos"
                ) { vm.scanPhotos() }
                groups.isEmpty() -> EmptyState("¡Todo limpio! No encontré fotos repetidas.") { vm.scanPhotos() }
                else -> LazyColumn(
                    contentPadding = PaddingValues(12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    item {
                        Text(
                            "${groups.size} grupos. La ⭐ es la que te recomiendo guardar; " +
                                "las marcadas en rojo se moverán a la papelera. Toca una foto para cambiarla.",
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                    items(groups, key = { it.photos.first().item.id }) { g ->
                        PhotoGroupCard(g, selected) { vm.togglePhoto(it) }
                    }
                }
            }
        }
    }
}

@Composable
fun PhotoGroupCard(g: PhotoGroup, selected: Set<Uri>, toggle: (Uri) -> Unit) {
    val ctx = LocalContext.current
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp)) {
            Text(
                if (g.exact) "${g.photos.size} copias idénticas" else "${g.photos.size} fotos parecidas",
                fontWeight = FontWeight.SemiBold
            )
            g.photos.firstOrNull { it.best }?.let {
                if (it.reason.isNotEmpty()) {
                    Text("⭐ ${it.reason}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                }
            }
            Spacer(Modifier.height(8.dp))
            Row(
                Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                g.photos.forEach { p ->
                    val sel = p.item.uri in selected
                    Box(
                        Modifier
                            .size(124.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .clickable { toggle(p.item.uri) }
                    ) {
                        Thumb(p.item.uri, Modifier.fillMaxSize())
                        if (sel) Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.35f)))
                        SelectDot(sel, Modifier.align(Alignment.TopEnd).padding(6.dp))
                        Text(
                            fmt(ctx, p.item.size),
                            Modifier
                                .align(Alignment.TopStart)
                                .padding(6.dp)
                                .background(Color.Black.copy(alpha = 0.55f), RoundedCornerShape(6.dp))
                                .padding(horizontal = 5.dp, vertical = 1.dp),
                            color = Color.White,
                            fontSize = 10.sp
                        )
                        if (p.best) {
                            Text(
                                "⭐ Guardar",
                                Modifier
                                    .align(Alignment.BottomCenter)
                                    .fillMaxWidth()
                                    .background(MaterialTheme.colorScheme.primary)
                                    .padding(vertical = 3.dp),
                                color = MaterialTheme.colorScheme.onPrimary,
                                fontSize = 11.sp,
                                textAlign = TextAlign.Center,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                }
            }
        }
    }
}

// ---------------- Videos ----------------

private fun duration(ms: Long): String {
    val s = ms / 1000
    val h = s / 3600
    val m = (s % 3600) / 60
    val sec = s % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, sec) else "%d:%02d".format(m, sec)
}

@Composable
fun VideosScreen(vm: MainViewModel, trash: (Collection<Uri>) -> Unit, back: () -> Unit) {
    val ctx = LocalContext.current
    LaunchedEffect(Unit) { if (vm.videos == null) vm.loadVideos() }
    val list = vm.videos
    val selected = vm.selectedVideos
    val selSize = list.orEmpty().filter { it.uri in selected }.sumOf { it.size }
    val df = remember { DateFormat.getDateInstance(DateFormat.MEDIUM) }
    Scaffold(
        topBar = { BackBar("Videos pesados", back) },
        bottomBar = {
            if (selected.isNotEmpty()) {
                TrashBar("Mover ${selected.size} a la papelera · ${fmt(ctx, selSize)}") { trash(selected) }
            }
        }
    ) { pad ->
        Box(Modifier.padding(pad).fillMaxSize()) {
            when {
                list == null -> Busy("Buscando videos…", null)
                list.isEmpty() -> EmptyState("No tienes videos de más de 10 MB.") { vm.loadVideos() }
                else -> LazyColumn(contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    item {
                        Text(
                            "${list.size} videos de más de 10 MB · ${fmt(ctx, list.sumOf { it.size })} en total. " +
                                "Marca los que quieras quitar.",
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                    items(list, key = { it.id }) { v ->
                        val sel = v.uri in selected
                        Card(onClick = { vm.toggleVideo(v.uri) }, modifier = Modifier.fillMaxWidth()) {
                            Row(Modifier.padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                Box(Modifier.size(76.dp).clip(RoundedCornerShape(10.dp))) {
                                    Thumb(v.uri, Modifier.fillMaxSize())
                                    Text(
                                        duration(v.duration),
                                        Modifier
                                            .align(Alignment.BottomEnd)
                                            .padding(4.dp)
                                            .background(Color.Black.copy(alpha = 0.6f), RoundedCornerShape(4.dp))
                                            .padding(horizontal = 4.dp),
                                        color = Color.White,
                                        fontSize = 10.sp
                                    )
                                }
                                Spacer(Modifier.width(12.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(fmt(ctx, v.size), fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)
                                    Text(v.name, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
                                    Text(df.format(Date(v.date)), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                Checkbox(checked = sel, onCheckedChange = { vm.toggleVideo(v.uri) })
                            }
                        }
                    }
                }
            }
        }
    }
}

// ---------------- Contactos ----------------

@Composable
fun ContactsScreen(vm: MainViewModel, back: () -> Unit) {
    val ctx = LocalContext.current
    var has by remember { mutableStateOf(Perms.has(ctx, Perms.contacts)) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        has = Perms.has(ctx, Perms.contacts)
    }
    LaunchedEffect(has) { if (has && vm.contactGroups == null) vm.scanContacts() }
    var toDelete by remember { mutableStateOf<ContactInfo?>(null) }
    val groups = vm.contactGroups

    Scaffold(topBar = { BackBar("Contactos repetidos", back) }) { pad ->
        Box(Modifier.padding(pad).fillMaxSize()) {
            when {
                !has -> StartPrompt(
                    "Para buscar contactos repetidos necesito permiso para ver y editar tus contactos.",
                    "Dar permiso"
                ) { launcher.launch(Perms.contacts) }
                vm.contactsBusy -> Busy("Revisando contactos…", null)
                groups == null -> Busy("Revisando contactos…", null)
                groups.isEmpty() -> EmptyState("No encontré contactos repetidos.") { vm.scanContacts() }
                else -> LazyColumn(contentPadding = PaddingValues(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    item {
                        Text(
                            "${groups.size} grupos. Toca un contacto para abrirlo en tu app de Contactos " +
                                "(ahí puedes unirlos), o elimina el que sobra.",
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                    items(groups, key = { it.contacts.first().id }) { g ->
                        Card(Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(12.dp)) {
                                Text(g.reason, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge)
                                g.contacts.forEach { c ->
                                    Row(
                                        Modifier
                                            .fillMaxWidth()
                                            .clickable {
                                                runCatching {
                                                    ctx.startActivity(Intent(Intent.ACTION_VIEW, Scanner.contactUri(c)))
                                                }
                                            }
                                            .padding(vertical = 6.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Column(Modifier.weight(1f)) {
                                            Text(c.name, fontWeight = FontWeight.SemiBold)
                                            Text(c.numbers.joinToString(" · "), style = MaterialTheme.typography.bodySmall)
                                        }
                                        IconButton(onClick = { toDelete = c }) {
                                            Icon(Icons.Default.Delete, "Eliminar", tint = MaterialTheme.colorScheme.error)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    toDelete?.let { c ->
        AlertDialog(
            onDismissRequest = { toDelete = null },
            title = { Text("¿Eliminar contacto?") },
            text = {
                Text(
                    "Se eliminará \"${c.name}\" (${c.numbers.joinToString()}). Si está guardado en tu cuenta " +
                        "de Google, también se borrará allí. Esto no se puede deshacer."
                )
            },
            confirmButton = {
                TextButton(onClick = { vm.deleteContact(c); toDelete = null }) {
                    Text("Eliminar", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = { toDelete = null }) { Text("Cancelar") } }
        )
    }
}
