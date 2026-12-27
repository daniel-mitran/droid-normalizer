package it.mitran.droidnormalizer

import android.Manifest
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.roundToInt

private val Amber = Color(0xFFF2B84B)
private val Teal = Color(0xFF7FB7BE)
private val Red = Color(0xFFFF8A7A)

private val Scheme = darkColorScheme(
    primary = Amber, onPrimary = Color(0xFF2A1C00),
    primaryContainer = Color(0xFF4A3510), onPrimaryContainer = Color(0xFFFFE0A6),
    secondary = Teal, onSecondary = Color(0xFF05262B),
    secondaryContainer = Color(0xFF1F474F), onSecondaryContainer = Color(0xFFD5EEF1),
    background = Color(0xFF0C1F24), onBackground = Color(0xFFE6EFF0),
    surface = Color(0xFF0C1F24), onSurface = Color(0xFFE6EFF0),
    surfaceVariant = Color(0xFF17343B), onSurfaceVariant = Color(0xFFA9C0C4),
    surfaceContainerHigh = Color(0xFF17343B),
    surfaceContainerHighest = Color(0xFF1F424A),
    outline = Color(0xFF5F7F85), outlineVariant = Color(0xFF274A52),
    error = Red,
)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val bar = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        enableEdgeToEdge(bar, bar)
        setContent { MaterialTheme(colorScheme = Scheme) { Screen() } }
    }
}

private val bitrates = listOf(0 to "Ca originalul", 192 to "192", 256 to "256", 320 to "320")

@Composable
private fun Screen() {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("settings", Context.MODE_PRIVATE) }
    val job by Job.state.collectAsStateWithLifecycle()

    var folder by remember { mutableStateOf(prefs.getString("folder", null)?.let(Uri::parse)) }
    var recursive by remember { mutableStateOf(prefs.getBoolean("recursive", true)) }
    var target by remember { mutableFloatStateOf(prefs.getFloat("target", -14f)) }
    var bitrate by remember { mutableIntStateOf(prefs.getInt("bitrate", 0)) }
    var error by remember { mutableStateOf<String?>(null) }
    var scanning by remember { mutableStateOf(false) }
    var rescan by remember { mutableIntStateOf(0) }
    var confirm by rememberSaveable { mutableStateOf(false) }

    // Finish any overwrite that was interrupted, then (re)read the folder.
    LaunchedEffect(folder, recursive, rescan) {
        if (Job.state.value.running) return@LaunchedEffect
        if (rescan == 0 && Job.state.value.items.isNotEmpty()) return@LaunchedEffect   // keep results after rotation
        scanning = true
        error = null
        try {
            val stuck = withContext(Dispatchers.IO) { SafeOverwrite(context).recover() }
            val files = folder?.let { withContext(Dispatchers.IO) { Folder.list(context.contentResolver, it, recursive) } }
            Job.state.value = JobState(
                items = files.orEmpty().map { Item(it) },
                notice = if (stuck > 0) "$stuck fișiere dintr-o rulare întreruptă așteaptă încă să fie scrise la loc. " +
                    "Reconectează cardul sau alege din nou folderul lor." else null,
            )
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Job.state.value = JobState()
            error = "Nu mai am acces la folder. Alege-l din nou."
        } finally {
            scanning = false
        }
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null && !Job.state.value.running) {
            context.contentResolver.takePersistableUriPermission(
                uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
            )
            prefs.edit().putString("folder", uri.toString()).apply()
            folder = uri
            rescan++
        }
    }
    val begin = {
        val files = Job.state.value.items.map { it.file }
        if (files.isNotEmpty() && !Job.state.value.running) NormalizerService.start(context, files, target, bitrate)
    }
    val notifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { begin() }

    val waiting = job.items.isNotEmpty() && job.items.all { it.status == Status.WAITING }

    Scaffold(
        bottomBar = {
            BottomBar(
                job = job, ready = waiting && !scanning,
                onStart = { confirm = true },
                onStop = { Job.cancel = true; Job.state.update { it.copy(notice = "Se oprește…") } },
                onAgain = { rescan++ },
            )
        },
    ) { pad ->
        LazyColumn(
            Modifier.fillMaxSize().padding(pad),
            contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 24.dp),
        ) {
            item {
                Text("Droid Normalizer", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(20.dp))
                FolderRow(folder, enabled = !job.running) { picker.launch(folder) }
                Row(
                    Modifier.fillMaxWidth().toggleable(recursive, enabled = !job.running, role = Role.Switch) {
                        recursive = it; prefs.edit().putBoolean("recursive", it).apply(); rescan++
                    }.padding(vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Include subfolderele", Modifier.weight(1f))
                    Switch(recursive, onCheckedChange = null, enabled = !job.running)
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                TargetPicker(target, enabled = !job.running) {
                    target = it; prefs.edit().putFloat("target", it).apply()
                }
                Text("Bitrate (kbps)", style = MaterialTheme.typography.titleSmall)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    bitrates.forEach { (value, label) ->
                        FilterChip(
                            selected = bitrate == value, enabled = !job.running,
                            onClick = { bitrate = value; prefs.edit().putInt("bitrate", value).apply() },
                            label = { Text(label, maxLines = 1) },
                        )
                    }
                }
                Spacer(Modifier.height(12.dp))
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                (error ?: job.notice)?.let {
                    Text(it, Modifier.padding(top = 16.dp), color = if (error != null) Red else Amber)
                }
                val line = when {
                    scanning -> "Caut fișiere MP3…"
                    folder == null -> "Alege folderul cu muzică pentru a începe."
                    error != null -> null
                    job.items.isEmpty() -> "Niciun fișier MP3 în acest folder."
                    waiting -> "${job.items.size} fișiere MP3 · ${job.items.sumOf { it.file.size } / 1_000_000} MB"
                    else -> NormalizerService.summary(job)
                }
                if (line != null) Text(
                    line, Modifier.padding(top = 16.dp, bottom = 8.dp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            itemsIndexed(job.items) { _, item -> FileRow(item) }
        }
    }

    if (confirm) AlertDialog(
        onDismissRequest = { confirm = false },
        title = { Text("Suprascriu ${job.items.size} fișiere?") },
        text = {
            Text(
                "Originalele vor fi înlocuite definitiv cu versiunile normalizate la ${lufs(target)} LUFS. " +
                    "Dacă vrei să le păstrezi, fă întâi o copie a folderului.",
            )
        },
        confirmButton = {
            TextButton(onClick = {
                confirm = false
                if (Build.VERSION.SDK_INT >= 33) notifications.launch(Manifest.permission.POST_NOTIFICATIONS) else begin()
            }) { Text("Suprascrie") }
        },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text("Renunță") } },
    )
}

private fun lufs(v: Float) = String.format(Locale("ro"), if (v % 1f == 0f) "%.0f" else "%.1f", v)

@Composable
private fun FolderRow(folder: Uri?, enabled: Boolean, onPick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .clickable(enabled = enabled, role = Role.Button, onClick = onPick)
            .padding(horizontal = 16.dp, vertical = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text("Folder", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(
                folder?.let(Folder::name) ?: "Neales",
                style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(12.dp))
        Text(
            if (folder == null) "Alege" else "Schimbă", fontWeight = FontWeight.SemiBold,
            color = if (enabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
        )
    }
}

@Composable
private fun TargetPicker(value: Float, enabled: Boolean, onChange: (Float) -> Unit) {
    Column(Modifier.padding(vertical = 16.dp)) {
        Row(verticalAlignment = Alignment.Bottom) {
            Text("Nivel țintă", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
            Text("${lufs(value)} LUFS", style = MaterialTheme.typography.titleLarge, color = Amber)
        }
        Slider(
            value, { onChange((it * 2).roundToInt() / 2f) }, enabled = enabled,
            valueRange = -24f..-8f, steps = 31,
            colors = SliderDefaults.colors(activeTickColor = Color.Transparent, inactiveTickColor = Color.Transparent),
        )
        Text(
            when {
                value <= -22f -> "Nivel de broadcast (EBU R128)"
                value < -15f -> "Mai încet, cu dinamică mare"
                value <= -13f -> "Nivel tipic de streaming"
                value <= -10.5f -> "Tare; vârfurile vor fi limitate des"
                else -> "Foarte tare; limitare puternică, se poate auzi"
            },
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun FileRow(item: Item) {
    Column(Modifier.fillMaxWidth().padding(vertical = 10.dp)) {
        Text(item.file.path, maxLines = 1, overflow = TextOverflow.Ellipsis)
        when (item.status) {
            Status.WAITING -> {}
            Status.WORKING -> LinearProgressIndicator(
                progress = { item.progress },
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                trackColor = MaterialTheme.colorScheme.outlineVariant,
            )
            else -> Text(
                item.detail, style = MaterialTheme.typography.bodySmall,
                color = when (item.status) {
                    Status.DONE -> Teal
                    Status.FAILED -> Red
                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                },
            )
        }
    }
}

@Composable
private fun BottomBar(job: JobState, ready: Boolean, onStart: () -> Unit, onStop: () -> Unit, onAgain: () -> Unit) {
    val done = !job.running && job.finished > 0
    Surface(color = MaterialTheme.colorScheme.surfaceVariant) {
        Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 20.dp, vertical = 12.dp)) {
            if (job.running) {
                Text("${job.finished} din ${job.items.size} fișiere · ${(job.progress * 100).toInt()}%")
                LinearProgressIndicator(
                    progress = { job.progress },
                    modifier = Modifier.fillMaxWidth().padding(vertical = 10.dp),
                    trackColor = MaterialTheme.colorScheme.outlineVariant,
                )
            }
            val size = Modifier.fillMaxWidth().height(52.dp)
            when {
                job.running -> OutlinedButton(onStop, size) { Text("Oprește") }
                done -> Button(onAgain, size) { Text("Recitește folderul") }
                else -> Button(onStart, size, enabled = ready) {
                    Text(if (job.items.isEmpty()) "Normalizează" else "Normalizează ${job.items.size} fișiere")
                }
            }
        }
    }
}
