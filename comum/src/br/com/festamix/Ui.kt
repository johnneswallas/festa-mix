package br.com.festamix

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.ripple.RippleAlpha
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import coil3.compose.AsyncImage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

private val DeckA = Color(0xFFFF7A45)
private val DeckB = Color(0xFF35C9C0)
private val CommunityCut = Color(0xFFFFD54A)
private val MyCut = Color(0xFFFFFFFF)
private val ShuffleIcon = ImageVector.Builder("aleatorio", 24.dp, 24.dp, 24f, 24f).addPath(
    PathParser().parsePathString(
        "M10.59 9.17L5.41 4 4 5.41l5.17 5.17 1.42-1.41zM14.5 4l2.04 2.04L4 18.59 5.41 20 17.96 7.46 20 9.5V4h-5.5zM14.83 13.41l-1.41 1.41 3.13 3.13L14.5 20H20v-5.5l-2.04 2.04-3.13-3.13z",
    ).toNodes(), fill = SolidColor(Color.White),
).build()
private val Colors = darkColorScheme(
    primary = DeckA, onPrimary = Color(0xFF2A0F04), secondary = DeckB,
    background = Color(0xFF15121C), surface = Color(0xFF15121C), surfaceVariant = Color(0xFF241F2F),
    onBackground = Color(0xFFF1EDF7), onSurface = Color(0xFFF1EDF7), onSurfaceVariant = Color(0xFFB8B0C6),
)

internal fun clock(ms: Long): String {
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
    internal var opening = true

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

/** Texto que diminui a letra até caber, em vez de cortar. */
@Composable
private fun Fit(text: String, modifier: Modifier, style: TextStyle, color: Color = LocalContentColor.current, lines: Int = 1) = BasicText(
    text, modifier, style.copy(color = color), overflow = TextOverflow.Ellipsis, softWrap = lines > 1, maxLines = lines,
    autoSize = TextAutoSize.StepBased(8.sp, style.fontSize, 0.5.sp),
)

/** Clicar com o mouse também escolhe o item, para as setas continuarem dele. */
@Composable
private fun Modifier.clickFocus(): Modifier {
    val target = remember { FocusRequester() }
    return focusRequester(target).pointerInput(Unit) {
        awaitPointerEventScope {
            while (true) {
                val e = awaitPointerEvent(PointerEventPass.Initial)
                if (e.type == PointerEventType.Press && e.changes.first().type == PointerType.Mouse) runCatching { target.requestFocus() }
            }
        }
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
        modifier = modifier.clickFocus().semantics { contentDescription = label }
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
    val snack = remember { SnackbarHostState() }
    LaunchedEffect(engine.message) { engine.message?.let { snack.showSnackbar(it); engine.dismiss() } }
    var tab by rememberSaveable { mutableIntStateOf(firstTab) }
    var query by rememberSaveable { mutableStateOf("") }
    var kind by rememberSaveable { mutableIntStateOf(SONGS) }
    val search = remember { SearchState() }
    val mine = remember { MineState() }
    if (engine.offline.asking) AlertDialog(
        engine.offline::waitWifi, title = { Text("Baixar ${songs(engine.offline.left)} usando dados móveis?") },
        text = { Text("Vai demorar mais do que no Wi-Fi e gastar cerca de ${mb(engine.offline.estimate)}.") },
        confirmButton = { TextButton(engine.offline::useMobile) { Text("Baixar") } },
        dismissButton = { TextButton(engine.offline::waitWifi) { Text("Esperar o Wi-Fi") } },
    )

    Scaffold(snackbarHost = { SnackbarHost(snack) }) { pad ->
        BoxWithConstraints((if (keys != null) Modifier.arrows(focus) else Modifier).padding(pad).consumeWindowInsets(pad).imePadding().fillMaxSize()) {
            val wide = maxWidth >= 840.dp
            val names = listOfNotNull("Buscar", if (wide) null else "Fila (${engine.queue.size})", "Minhas músicas", "Equalizador", "Ajustes")
            val shown = tab.coerceAtMost(names.lastIndex)
            val panel: @Composable () -> Unit = {
                PrimaryTabRow(shown, containerColor = MaterialTheme.colorScheme.background) {
                    names.forEachIndexed { i, s -> Tab(shown == i, { tab = i }) {
                        Box(Modifier.height(48.dp).padding(horizontal = 2.dp), Alignment.Center) {
                            Fit(s, Modifier, (if (wide) MaterialTheme.typography.titleSmall else MaterialTheme.typography.labelLarge).copy(textAlign = TextAlign.Center, lineHeight = 1.15.em), lines = if (' ' in s && !wide) 2 else 1)
                        }
                    } }
                }
                when {
                    shown == 0 -> SearchTab(engine, search, keys, wide, query, { query = it }, kind, { kind = it })
                    !wide && shown == 1 -> QueueTab(engine, false, keys != null)
                    names[shown] == "Minhas músicas" -> MineTab(engine, mine, wide)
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
            Fit("${"AB"[index]}  $label", Modifier.weight(1f), MaterialTheme.typography.labelLarge, color)
            if (!live && deck.track != null && !deck.started) {
                TextButton(engine::eject, contentPadding = PaddingValues(horizontal = 6.dp)) { Text("Tirar", style = MaterialTheme.typography.labelMedium) }
            }
        }
        AsyncImage(
            deck.track?.let(engine::cover), null, contentScale = ContentScale.Fit,
            modifier = Modifier.padding(vertical = 6.dp).fillMaxWidth().height(cover).clip(RoundedCornerShape(8.dp)).background(Color(0xFF15121C)),
        )
        Fit(deck.track?.title.orEmpty(), Modifier.fillMaxWidth().height(40.dp), MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold, lineHeight = 1.2.em), lines = 3)
        Box {
            Adjust(
                drag ?: if (deck.duration > 0) (deck.shown.toFloat() / deck.duration).coerceIn(0f, 1f) else 0f,
                { drag = it }, 0f..1f, if (deck.duration > 0) (5_000f / deck.duration).coerceAtMost(1f) else 0f, "Posição da música no deck ${"AB"[index]}",
                Modifier.height(32.dp), { drag?.let { deck.seek((it * deck.duration).toLong()) }; drag = null }, deck.status == DeckStatus.READY,
                colors = SliderDefaults.colors(thumbColor = color, activeTrackColor = color),
            )
            CutMarks(deck.marks, deck.duration, Modifier.matchParentSize())
        }
        Fit("${clock(deck.shown)} / ${clock(deck.duration)}${deck.marks.end?.let { " · sai em ${clock(it.ms)}" } ?: ""}", Modifier.fillMaxWidth(), MaterialTheme.typography.labelSmall, MaterialTheme.colorScheme.onSurfaceVariant)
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

private const val SONGS = 0
private const val VIDEOS = 1
private const val PLAYLISTS = 2

private class SearchState {
    var results by mutableStateOf<List<Track>>(emptyList())
    var albums by mutableStateOf<List<Album>>(emptyList())
    /** Texto digitado que ainda não foi pesquisado; nulo não mostra sugestões. */
    var typed by mutableStateOf<String?>(null)
    var hints by mutableStateOf<List<String>>(emptyList())
    /** Andamento da playlist que está entrando na fila e o que ela já pôs lá. */
    var adding by mutableStateOf("")
    var undo by mutableStateOf<Set<Long>>(emptySet())
    fun clear() { results = emptyList(); albums = emptyList() }
    var busy by mutableStateOf(false)
    var note by mutableStateOf("")
    var ask by mutableStateOf<Link?>(null)
    var job: Job? = null
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SearchTab(engine: MixEngine, s: SearchState, keys: KeyNav?, wide: Boolean, query: String, onQuery: (String) -> Unit, kind: Int, onKind: (Int) -> Unit) {
    // Trocar de aba não pode parar uma playlist que ainda está entrando na fila.
    val scope = engine.scope
    val focus = LocalFocusManager.current
    fun addPlaylist(link: Link) {
        s.ask = null
        s.job?.cancel()
        s.job = scope.launch {
            s.busy = true
            val uids = HashSet<Long>()
            s.undo = uids
            s.adding = "Abrindo playlist…"
            var total = 0
            var repeated = 0
            var refused = 0
            var declared = -1L
            try {
                // Página por página: as primeiras músicas já entram enquanto o resto é lido.
                val pages = Channel<List<Track>>(Channel.UNLIMITED)
                launch(Dispatchers.IO) { try { declared = YouTube.playlist(link) { ensureActive(); pages.trySend(it) }; pages.close() } catch (e: Exception) { pages.close(e) } }
                for (page in pages) { val no = engine.refused(page); val n = engine.addAll(page, uids); total += n; refused += no; repeated += page.size - n - no; s.undo = uids.toSet(); s.adding = "${songs(total)} na fila…" }
                val skipped = if (repeated > 0) " $repeated já estavam lá e ficaram de fora." else ""
                // Privadas, apagadas ou só de assinantes: contam na playlist, mas não vêm.
                val gone = (declared - total - repeated - refused).coerceAtLeast(0) + refused
                val missing = if (gone > 0) " $gone o YouTube não liberou." else ""
                s.adding = if (total + repeated == 0) "A playlist está vazia." else "${songs(total)} da playlist na fila.$skipped$missing"
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                s.adding = if (total > 0) "A leitura parou no meio: ${songs(total)} na fila." else "Não consegui abrir a playlist. Ela pode ser privada, ou a internet falhou."
            } finally { s.busy = false }
            delay(15_000)
            s.adding = ""
            s.undo = emptySet()
        }
    }
    fun openVideo(id: String) {
        s.ask = null
        s.job?.cancel()
        s.job = scope.launch {
            s.busy = true
            try { s.albums = emptyList(); s.results = listOf(withContext(Dispatchers.IO) { YouTube.track(id) }) }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { s.clear(); s.note = if (YouTube.refusal(e) == Refusal.AGE) "Essa música tem bloqueio de idade e não pode ser tocada. Escolha outra." else "Não consegui abrir esse link." }
            finally { s.busy = false }
        }
    }
    fun go(what: Int, text: String = query) {
        s.typed = null
        s.hints = emptyList()
        if (text.isBlank()) return
        val link = Link.parse(text)
        if (link != null) {
            when {
                link.video != null && link.list != null -> s.ask = link
                link.list != null -> addPlaylist(link)
                link.video != null -> openVideo(link.video)
                else -> { s.clear(); s.note = "Esse link não é de música nem de playlist." }
            }
            return
        }
        s.job?.cancel()
        s.adding = ""
        s.undo = emptySet()
        s.job = scope.launch {
            s.busy = true
            try {
                if (what == PLAYLISTS) { val a = withContext(Dispatchers.IO) { YouTube.searchPlaylists(text.trim()) }; s.clear(); s.albums = a }
                else { val r = withContext(Dispatchers.IO) { YouTube.search(text.trim(), what == SONGS) }; s.clear(); s.results = r }
                s.note = "Nada encontrado para \"$text\"."
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                s.clear()
                s.note = "A busca falhou. Confira a internet e tente de novo."
            } finally { s.busy = false }
        }
    }
    // Ao abrir o app a busca já fica escolhida; espera o primeiro quadro, quando o campo já existe.
    LaunchedEffect(Unit) { if (keys?.opening == true) { keys.opening = false; withFrameNanos { }; runCatching { keys.search.requestFocus() } } }
    LaunchedEffect(s.typed) {
        val text = s.typed?.trim().orEmpty()
        if (text.isEmpty() || Link.parse(text) != null) { s.hints = emptyList(); return@LaunchedEffect }
        // Espera uma pausa na digitação para não perguntar a cada letra.
        delay(200)
        s.hints = withContext(Dispatchers.IO) { runCatching { YouTube.suggestions(text) }.getOrDefault(emptyList()) }.take(8)
    }
    s.ask?.let { link ->
        AlertDialog(
            { s.ask = null }, title = { Text("Esse link tem uma playlist") },
            confirmButton = { TextButton({ addPlaylist(link) }) { Text("Playlist inteira") } },
            dismissButton = { TextButton({ openVideo(link.video!!) }) { Text("Só a música") } },
        )
    }
    Column(Modifier.padding(horizontal = 12.dp)) {
        OutlinedTextField(
            query, { onQuery(it); s.typed = it }, (if (keys != null) Modifier.focusRequester(keys.search) else Modifier).fillMaxWidth().padding(top = 8.dp), singleLine = true, label = { Text("Buscar ou colar link do YouTube") },
            trailingIcon = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (query.isNotEmpty()) ClearText { onQuery(""); s.typed = "" }
                    TextButton({ if (keys == null) focus.clearFocus(); go(kind) }) { Text("Buscar") }
                }
            },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search), keyboardActions = KeyboardActions(onSearch = { if (keys == null) focus.clearFocus(); go(kind) }),
        )
        if (s.hints.isNotEmpty()) {
            LazyColumn(Modifier.padding(top = 4.dp).clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.surfaceVariant)) {
                items(s.hints) { h ->
                    var chosen by remember { mutableStateOf(false) }
                    Text(h, Modifier.fillMaxWidth().onFocusChanged { chosen = it.isFocused }.background(if (chosen) DeckA.copy(alpha = 0.35f) else Color.Transparent).clickable { onQuery(h); if (keys == null) focus.clearFocus(); go(kind, h) }.padding(horizontal = 14.dp, vertical = 11.dp))
                }
            }
            return@Column
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("Músicas", "Vídeos e remixes", "Playlists").forEachIndexed { i, n -> FilterChip(kind == i, { onKind(i); go(i) }, { Text(n) }) }
        }
        if (s.adding.isNotEmpty()) Row(verticalAlignment = Alignment.CenterVertically) {
            Text(s.adding, Modifier.weight(1f), color = DeckB, style = MaterialTheme.typography.bodyMedium)
            if (s.undo.isNotEmpty()) TextButton({ s.job?.cancel(); engine.undo(s.undo); s.undo = emptySet(); s.adding = "" }) { Text("Desfazer") }
        }
        if (s.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (s.results.isEmpty() && s.albums.isEmpty() && s.adding.isEmpty() && !s.busy && s.note.isNotEmpty()) Text(s.note, Modifier.padding(vertical = 16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
        LazyColumn(contentPadding = PaddingValues(bottom = 16.dp)) {
            items(s.albums, key = { it.link.list!! }) { a ->
                MediaRow(a.thumb, a.title, listOfNotNull(songs(a.count.toInt()).takeIf { a.count > 0 }, a.author.ifEmpty { null }).joinToString(" · "), wide) {
                    FilledTonalButton({ addPlaylist(a.link) }, contentPadding = PaddingValues(horizontal = 12.dp)) { Text("+ Fila") }
                }
            }
            items(s.results, key = { it.id }) { t ->
                val queued = engine.queue.any { it.id == t.id } || engine.decks.any { it.track?.id == t.id }
                TrackRow(engine, t, wide) {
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
private fun TrackRow(engine: MixEngine, t: Track, wide: Boolean, modifier: Modifier = Modifier, number: Int? = null, actions: @Composable RowScope.() -> Unit) =
    MediaRow(engine.cover(t), t.title, "${clock(t.seconds * 1000)}${if (engine.offline.has(t.id)) " · offline" else ""} · ${t.artist}", wide, modifier, number, actions)

@Composable
internal fun MediaRow(cover: Any?, title: String, about: String, wide: Boolean, modifier: Modifier = Modifier, number: Int? = null, actions: @Composable RowScope.() -> Unit) = Row(modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
    if (number != null) Text("$number", Modifier.width(34.dp).padding(end = 8.dp), textAlign = TextAlign.End, maxLines = 1, softWrap = false, color = DeckA, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelLarge)
    AsyncImage(cover, null, contentScale = ContentScale.Crop, modifier = Modifier.size(48.dp).clip(RoundedCornerShape(6.dp)))
    val detail = @Composable { m: Modifier ->
        Text(about, m, maxLines = if (wide) 1 else 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    Column(Modifier.weight(1f).padding(start = 10.dp, end = if (wide) 10.dp else 0.dp)) {
        Text(title, maxLines = if (wide) 2 else 3, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
        // No celular os botões ficam embaixo, para o nome usar a largura toda.
        if (wide) detail(Modifier) else Row(verticalAlignment = Alignment.CenterVertically) { detail(Modifier.weight(1f)); actions() }
    }
    if (wide) actions()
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun QueueTab(engine: MixEngine, wide: Boolean, mouse: Boolean) {
    val list = rememberLazyListState()
    val keep = remember { KeepState() }
    val drag = remember { DragState(engine, list) }
    LaunchedEffect(drag.uid) { drag.edges() }
    var clearing by remember { mutableStateOf(false) }
    if (clearing) Confirm(Ask("Limpar ${songs(engine.queue.size)} da fila?", "Limpar", engine::clearQueue)) { clearing = false }
    LazyColumn(state = list, contentPadding = PaddingValues(12.dp)) {
        item(key = "topo") {
            Column {
                val info = @Composable { m: Modifier ->
                    Text(
                        if (engine.queue.isEmpty()) "Fila vazia"
                        else "${engine.queue.size} na fila · ${clock(engine.queue.sumOf { it.seconds.coerceAtLeast(0) } * 1000)}",
                        m, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall,
                    )
                }
                val buttons = @Composable {
                    FilterChip(engine.store.shuffle, { engine.shuffle(!engine.store.shuffle) }, { Icon(ShuffleIcon, "Ordem aleatória", Modifier.size(20.dp)) }, colors = FilterChipDefaults.filterChipColors(selectedContainerColor = DeckA, selectedLabelColor = Color(0xFF2A0F04)))
                    FilterChip(engine.store.endless, { engine.store.endless(!engine.store.endless) }, { Text("Sem fim") }, colors = FilterChipDefaults.filterChipColors(selectedContainerColor = DeckA, selectedLabelColor = Color(0xFF2A0F04)))
                    TextButton({ keep.open = !keep.open }) { Text(if (keep.open) "Fechar" else "Playlists") }
                    if (engine.queue.isNotEmpty()) TextButton({ clearing = true }) { Text("Limpar") }
                }
                if (wide) Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) { info(Modifier.weight(1f)); buttons() }
                else { info(Modifier); FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.Center) { buttons() } }
                if (engine.cleared.isNotEmpty()) Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Fila limpa: ${songs(engine.cleared.size)}.", Modifier.weight(1f), color = DeckB, style = MaterialTheme.typography.bodyMedium)
                    TextButton(engine::unclear) { Text("Desfazer") }
                }
                if (keep.open) KeepBox(engine, keep)
                else if (engine.offline.busy) Text(engine.offline.status, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall, color = DeckB)
            }
        }
        itemsIndexed(engine.queue, key = { _, t -> t.uid }) { i, t ->
            val held = drag.uid == t.uid
            val grip = Modifier.pointerInput(t.uid) {
                detectDragGestures({ drag.dy = 0f; drag.uid = t.uid }, drag::end, drag::end) { c, d -> c.consume(); drag.by(d.y) }
            }
            // A fila anda sozinha: no clique, procura onde a música está agora.
            fun at() = engine.queue.indexOfFirst { it.uid == t.uid }
            // Com o mouse, arrasta pela linha toda; no toque, só pela alça, para a lista poder rolar.
            TrackRow(
                engine, t, wide, (if (held) Modifier.zIndex(1f).graphicsLayer { translationY = drag.dy }.clip(RoundedCornerShape(8.dp)).background(MaterialTheme.colorScheme.surfaceVariant) else Modifier).then(if (mouse) grip else Modifier), i + 1,
            ) {
                if (wide) {
                    Small("▲", "Subir ${t.title}", i > 0) { engine.move(at(), -1) }
                    Small("▼", "Descer ${t.title}", i < engine.queue.lastIndex) { engine.move(at(), 1) }
                }
                TextButton({ engine.promote(at()) }, contentPadding = PaddingValues(horizontal = 8.dp)) { Text("Próxima", style = MaterialTheme.typography.labelMedium) }
                Small("✕", "Remover ${t.title}") { engine.removeAt(at()) }
                Text("≡", (if (mouse) Modifier else grip).padding(horizontal = 8.dp, vertical = 6.dp).semantics { contentDescription = "Arrastar ${t.title}" }, style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

private class KeepState {
    var open by mutableStateOf(false)
    var list by mutableStateOf(false)
    var offline by mutableStateOf(false)
    var name by mutableStateOf("")
    var note by mutableStateOf("")
}

internal fun songs(n: Int) = if (n == 1) "1 música" else "$n músicas"

/** Salvar a festa como playlist, baixar para tocar sem internet e abrir o que já foi salvo. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun KeepBox(engine: MixEngine, s: KeepState) = Column(
    Modifier.padding(vertical = 6.dp).fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.surfaceVariant).padding(12.dp),
) {
    val small = MaterialTheme.typography.bodySmall
    val soft = MaterialTheme.colorScheme.onSurfaceVariant
    val off = engine.offline
    val party = engine.party()
    val name = s.name.trim()
    Text("Guardar esta festa (${songs(party.distinctBy { it.id }.size)})", style = MaterialTheme.typography.titleSmall)
    Check("Salvar playlist", s.list) { s.list = it; s.note = "" }
    if (s.list) OutlinedTextField(s.name, { s.name = it; s.note = "" }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("Nome da playlist") })
    Check("Baixar para tocar offline", s.offline) { s.offline = it; s.note = "" }
    Button(
        {
            val ok = !s.list || engine.playlists.save(name, party.distinctBy { it.id }.map { it.copy(auto = false) })
            if (s.list) s.note = if (ok) "Playlist \"$name\" salva." else "Não consegui gravar. Confira o espaço livre."
            if (s.offline) off.download(party)
            if (ok) { s.list = false; s.offline = false; s.name = "" }
        },
        enabled = party.isNotEmpty() && (s.list || s.offline) && (!s.list || name.isNotEmpty()),
    ) { Text(if (s.list && name in engine.playlists.all) "Substituir a salva" else "Confirmar") }
    if (s.note.isNotEmpty()) Text(s.note, style = small, color = DeckB)
    if (off.status.isNotEmpty()) DownloadLine(off)
    engine.playlists.all.toSortedMap(String.CASE_INSENSITIVE_ORDER.thenBy { it }).forEach { (n, tracks) ->
        val ready = tracks.count { off.has(it.id) }
        HorizontalDivider(Modifier.padding(vertical = 8.dp))
        Text(n, fontWeight = FontWeight.SemiBold)
        Text(songs(tracks.size) + if (ready > 0) " · $ready offline" else "", style = small, color = soft)
        FlowRow {
            TextButton({ engine.load(tracks) }) { Text("Pôr na fila") }
            if (ready < tracks.size) TextButton({ off.download(tracks) }) { Text("Baixar") }
        }
    }
}

@Composable
private fun Check(label: String, on: Boolean, set: (Boolean) -> Unit) = Row(
    Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).toggleable(on, role = Role.Checkbox, onValueChange = set).padding(vertical = 8.dp),
    verticalAlignment = Alignment.CenterVertically,
) { Checkbox(on, null); Text(label, Modifier.padding(start = 10.dp)) }

@Composable
internal fun Small(symbol: String, description: String, enabled: Boolean = true, onClick: () -> Unit) =
    IconButton(onClick, Modifier.size(40.dp).semantics { contentDescription = description }, enabled) { Text(symbol) }

@Composable
private fun VolumeRow(store: Store) = Row(verticalAlignment = Alignment.CenterVertically) {
    val v = store.sound.volume
    Fit("Volume ${(v * 100).roundToInt()}%", Modifier.width(104.dp), MaterialTheme.typography.labelLarge, if (v > 1f) DeckA else LocalContentColor.current)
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
            Fit(hz(f), Modifier.width(60.dp), MaterialTheme.typography.labelMedium)
            Adjust(db, { store.band(i, it.roundToInt().toFloat()) }, -Sound.MAX_DB..Sound.MAX_DB, 1f, "Ganho em ${hz(f)}", Modifier.weight(1f).height(36.dp), wheel = true)
            Fit("${if (db > 0) "+" else ""}${db.roundToInt()} dB", Modifier.width(56.dp).padding(start = 8.dp), MaterialTheme.typography.labelMedium)
        }
    }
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
    Option("Nivelar o volume das músicas", store.sound.level, store::level)
    if (engine.othersPause) Option("Continuar tocando com a câmera", store.keepPlaying, engine::keepPlaying)
    Option("Pular propaganda dentro do vídeo", store.skipAds, store::ads)
    Option("Pular introdução e falação", store.skipTalk, store::talk)
    HorizontalDivider()
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("Cache: ${songs(engine.cache.saved.size)} · ${engine.cache.bytes / 1_000_000} MB", Modifier.weight(1f))
        var asking by remember { mutableStateOf(false) }
        OutlinedButton({ asking = true }, enabled = engine.cache.saved.isNotEmpty()) { Text("Limpar cache") }
        if (asking) Confirm(Ask("Limpar o cache (${mb(engine.cache.bytes)})?", "Limpar", engine::clearCache)) { asking = false }
    }
    HorizontalDivider()
    LogBox(engine)
    HorizontalDivider()
    UpdateBox(engine)
    HorizontalDivider()
    HelpBox(engine)
}

@Composable
private fun HelpBox(engine: MixEngine) = Column {
    var open by remember { mutableStateOf(false) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("Ajuda", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
        TextButton({ open = !open }) { Text(if (open) "Fechar" else "Ver") }
    }
    if (open) listOfNotNull(
        "Baixadas" to "Você escolhe. Tocam sem internet e só saem se você apagar.",
        "Cache" to "O que já tocou até o fim fica guardado e toca de novo sem internet. Guarda até 1.000 músicas; as que não tocam há mais tempo saem sozinhas.",
        "Sem fim" to "Quando a fila está acabando, entram músicas parecidas.",
        "Bolinhas na barra" to "Onde a música começa e termina. Amarela: marcada pela comunidade. Branca: seu ajuste.",
        "Não tocaram" to "Falharam 3 vezes. Tente de novo em Minhas músicas.",
        "Música que não carrega" to "O app tenta de novo sozinho. Enquanto isso, toca as que estão no aparelho.",
        if (engine.othersPause) "Downloads" to "Continuam com a tela apagada. Nos dados móveis, o app pergunta antes." else null,
        "Log" to "Deu erro? Copie e envie.",
    ).forEach { (what, text) ->
        Text(what, Modifier.padding(top = 8.dp), style = MaterialTheme.typography.labelLarge)
        Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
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
        Button(u::install, enabled = !u.busy && !engine.playing) { Text(if (u.busy) "Baixando ${(u.progress * 100).toInt()}%" else if (engine.playing) "Pause para atualizar" else "Atualizar") }
    }
    if (u.status.isNotEmpty()) Text(u.status, style = MaterialTheme.typography.bodySmall)
}

@Composable
private fun Option(title: String, on: Boolean, set: (Boolean) -> Unit) = Row(verticalAlignment = Alignment.CenterVertically) {
    Text(title, Modifier.weight(1f).padding(end = 12.dp))
    Switch(on, set)
}

@Suppress("DEPRECATION")
@Composable
private fun LogBox(engine: MixEngine) = Column {
    val clip = LocalClipboardManager.current
    var open by remember { mutableStateOf(false) }
    var copied by remember { mutableStateOf(false) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text("Log", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
        TextButton({ open = !open }) { Text(if (open) "Fechar" else "Ver") }
        OutlinedButton({ clip.setText(AnnotatedString("Festa Mix ${engine.version ?: "desenvolvimento"} ${engine.system}\n" + engine.log.lines.joinToString("\n"))); copied = true }) { Text(if (copied) "Copiado" else "Copiar") }
    }
    if (open) Text(engine.log.lines.takeLast(40).asReversed().joinToString("\n").ifEmpty { "Nenhum erro." }, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** Limpa a barra de pesquisa. Não recebe foco: o cursor continua no campo, e as setas não param aqui. */
@Composable
fun ClearText(onClick: () -> Unit) =
    IconButton(onClick, Modifier.size(40.dp).focusProperties { canFocus = false }.semantics { contentDescription = "Limpar" }) { Text("✕") }
