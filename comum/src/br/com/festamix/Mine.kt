package br.com.festamix

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

internal const val DOWNLOADED = 0
internal const val LISTS = 1
internal const val CACHED = 2
internal const val UNPLAYED = 3

/** Pergunta antes de apagar. */
internal class Ask(val title: String, val button: String, val action: () -> Unit)

internal class MineState {
    var view by mutableIntStateOf(DOWNLOADED)
        private set
    /** Playlist aberta. */
    var list by mutableStateOf<String?>(null)
        private set
    var filter by mutableStateOf("")
    var picking by mutableStateOf(false)
        private set
    var picked by mutableStateOf<Set<String>>(emptySet())
    var ask by mutableStateOf<Ask?>(null)

    fun show(what: Int, name: String? = null) { view = what; list = name; filter = ""; stop() }
    fun pick(id: String? = null) { picking = true; picked = setOfNotNull(id) }
    fun toggle(id: String) { picked = if (id in picked) picked - id else picked + id }
    fun stop() { picking = false; picked = emptySet() }
}

private fun plain(s: String) = java.text.Normalizer.normalize(s.lowercase(), java.text.Normalizer.Form.NFD).replace(Regex("\\p{M}"), "")

internal fun mb(bytes: Long) = if (bytes in 1 until 1_000_000) "1 MB" else "${(bytes + 500_000) / 1_000_000} MB"

@Composable
internal fun Confirm(ask: Ask, close: () -> Unit) = AlertDialog(
    close, title = { Text(ask.title) },
    confirmButton = { TextButton({ close(); ask.action() }) { Text(ask.button) } },
    dismissButton = { TextButton(close) { Text("Cancelar") } },
)

/** O que está guardado no aparelho e nas playlists, com apagar de uma em uma ou de várias. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun MineTab(engine: MixEngine, s: MineState, wide: Boolean) {
    val off = engine.offline
    val open = s.list?.takeIf { it in engine.playlists.all }
    // A lista que esvaziou some, e a tela volta.
    LaunchedEffect(s.list, open) { if (s.list != null && open == null) s.show(LISTS) }
    LaunchedEffect(engine.unplayed.isEmpty()) { if (engine.unplayed.isEmpty() && s.view == UNPLAYED) s.show(DOWNLOADED) }
    s.ask?.let { Confirm(it) { s.ask = null } }
    Column(Modifier.padding(horizontal = 12.dp)) {
        FlowRow(Modifier.padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(s.view == DOWNLOADED, { s.show(DOWNLOADED) }, { Text("Baixadas (${off.saved.size})") })
            FilterChip(s.view == LISTS, { s.show(LISTS) }, { Text("Playlists (${engine.playlists.all.size})") })
            FilterChip(s.view == CACHED, { s.show(CACHED) }, { Text("Cache (${engine.cache.saved.size})") })
            if (engine.unplayed.isNotEmpty()) FilterChip(s.view == UNPLAYED, { s.show(UNPLAYED) }, { Text("Não tocaram (${engine.unplayed.size})") })
        }
        if (off.status.isNotEmpty() && s.view != CACHED && s.view != UNPLAYED) DownloadLine(off)
        when {
            s.view == LISTS && open == null -> Lists(engine, s)
            else -> Songs(engine, s, open, wide)
        }
    }
}

@Composable
internal fun DownloadLine(off: Offline) = Row(verticalAlignment = Alignment.CenterVertically) {
    Text(off.status, Modifier.weight(1f), maxLines = 3, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.secondary)
    if (off.busy) TextButton(off::cancel) { Text("Parar") }
}

@Composable
private fun Lists(engine: MixEngine, s: MineState) {
    val all = engine.playlists.all.toSortedMap(String.CASE_INSENSITIVE_ORDER.thenBy { it })
    if (all.isEmpty()) Text("Nenhuma playlist salva.", Modifier.padding(vertical = 16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
    LazyColumn(contentPadding = PaddingValues(bottom = 16.dp)) {
        items(all.entries.toList(), key = { it.key }) { (name, tracks) ->
            Row(Modifier.fillMaxWidth().clickable { s.show(LISTS, name) }.padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(name, fontWeight = FontWeight.SemiBold)
                    val ready = tracks.count { engine.offline.has(it.id) }
                    Text(songs(tracks.size) + if (ready > 0) " · $ready offline" else "", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Text("›", Modifier.padding(horizontal = 10.dp), style = MaterialTheme.typography.titleLarge)
            }
            HorizontalDivider()
        }
    }
}

@OptIn(ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)
@Composable
private fun Songs(engine: MixEngine, s: MineState, list: String?, wide: Boolean) {
    val all by remember(s.view, list) {
        derivedStateOf {
            when {
                list != null -> engine.playlists.all[list].orEmpty().distinctBy { it.id }
                s.view == CACHED -> engine.cache.saved.values.sortedBy { plain(it.title) }
                s.view == UNPLAYED -> engine.unplayed.toList()
                else -> engine.offline.saved.values.sortedBy { plain(it.title) }
            }
        }
    }
    val shown by remember(s.view, list) {
        derivedStateOf { val words = plain(s.filter).split(' ').filter { it.isNotEmpty() }; if (words.isEmpty()) all else all.filter { t -> plain("${t.title} ${t.artist}").let { n -> words.all { it in n } } } }
    }
    // Uma música marcada pode sair da lista sozinha (o cache troca as antigas).
    val picked = shown.filter { it.id in s.picked }
    fun size(tracks: List<Track>) = tracks.sumOf { engine.size(it.id) }

    fun erase(tracks: List<Track>) {
        val ids = tracks.map { it.id }
        val what = if (ids.size == 1) "\"${tracks[0].title}\"" else songs(ids.size)
        val bytes = if (list != null) engine.only(list, ids).sumOf(engine::size) else size(tracks)
        val space = if (bytes > 0) " (${mb(bytes)})" else ""
        s.ask = when {
            list != null -> Ask(if (bytes > 0) "Remover $what da playlist e apagar do aparelho$space?" else "Remover $what da playlist?", "Remover") { engine.removeFromPlaylist(list, ids); s.stop() }
            s.view == CACHED -> Ask("Apagar $what do cache$space?", "Apagar") { engine.eraseCached(ids); s.stop() }
            s.view == UNPLAYED -> Ask("Tirar $what da lista?", "Tirar") { engine.forgetUnplayed(ids); s.stop() }
            else -> Ask("Apagar $what$space?", "Apagar") { engine.erase(ids); s.stop() }
        }
    }
    fun play(tracks: List<Track>) { if (s.view == UNPLAYED) engine.retry(tracks.map { it.id }) else engine.load(tracks); s.stop() }

    if (list != null) Row(verticalAlignment = Alignment.CenterVertically) {
        TextButton({ s.show(LISTS) }, contentPadding = PaddingValues(horizontal = 6.dp)) { Text("‹ Voltar") }
        Text(list, Modifier.weight(1f).padding(start = 6.dp), fontWeight = FontWeight.SemiBold, maxLines = 2)
    }
    if (all.isEmpty()) {
        Text(if (s.view == CACHED) "Nada no cache ainda." else "Nenhuma música baixada.", Modifier.padding(vertical = 16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
        return
    }
    val away = if (list != null) "Remover" else if (s.view == UNPLAYED) "Tirar" else "Apagar"
    // No celular sobra pouca altura: o cabeçalho rola junto com a lista.
    val head = @Composable {
        OutlinedTextField(s.filter, { s.filter = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("Procurar") }, trailingIcon = { if (s.filter.isNotEmpty()) ClearText { s.filter = "" } })
        val total = size(all)
        Text(
            if (s.picking) "${picked.size} de ${shown.size} marcadas" + size(picked).let { if (it > 0) " · ${mb(it)}" else "" } else songs(shown.size) + if (total > 0) " · ${mb(total)}" else "",
            Modifier.padding(top = 6.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        val again = if (s.view == UNPLAYED) "Tentar de novo" else "Pôr na fila"
        FlowRow {
            if (s.picking) {
                val every = picked.size == shown.size
                TextButton({ s.picked = if (every) emptySet() else shown.mapTo(HashSet()) { it.id } }) { Text(if (every) "Desmarcar todas" else "Marcar todas") }
                TextButton({ play(picked) }, enabled = picked.isNotEmpty()) { Text(again) }
                TextButton({ erase(picked) }, enabled = picked.isNotEmpty()) { Text(away) }
                TextButton(s::stop) { Text("Cancelar") }
            } else {
                TextButton({ s.pick() }) { Text("Selecionar") }
                TextButton({ play(shown) }) { Text(if (s.view == UNPLAYED) "Tentar todas" else "Pôr todas na fila") }
                if (list != null) {
                    if (all.any { !engine.offline.has(it.id) }) TextButton({ engine.offline.download(all) }) { Text("Baixar") }
                    TextButton({
                        val bytes = engine.only(list, all.map { it.id }).sumOf(engine::size)
                        s.ask = Ask("Apagar a playlist \"$list\"" + (if (bytes > 0) " e as músicas dela do aparelho (${mb(bytes)})" else "") + "?", "Apagar") { engine.removeFromPlaylist(list, all.map { it.id }) }
                    }) { Text("Apagar playlist") }
                }
            }
        }
    }
    LazyColumn(contentPadding = PaddingValues(bottom = 16.dp)) {
        item(key = "topo") { Column { head() } }
        items(shown, key = { it.id }) { t ->
            val here = engine.size(t.id)
            val about = listOfNotNull(clock(t.seconds * 1000), if (here > 0) mb(here) else null, if (list != null && engine.offline.has(t.id)) "offline" else null, t.artist.ifEmpty { null }).joinToString(" · ")
            val press = if (s.picking) Modifier.clickable { s.toggle(t.id) } else if (wide) Modifier else Modifier.combinedClickable(onLongClick = { s.pick(t.id) }) {}
            Row(press, verticalAlignment = Alignment.CenterVertically) {
                if (s.picking) Checkbox(t.id in s.picked, null, Modifier.padding(end = 10.dp).semantics { contentDescription = "Marcar ${t.title}" })
                MediaRow(engine.cover(t), t.title, about, wide) {
                    if (!s.picking) {
                        FilledTonalButton({ play(listOf(t)) }, contentPadding = PaddingValues(horizontal = 12.dp)) { Text(if (s.view == UNPLAYED) "Tentar" else "+ Fila") }
                        Small("✕", "$away ${t.title}") { erase(listOf(t)) }
                    }
                }
            }
        }
    }
}
