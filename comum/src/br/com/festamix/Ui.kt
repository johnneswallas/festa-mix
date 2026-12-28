package br.com.festamix

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val DeckA = Color(0xFFFF7A45)
private val DeckB = Color(0xFF35C9C0)
private val Colors = darkColorScheme(
    primary = DeckA, onPrimary = Color(0xFF2A0F04), secondary = DeckB,
    background = Color(0xFF15121C), surface = Color(0xFF15121C), surfaceVariant = Color(0xFF241F2F),
    onBackground = Color(0xFFF1EDF7), onSurface = Color(0xFFF1EDF7), onSurfaceVariant = Color(0xFFB8B0C6),
)

private fun clock(ms: Long): String {
    val s = ms.coerceAtLeast(0) / 1000
    return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
}

/** Em janela larga (PC, tablet) o mixer e a fila ficam ao lado da busca; no celular, em abas. */
@Composable
fun FestaApp(engine: MixEngine, keyboardOpen: Boolean = false) = MaterialTheme(colorScheme = Colors) {
    val snack = remember { SnackbarHostState() }
    LaunchedEffect(engine.message) { engine.message?.let { snack.showSnackbar(it); engine.message = null } }
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var query by rememberSaveable { mutableStateOf("") }
    var songs by rememberSaveable { mutableStateOf(true) }
    val search = remember { SearchState() }

    Scaffold(snackbarHost = { SnackbarHost(snack) }) { pad ->
        BoxWithConstraints(Modifier.padding(pad).consumeWindowInsets(pad).imePadding().fillMaxSize()) {
            val wide = maxWidth >= 840.dp
            val names = if (wide) listOf("Buscar", "Ajustes") else listOf("Buscar", "Fila (${engine.queue.size})", "Ajustes")
            val shown = tab.coerceAtMost(names.lastIndex)
            val panel: @Composable () -> Unit = {
                PrimaryTabRow(shown, containerColor = MaterialTheme.colorScheme.background) {
                    names.forEachIndexed { i, s -> Tab(shown == i, { tab = i }, text = { Text(s) }) }
                }
                when {
                    shown == 0 -> SearchTab(engine, search, query, { query = it }, songs, { songs = it })
                    !wide && shown == 1 -> QueueTab(engine)
                    else -> SettingsTab(engine.store)
                }
            }
            if (wide) Row(Modifier.fillMaxSize()) {
                Column(Modifier.weight(1.15f).fillMaxHeight()) { Mixer(engine, 150.dp); QueueTab(engine) }
                VerticalDivider()
                Column(Modifier.weight(1f).fillMaxHeight()) { panel() }
            } else Column(Modifier.fillMaxSize()) {
                // Com o teclado aberto, os decks somem para sobrar espaço aos resultados.
                if (!keyboardOpen) Mixer(engine, 72.dp)
                panel()
            }
        }
    }
}

@Composable
private fun Mixer(engine: MixEngine, cover: Dp) = Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        DeckCard(engine, 0, cover, Modifier.weight(1f))
        DeckCard(engine, 1, cover, Modifier.weight(1f))
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("A", color = DeckA, fontWeight = FontWeight.Bold)
        Slider(
            engine.fader, engine::dragFader, onValueChangeFinished = engine::releaseFader,
            modifier = Modifier.weight(1f).padding(horizontal = 10.dp).semantics { contentDescription = "Crossfader entre os decks A e B" },
            colors = SliderDefaults.colors(thumbColor = Color.White, activeTrackColor = DeckB, inactiveTrackColor = DeckA),
        )
        Text("B", color = DeckB, fontWeight = FontWeight.Bold)
    }
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Button({ if (engine.playing) engine.pause() else engine.play() }, Modifier.weight(1f)) { Text(if (engine.playing) "Pausar" else "Tocar") }
        OutlinedButton(engine::mixNow, Modifier.weight(1f), enabled = !engine.mixing) { Text(if (engine.mixing) "Mixando…" else "Mixar agora") }
    }
}

@Composable
private fun DeckCard(engine: MixEngine, index: Int, cover: Dp, modifier: Modifier) {
    val deck = engine.decks[index]
    val color = if (index == 0) DeckA else DeckB
    val live = engine.active == index
    val shape = RoundedCornerShape(12.dp)
    var drag by remember(deck.track) { mutableStateOf<Float?>(null) }
    Column(
        modifier.clip(shape).background(MaterialTheme.colorScheme.surfaceVariant)
            .border(2.dp, if (live && deck.track != null) color else Color.Transparent, shape).padding(10.dp),
    ) {
        val label = when {
            deck.track == null -> "Vazio"
            deck.status == DeckStatus.LOADING -> "Carregando…"
            live -> if (engine.playing) "Tocando" else "Pausado"
            deck.started -> "Entrando"
            else -> "Próxima"
        }
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.height(28.dp)) {
            Text("${"AB"[index]}  $label", Modifier.weight(1f), color = color, style = MaterialTheme.typography.labelLarge, maxLines = 1)
            if (!live && deck.track != null && !deck.started) {
                TextButton(engine::eject, contentPadding = PaddingValues(horizontal = 6.dp)) { Text("Tirar", style = MaterialTheme.typography.labelMedium) }
            }
        }
        AsyncImage(
            deck.track?.thumb, null, contentScale = ContentScale.Fit,
            modifier = Modifier.padding(vertical = 6.dp).fillMaxWidth().height(cover).clip(RoundedCornerShape(8.dp)).background(Color(0xFF15121C)),
        )
        Text(deck.track?.title ?: "Adicione uma música", maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodyMedium)
        Slider(
            drag ?: if (deck.duration > 0) (deck.position.toFloat() / deck.duration).coerceIn(0f, 1f) else 0f,
            { drag = it }, enabled = deck.status == DeckStatus.READY,
            onValueChangeFinished = { drag?.let { deck.seek((it * deck.duration).toLong()) }; drag = null },
            colors = SliderDefaults.colors(thumbColor = color, activeTrackColor = color),
            modifier = Modifier.height(32.dp).semantics { contentDescription = "Posição da música no deck ${"AB"[index]}" },
        )
        Text("${clock(deck.position)} / ${clock(deck.duration)}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

private class SearchState {
    var results by mutableStateOf<List<Track>>(emptyList())
    var busy by mutableStateOf(false)
    var note by mutableStateOf("Busque uma música, artista ou estilo.")
    var job: Job? = null
}

@Composable
private fun SearchTab(engine: MixEngine, s: SearchState, query: String, onQuery: (String) -> Unit, songs: Boolean, onSongs: (Boolean) -> Unit) {
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    fun go(onlySongs: Boolean) {
        if (query.isBlank()) return
        s.job?.cancel()
        s.job = scope.launch {
            s.busy = true
            try {
                s.results = withContext(Dispatchers.IO) { YouTube.search(query.trim(), onlySongs) }
                s.note = "Nada encontrado para \"$query\"."
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                s.results = emptyList()
                s.note = "A busca falhou. Confira a internet e tente de novo."
            } finally { s.busy = false }
        }
    }
    Column(Modifier.padding(horizontal = 12.dp)) {
        OutlinedTextField(
            query, onQuery, Modifier.fillMaxWidth().padding(top = 8.dp), singleLine = true, label = { Text("Buscar no YouTube") },
            trailingIcon = { TextButton({ focus.clearFocus(); go(songs) }) { Text("Buscar") } },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search), keyboardActions = KeyboardActions(onSearch = { focus.clearFocus(); go(songs) }),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(songs, { onSongs(true); go(true) }, { Text("Músicas") })
            FilterChip(!songs, { onSongs(false); go(false) }, { Text("Vídeos e remixes") })
        }
        if (s.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (s.results.isEmpty() && !s.busy) Text(s.note, Modifier.padding(vertical = 16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
        LazyColumn(contentPadding = PaddingValues(bottom = 16.dp)) {
            items(s.results, key = { it.id }) { t ->
                val queued = engine.queue.any { it.id == t.id } || engine.decks.any { it.track?.id == t.id }
                TrackRow(t) {
                    TextButton({ engine.addNext(t) }) { Text("Próxima") }
                    FilledTonalButton({ engine.add(t) }, contentPadding = PaddingValues(horizontal = 12.dp)) { Text(if (queued) "Na fila +" else "+ Fila") }
                }
            }
        }
    }
}

@Composable
private fun TrackRow(t: Track, actions: @Composable RowScope.() -> Unit) = Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
    AsyncImage(t.thumb, null, contentScale = ContentScale.Crop, modifier = Modifier.size(48.dp).clip(RoundedCornerShape(6.dp)))
    Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
        Text(t.title, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
        Text("${clock(t.seconds * 1000)} · ${t.artist}", maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    actions()
}

@Composable
private fun QueueTab(engine: MixEngine) = LazyColumn(contentPadding = PaddingValues(12.dp)) {
    if (engine.queue.isEmpty()) {
        item { Text("A fila está vazia. As músicas dos decks A e B não aparecem aqui.", color = MaterialTheme.colorScheme.onSurfaceVariant) }
    } else {
        item {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("${engine.queue.size} na fila · ${clock(engine.queue.sumOf { it.seconds.coerceAtLeast(0) } * 1000)}", Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurfaceVariant)
                TextButton(engine::clearQueue) { Text("Limpar") }
            }
        }
    }
    itemsIndexed(engine.queue) { i, t ->
        TrackRow(t) {
            Small("▲", "Subir ${t.title}", i > 0) { engine.move(i, -1) }
            Small("▼", "Descer ${t.title}", i < engine.queue.lastIndex) { engine.move(i, 1) }
            Small("1º", "Tocar ${t.title} em seguida") { engine.promote(i) }
            Small("✕", "Remover ${t.title}") { engine.removeAt(i) }
        }
    }
}

@Composable
private fun Small(symbol: String, description: String, enabled: Boolean = true, onClick: () -> Unit) =
    IconButton(onClick, Modifier.size(40.dp).semantics { contentDescription = description }, enabled) { Text(symbol) }

@Composable
private fun SettingsTab(store: Store) = Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
    Column {
        Text("Tempo de passagem: ${store.fadeSeconds.toInt()} s")
        Slider(store.fadeSeconds, { store.fade(it) }, valueRange = 2f..15f, steps = 12)
    }
    Option("Pular propaganda dentro do vídeo", "Patrocínios, autopromoção e pedidos de inscrição", store.skipAds, store::ads)
    Option("Ir direto à música", "Pula introdução, falação e encerramento", store.skipTalk, store::talk)
    Text(
        "Os pulos usam marcações da comunidade SponsorBlock e só funcionam em vídeos já marcados. Mudanças valem para as próximas músicas carregadas.",
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun Option(title: String, detail: String, on: Boolean, set: (Boolean) -> Unit) = Row(verticalAlignment = Alignment.CenterVertically) {
    Column(Modifier.weight(1f).padding(end = 12.dp)) {
        Text(title)
        Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    Switch(on, set)
}
