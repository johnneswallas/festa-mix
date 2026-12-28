package br.com.festamix

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.ripple.RippleAlpha
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import coil3.compose.AsyncImage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

private val DeckA = Color(0xFFFF7A45)
private val DeckB = Color(0xFF35C9C0)
private val CommunityCut = Color(0xFFFFD54A)
private val MyCut = Color(0xFFFFFFFF)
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
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FestaApp(engine: MixEngine, keyboardOpen: Boolean = false, firstTab: Int = 0, keys: KeyNav? = null) = MaterialTheme(colorScheme = Colors) {
    // Realce forte no item escolhido, para quem navega pelas setas.
    CompositionLocalProvider(LocalRippleConfiguration provides RippleConfiguration(rippleAlpha = RippleAlpha(0.16f, 0.45f, 0.08f, 0.12f))) { FestaScreen(engine, keyboardOpen, firstTab, keys) }
}

/** Setas e Enter no PC. Nulo no celular. */
class KeyNav {
    internal val search = FocusRequester()

    /** Nada estava selecionado: a primeira seta seleciona a busca. */
    fun recover(e: KeyEvent): Boolean {
        if (e.type != KeyEventType.KeyDown || e.key !in ARROWS) return false
        return runCatching { search.requestFocus() }.isSuccess
    }

    internal companion object { val ARROWS = setOf(Key.DirectionUp, Key.DirectionDown, Key.DirectionLeft, Key.DirectionRight) }
}

private fun Modifier.arrows(focus: FocusManager) = this
    .onPreviewKeyEvent {
        when {
            it.type != KeyEventType.KeyDown -> false
            it.key == Key.DirectionUp -> { focus.moveFocus(FocusDirection.Up); true }
            it.key == Key.DirectionDown -> { focus.moveFocus(FocusDirection.Down); true }
            else -> false
        }
    }
    // Esquerda e direita só mudam de item se um controle ou o texto não as usou antes.
    .onKeyEvent {
        when {
            it.type != KeyEventType.KeyDown -> false
            it.key == Key.DirectionLeft -> focus.moveFocus(FocusDirection.Left)
            it.key == Key.DirectionRight -> focus.moveFocus(FocusDirection.Right)
            else -> false
        }
    }

/** Controle deslizante que também responde às setas e, com [wheel], à rodinha do mouse. */
@Composable
private fun Adjust(
    value: Float, onChange: (Float) -> Unit, range: ClosedFloatingPointRange<Float>, step: Float, label: String,
    modifier: Modifier = Modifier, onDone: () -> Unit = {}, enabled: Boolean = true, wheel: Boolean = false, colors: SliderColors = SliderDefaults.colors(),
) {
    var focused by remember { mutableStateOf(false) }
    val move by rememberUpdatedState { up: Boolean -> onChange((value + if (up) step else -step).coerceIn(range)); onDone() }
    Slider(
        value, onChange, enabled = enabled, valueRange = range, onValueChangeFinished = onDone, colors = colors,
        modifier = modifier.semantics { contentDescription = label }
            .onFocusChanged { focused = it.hasFocus }
            .border(2.dp, if (focused) Color.White else Color.Transparent, RoundedCornerShape(8.dp))
            .onPreviewKeyEvent {
                val side = it.key == Key.DirectionLeft || it.key == Key.DirectionRight
                if (side && enabled && it.type == KeyEventType.KeyDown) move(it.key == Key.DirectionRight)
                side
            }
            .then(if (!wheel) Modifier else Modifier.pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        val e = awaitPointerEvent()
                        val y = if (e.type == PointerEventType.Scroll) e.changes.first().scrollDelta.y else 0f
                        if (y != 0f) { move(y < 0); e.changes.forEach { it.consume() } }
                    }
                }
            }),
    )
}

@Composable
private fun FestaScreen(engine: MixEngine, keyboardOpen: Boolean, firstTab: Int, keys: KeyNav?) {
    val focus = LocalFocusManager.current
    LaunchedEffect(keys) { if (keys != null && firstTab == 0) runCatching { keys.search.requestFocus() } }
    val snack = remember { SnackbarHostState() }
    LaunchedEffect(engine.message) { engine.message?.let { snack.showSnackbar(it); engine.dismiss() } }
    var tab by rememberSaveable { mutableIntStateOf(firstTab) }
    var query by rememberSaveable { mutableStateOf("") }
    var songs by rememberSaveable { mutableStateOf(true) }
    val search = remember { SearchState() }

    Scaffold(snackbarHost = { SnackbarHost(snack) }) { pad ->
        BoxWithConstraints((if (keys != null) Modifier.arrows(focus) else Modifier).padding(pad).consumeWindowInsets(pad).imePadding().fillMaxSize()) {
            val wide = maxWidth >= 840.dp
            val names = listOfNotNull("Buscar", if (wide) null else "Fila (${engine.queue.size})", "Equalizador", "Ajustes")
            val shown = tab.coerceAtMost(names.lastIndex)
            val panel: @Composable () -> Unit = {
                PrimaryTabRow(shown, containerColor = MaterialTheme.colorScheme.background) {
                    names.forEachIndexed { i, s -> Tab(shown == i, { tab = i }, text = { Text(s, maxLines = 1, softWrap = false, style = if (wide) MaterialTheme.typography.titleSmall else MaterialTheme.typography.labelMedium) }) }
                }
                when {
                    shown == 0 -> SearchTab(engine, search, keys, query, { query = it }, songs, { songs = it })
                    !wide && shown == 1 -> QueueTab(engine, false, keys != null)
                    names[shown] == "Equalizador" -> SoundTab(engine.store)
                    else -> SettingsTab(engine)
                }
            }
            if (wide) Row(Modifier.fillMaxSize()) {
                Column(Modifier.weight(1.15f).fillMaxHeight()) { Mixer(engine, 150.dp); QueueTab(engine, true, keys != null) }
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
        Adjust(
            engine.fader, engine::dragFader, 0f..1f, 0.05f, "Crossfader entre os decks A e B", Modifier.weight(1f).padding(horizontal = 10.dp), engine::releaseFader,
            colors = SliderDefaults.colors(thumbColor = Color.White, activeTrackColor = DeckB, inactiveTrackColor = DeckA),
        )
        Text("B", color = DeckB, fontWeight = FontWeight.Bold)
    }
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Button({ if (engine.playing) engine.pause() else engine.play() }, Modifier.weight(1f)) { Text(if (engine.playing) "Pausar" else "Tocar") }
        OutlinedButton(engine::mixNow, Modifier.weight(1f), enabled = !engine.mixing && !engine.waiting) {
            Text(if (engine.mixing) "Mixando…" else if (engine.waiting) "Preparando…" else "Mixar agora")
        }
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
            deck.preparing -> "Carregando…"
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
        Box {
            Adjust(
                drag ?: if (deck.duration > 0) (deck.shown.toFloat() / deck.duration).coerceIn(0f, 1f) else 0f,
                { drag = it }, 0f..1f, if (deck.duration > 0) (5_000f / deck.duration).coerceAtMost(1f) else 0f, "Posição da música no deck ${"AB"[index]}",
                Modifier.height(32.dp), { drag?.let { deck.seek((it * deck.duration).toLong()) }; drag = null }, deck.status == DeckStatus.READY,
                colors = SliderDefaults.colors(thumbColor = color, activeTrackColor = color),
            )
            CutMarks(deck.marks, deck.duration, Modifier.matchParentSize())
        }
        Text("${clock(deck.shown)} / ${clock(deck.duration)}${deck.marks.end?.let { " · sai em ${clock(it.ms)}" } ?: ""}", maxLines = 1, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** Bolinhas onde a música começa e termina, e faixa escura nos trechos pulados no meio. Só desenho: não recebe clique. */
@Composable
private fun CutMarks(marks: Marks, duration: Long, modifier: Modifier) = Canvas(modifier) {
    if (duration <= 0) return@Canvas
    val inset = 2.dp.toPx()
    fun x(ms: Long) = inset + (size.width - 2 * inset) * (ms.toFloat() / duration).coerceIn(0f, 1f)
    val y = size.height / 2
    marks.skips.forEach {
        drawLine(Color(0xFF15121C), Offset(x(it.start), y), Offset(maxOf(x(it.end), x(it.start) + 2.dp.toPx()), y), 16.dp.toPx())
        drawLine(CommunityCut, Offset(x(it.start), y), Offset(maxOf(x(it.end), x(it.start) + 2.dp.toPx()), y), 4.dp.toPx())
    }
    listOfNotNull(marks.start, marks.end).forEach {
        val at = Offset(x(it.ms), y)
        drawCircle(Color(0xFF15121C), 6.5.dp.toPx(), at)
        drawCircle(if (it.community) CommunityCut else MyCut, 4.5.dp.toPx(), at)
    }
}

private class SearchState {
    var results by mutableStateOf<List<Track>>(emptyList())
    var busy by mutableStateOf(false)
    var note by mutableStateOf("Busque uma música, artista ou estilo.")
    var ask by mutableStateOf<Link?>(null)
    var job: Job? = null
}

@Composable
private fun SearchTab(engine: MixEngine, s: SearchState, keys: KeyNav?, query: String, onQuery: (String) -> Unit, songs: Boolean, onSongs: (Boolean) -> Unit) {
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    fun addPlaylist(link: Link) {
        s.ask = null
        s.job?.cancel()
        s.job = scope.launch {
            s.busy = true
            s.results = emptyList()
            var total = 0
            var repeated = 0
            try {
                // Página por página: as primeiras músicas já entram enquanto o resto é lido.
                val pages = Channel<List<Track>>(Channel.UNLIMITED)
                launch(Dispatchers.IO) { try { YouTube.playlist(link) { pages.trySend(it); ensureActive() }; pages.close() } catch (e: Exception) { pages.close(e) } }
                for (page in pages) { val n = engine.addAll(page); total += n; repeated += page.size - n; s.note = "$total músicas na fila…" }
                val skipped = if (repeated > 0) " $repeated já estavam lá e ficaram de fora." else ""
                s.note = if (total + repeated == 0) "A playlist está vazia." else "$total músicas da playlist entraram na fila.$skipped"
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                s.note = if (total > 0) "A leitura parou no meio: $total músicas entraram na fila." else "Não consegui abrir a playlist. Ela pode ser privada, ou a internet falhou."
            } finally { s.busy = false }
        }
    }
    fun openVideo(id: String) {
        s.ask = null
        s.job?.cancel()
        s.job = scope.launch {
            s.busy = true
            try { s.results = listOf(withContext(Dispatchers.IO) { YouTube.track(id) }) }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { s.results = emptyList(); s.note = "Não consegui abrir esse link." }
            finally { s.busy = false }
        }
    }
    fun go(onlySongs: Boolean) {
        if (query.isBlank()) return
        val link = Link.parse(query)
        if (link != null) {
            when {
                link.video != null && link.list != null -> s.ask = link
                link.list != null -> addPlaylist(link)
                link.video != null -> openVideo(link.video)
                else -> { s.results = emptyList(); s.note = "Esse link não é de música nem de playlist." }
            }
            return
        }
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
    s.ask?.let { link ->
        AlertDialog(
            { s.ask = null }, title = { Text("Esse link tem uma playlist") }, text = { Text("O que você quer adicionar?") },
            confirmButton = { TextButton({ addPlaylist(link) }) { Text("Playlist inteira") } },
            dismissButton = { TextButton({ openVideo(link.video!!) }) { Text("Só a música") } },
        )
    }
    Column(Modifier.padding(horizontal = 12.dp)) {
        OutlinedTextField(
            query, onQuery, (if (keys != null) Modifier.focusRequester(keys.search) else Modifier).fillMaxWidth().padding(top = 8.dp), singleLine = true, label = { Text("Buscar ou colar link do YouTube") },
            trailingIcon = { TextButton({ if (keys == null) focus.clearFocus(); go(songs) }) { Text("Buscar") } },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search), keyboardActions = KeyboardActions(onSearch = { if (keys == null) focus.clearFocus(); go(songs) }),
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
                    val asking = engine.again == t.id
                    FilledTonalButton(
                        { engine.add(t) }, contentPadding = PaddingValues(horizontal = 12.dp),
                        colors = if (asking) ButtonDefaults.buttonColors() else ButtonDefaults.filledTonalButtonColors(),
                    ) { Text(if (asking) "Repetir?" else if (queued) "✓ Na fila" else "+ Fila") }
                }
            }
        }
    }
}

@Composable
private fun TrackRow(t: Track, modifier: Modifier = Modifier, number: Int? = null, actions: @Composable RowScope.() -> Unit) = Row(modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
    if (number != null) Text("$number", Modifier.width(34.dp).padding(end = 8.dp), textAlign = TextAlign.End, maxLines = 1, softWrap = false, color = DeckA, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelLarge)
    AsyncImage(t.thumb, null, contentScale = ContentScale.Crop, modifier = Modifier.size(48.dp).clip(RoundedCornerShape(6.dp)))
    Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
        Text(t.title, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
        Text("${clock(t.seconds * 1000)} · ${t.artist}", maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    actions()
}

/** Arrastar para mudar a ordem. As músicas são achadas pelo uid, porque a fila anda sozinha durante a festa. */
private class DragState(val engine: MixEngine, val list: LazyListState) {
    var uid by mutableStateOf<Long?>(null)
    var dy by mutableFloatStateOf(0f)

    fun by(delta: Float) { dy += delta; settle() }

    fun settle() {
        val from = engine.queue.indexOfFirst { it.uid == uid }
        val rows = list.layoutInfo.visibleItemsInfo.filter { it.key is Long }
        val me = rows.firstOrNull { it.key == uid } ?: return
        // A tela ainda não mostrou a última troca: espera, para não trocar duas vezes.
        if (from < 0 || me.index - HEADER != from) return
        val middle = me.offset + dy + me.size / 2
        val over = rows.firstOrNull { it.key != uid && middle > it.offset && middle < it.offset + it.size } ?: return
        // Sem isto a lista rola junto quando a primeira linha visível muda.
        val first = list.firstVisibleItemIndex
        if (me.index == first || over.index == first) list.requestScrollToItem(first, list.firstVisibleItemScrollOffset)
        engine.drag(from, over.index - HEADER)
        dy += me.offset - if (over.index > me.index) over.offset + over.size - me.size else over.offset
    }

    fun end() { if (uid != null) engine.dropped(); uid = null; dy = 0f }

    /** Perto da borda, a lista rola enquanto a pessoa segura. */
    suspend fun edges() {
        while (uid != null) {
            withFrameNanos { }
            val info = list.layoutInfo
            val me = info.visibleItemsInfo.firstOrNull { it.key == uid } ?: if (engine.queue.none { it.uid == uid }) { uid = null; break } else continue
            val top = me.offset + dy
            val step = if (top < info.viewportStartOffset) -10f else if (top + me.size > info.viewportEndOffset) 10f else 0f
            if (step != 0f) by(list.scrollBy(step))
        }
    }

    companion object { const val HEADER = 1 }
}

@Composable
private fun QueueTab(engine: MixEngine, wide: Boolean, mouse: Boolean) {
    val list = rememberLazyListState()
    val drag = remember { DragState(engine, list) }
    LaunchedEffect(drag.uid) { drag.edges() }
    LazyColumn(state = list, contentPadding = PaddingValues(12.dp)) {
        item(key = "topo") {
            if (engine.queue.isEmpty()) Text("A fila está vazia. As músicas dos decks A e B não aparecem aqui.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            else Row(verticalAlignment = Alignment.CenterVertically) {
                Text("${engine.queue.size} na fila · ${clock(engine.queue.sumOf { it.seconds.coerceAtLeast(0) } * 1000)} · arraste para mudar a ordem", Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                TextButton(engine::clearQueue) { Text("Limpar") }
            }
        }
        itemsIndexed(engine.queue, key = { _, t -> t.uid }) { i, t ->
            val held = drag.uid == t.uid
            val grip = Modifier.pointerInput(t.uid) {
                detectDragGestures({ drag.dy = 0f; drag.uid = t.uid }, drag::end, drag::end) { c, d -> c.consume(); drag.by(d.y) }
            }
            // Com o mouse, arrasta pela linha toda; no toque, só pela alça, para a lista poder rolar.
            TrackRow(
                t, (if (held) Modifier.zIndex(1f).graphicsLayer { translationY = drag.dy }.clip(RoundedCornerShape(8.dp)).background(MaterialTheme.colorScheme.surfaceVariant) else Modifier).then(if (mouse) grip else Modifier), i + 1,
            ) {
                if (wide) {
                    Small("▲", "Subir ${t.title}", i > 0) { engine.move(i, -1) }
                    Small("▼", "Descer ${t.title}", i < engine.queue.lastIndex) { engine.move(i, 1) }
                }
                TextButton({ engine.promote(i) }, contentPadding = PaddingValues(horizontal = 8.dp)) { Text("Próxima", style = MaterialTheme.typography.labelMedium) }
                Small("✕", "Remover ${t.title}") { engine.removeAt(i) }
                Text("≡", (if (mouse) Modifier else grip).padding(horizontal = 8.dp, vertical = 6.dp).semantics { contentDescription = "Arrastar ${t.title}" }, style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun Small(symbol: String, description: String, enabled: Boolean = true, onClick: () -> Unit) =
    IconButton(onClick, Modifier.size(40.dp).semantics { contentDescription = description }, enabled) { Text(symbol) }

@Composable
private fun VolumeRow(store: Store) = Row(verticalAlignment = Alignment.CenterVertically) {
    val v = store.sound.volume
    Text("Volume ${(v * 100).roundToInt()}%", Modifier.width(104.dp), color = if (v > 1f) DeckA else Color.Unspecified, style = MaterialTheme.typography.labelLarge)
    Adjust(v, { store.volume((it * 20).roundToInt() / 20f) }, 0f..Sound.MAX_VOLUME, 0.1f, "Volume geral, de 0 a 500%", Modifier.weight(1f).height(36.dp), wheel = true)
    TextButton({ store.volume(1f) }, enabled = v != 1f) { Text("100%") }
}

private fun hz(f: Int) = if (f >= 1000) "${f / 1000} kHz" else "$f Hz"

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SoundTab(store: Store) = Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp)) {
    var naming by remember { mutableStateOf<String?>(null) } // "" = salvar nova; senão, nome a trocar
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        (Sound.PRESETS.keys + store.custom.keys.sorted()).forEach { FilterChip(store.preset == it, { store.usePreset(it) }, { Text(it) }) }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        TextButton({ naming = "" }) { Text("Salvar como…") }
        if (store.preset in store.custom) {
            TextButton({ naming = store.preset }) { Text("Renomear") }
            TextButton({ store.deletePreset(store.preset) }) { Text("Apagar") }
        }
    }
    VolumeRow(store)
    Sound.FREQS.forEachIndexed { i, f ->
        val db = store.sound.bands[i]
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(hz(f), Modifier.width(60.dp), style = MaterialTheme.typography.labelMedium)
            Adjust(db, { store.band(i, it.roundToInt().toFloat()) }, -Sound.MAX_DB..Sound.MAX_DB, 1f, "Ganho em ${hz(f)}", Modifier.weight(1f).height(36.dp), wheel = true)
            Text("${if (db > 0) "+" else ""}${db.roundToInt()} dB", Modifier.width(56.dp).padding(start = 8.dp), style = MaterialTheme.typography.labelMedium)
        }
    }
    Text(
        "Acima de 100% o som é amplificado de verdade, até 500%. Quanto mais alto, mais distorce.\nNo PC: setas para escolher e ajustar, Enter para confirmar, ou a rodinha do mouse sobre o controle.",
        Modifier.padding(vertical = 8.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    naming?.let { old ->
        var name by remember { mutableStateOf(old) }
        var error by remember { mutableStateOf<String?>(null) }
        AlertDialog(
            { naming = null }, title = { Text(if (old.isEmpty()) "Salvar equalização" else "Renomear") },
            text = { OutlinedTextField(name, { name = it; error = null }, singleLine = true, label = { Text("Nome") }, isError = error != null, supportingText = { error?.let { Text(it) } }) },
            confirmButton = { TextButton({ error = if (old.isEmpty()) store.savePreset(name) else store.renamePreset(old, name); if (error == null) naming = null }) { Text("Salvar") } },
            dismissButton = { TextButton({ naming = null }) { Text("Cancelar") } },
        )
    }
}

@Composable
private fun Seconds(title: String, value: Float, range: ClosedFloatingPointRange<Float>, done: () -> Unit = {}, set: (Float) -> Unit) = Column {
    Text("$title: ${value.roundToInt()} s")
    Adjust(value, { set(it.roundToInt().toFloat()) }, range, 1f, title, Modifier.height(36.dp), done)
}

@Composable
private fun SettingsTab(engine: MixEngine) = Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
    val store = engine.store
    Text("Mixagem", style = MaterialTheme.typography.titleMedium)
    Seconds("Começar cada música em", store.startCut, 0f..60f, engine::recut, store::start)
    Seconds("Terminar antes do fim", store.endCut, 0f..60f, engine::recut, store::end)
    Seconds("Tempo da mixagem", store.fadeSeconds, 1f..30f, set = store::fade)
    OutlinedButton({ store.resetMix(); engine.recut() }) { Text("Voltar ao padrão") }
    HorizontalDivider()
    Option("Nivelar o volume das músicas", "Deixa todas na mesma altura. Desligado, cada uma toca no volume original, em geral mais alto", store.sound.level, store::level)
    Option("Pular propaganda dentro do vídeo", "Patrocínios, autopromoção e pedidos de inscrição", store.skipAds, store::ads)
    Option("Ir direto à música", "Pula introdução, falação e encerramento", store.skipTalk, store::talk)
    Text(
        "Na barra da música, as bolinhas mostram onde ela começa e termina: amarela é corte da comunidade; branca, dos seus ajustes. Vale o que cortar mais.\n" +
            "Os dois pulos usam marcações da comunidade SponsorBlock, só funcionam em vídeos já marcados e valem para as próximas músicas carregadas.",
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    HorizontalDivider()
    UpdateBox(engine)
}

@Composable
private fun UpdateBox(engine: MixEngine) = Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
    val u = engine.updater
    val r = u.found
    Text("Atualização", style = MaterialTheme.typography.titleMedium)
    Text("Versão instalada: ${engine.version ?: "desenvolvimento"}", color = MaterialTheme.colorScheme.onSurfaceVariant)
    if (r == null) OutlinedButton({ u.check(false) }, enabled = !u.busy) { Text(if (u.busy) "Procurando…" else "Procurar atualização") }
    else {
        Text("Versão ${r.version} disponível", color = DeckB, fontWeight = FontWeight.SemiBold)
        if (r.notes.isNotEmpty()) Text(r.notes, style = MaterialTheme.typography.bodySmall)
        Button(u::install, enabled = !u.busy && !engine.playing) { Text(if (u.busy) "Baixando ${(u.progress * 100).toInt()}%" else "Atualizar") }
        if (engine.playing) Text("Pause a música para atualizar.", style = MaterialTheme.typography.bodySmall)
    }
    if (u.status.isNotEmpty()) Text(u.status, style = MaterialTheme.typography.bodySmall)
}

@Composable
private fun Option(title: String, detail: String, on: Boolean, set: (Boolean) -> Unit) = Row(verticalAlignment = Alignment.CenterVertically) {
    Column(Modifier.weight(1f).padding(end = 12.dp)) {
        Text(title)
        Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    Switch(on, set)
}
