package com.smartys.iptv

import androidx.compose.ui.draw.alpha
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage

// ---------- VOD / Serien-Typen für die Wiedergabe ----------

data class VodPlayback(
    val url: String,
    val title: String,
    val key: String,
    val startPosMs: Long = 0L,
    /** true = diese Folge/ diesen Film auf jeden Fall von 0 starten (gespeicherte Position ignorieren). */
    val fromStart: Boolean = false
)


// ---------- Filme-Grid ----------

@Composable
fun MovieGrid(
    vm: MainViewModel,
    categories: List<Category>,
    movies: List<VodStream>,
    selectedCategory: String?,
    onSelectCategory: (String?) -> Unit,
    onOpen: (VodStream) -> Unit,
    focusRestoreId: String? = null,
    onBack: () -> Unit,
    onOpenSettings: () -> Unit
) {
    var searchQuery by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf("") }
    var searchArmed by remember { mutableStateOf(false) }
    var searchFocused by remember { mutableStateOf(false) }
    val searchFieldFocus = remember { FocusRequester() }
    val gridState = rememberLazyGridState()
    val restoreFocus = remember { androidx.compose.ui.focus.FocusRequester() }

    val compact = LocalConfiguration.current.screenWidthDp < 1000
    var catMenuRefresh by remember { mutableStateOf(0) }
    // Fokus-Zeile nachfuehren: beim Wechsel in eine neue Zeile soll die Liste so
    // scrollen, dass die GANZE Zeile (Cover + Titel) sichtbar ist. Ohne das
    // scrollt Compose nur das Minimum und man sieht die Titel der Zeile darueber
    // plus angeschnittene Cover der aktuellen.
    var focusedIdx by remember { mutableStateOf(-1) }
    val shown = remember(movies, selectedCategory, searchQuery, catMenuRefresh) {
        var list = movies
        if (selectedCategory != null) list = list.filter { it.categoryId == selectedCategory }
        else {
            val hiddenCats = CategoryPrefs.hiddenIds("movies")
            if (hiddenCats.isNotEmpty()) list = list.filter { it.categoryId !in hiddenCats }
        }
        if (searchQuery.isNotBlank()) list = list.filter { it.name.contains(searchQuery, true) }
        list
    }

    // Ruecksprung aus der Detailseite: zum zuletzt geoeffneten Film scrollen + fokussieren
    val restoreIdx = shown.indexOfFirst { it.streamId == focusRestoreId }

    // Zeile nachfuehren: ist die fokussierte Karte nicht komplett im Blick
    // (unten abgeschnitten), dann die GESAMTE Zeile an den oberen Rand holen.
    // Sonst zeigt der Stick die Titel der Zeile darueber plus halbe Cover.
    //
    // WICHTIG: nur beim WECHSEL der Zeile scrollen. Innerhalb einer Zeile
    // (links/rechts durch die 4 Cover) darf nichts passieren — sonst wird bei
    // jedem Schritt erneut animiert und das Bild huepft hoch und runter.
    var lastRowTop by remember { mutableStateOf(-1) }
    LaunchedEffect(focusedIdx, shown.size) {
        if (focusedIdx < 0) return@LaunchedEffect
        val info = gridState.layoutInfo
        val item = info.visibleItemsInfo.firstOrNull { it.index == focusedIdx }
            ?: return@LaunchedEffect
        val top = item.offset.y
        // Zeilenanfang = kleinster Index mit derselben y-Position
        val rowTop = info.visibleItemsInfo
            .filter { it.offset.y == top }
            .minOfOrNull { it.index } ?: focusedIdx
        if (rowTop == lastRowTop) return@LaunchedEffect
        lastRowTop = rowTop
        // Bedingungslos: bei jedem Zeilenwechsel steht die Zeile danach oben.
        // Vorher hing das an "ist die Karte abgeschnitten?" — bei Cover 1 war sie
        // knapp sichtbar, also wurde nicht gescrollt; sobald Compose bei Cover 2
        // nachschob, kamen die Titel der Zeile darueber herein.
        runCatching { gridState.animateScrollToItem(rowTop) }
    }
    val firstCatFocus = remember { androidx.compose.ui.focus.FocusRequester() }
    // NUR beim Einstieg/Ruecksprung laufen, nicht bei jeder Aenderung der Liste:
    // vorher stand shown.size im Key — dann hat jeder getippte Buchstabe im Suchfeld
    // die Liste gefiltert, den Effekt neu gestartet und den Fokus nach 150 ms aufs
    // Kategoriemenue gezogen. Ergebnis: nur ein Buchstabe landete im Feld.
    val fokusSperre = searchArmed || searchFocused
    LaunchedEffect(focusRestoreId) {
        if (fokusSperre) return@LaunchedEffect
        if (restoreIdx >= 0) {
            kotlinx.coroutines.delay(150)
            runCatching {
                gridState.scrollToItem(restoreIdx.coerceAtLeast(0))
                restoreFocus.requestFocus()
            }
        } else {
            // Erster Einstieg: Fokus aufs Kategoriemenue statt aufs Suchfeld.
            kotlinx.coroutines.delay(150)
            runCatching { firstCatFocus.requestFocus() }
        }
    }

    Column(Modifier.fillMaxSize()) {
        // Kopfzeile: Titel + Suche + Settings
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 32.dp, vertical = 20.dp)) {
            Column(Modifier.weight(1f)) {
                Text("Filme", color = Color(0xFFE8EEFC), fontSize = 24.sp, fontWeight = FontWeight.Bold)
                Text(
                    when {
                        vm.vodCatLoading -> "Lade Filme dieser Gruppe…"
                        selectedCategory == null -> "Gruppe wählen — Filme werden dann geladen"
                        else -> "${shown.size} Filme"
                    },
                    color = Color(0xFF6B7A99), fontSize = 12.sp
                )
            }
            if (searchArmed) {
                OutlinedTextField(
                    value = searchQuery, onValueChange = { searchQuery = it },
                    placeholder = { Text("Film suchen…", color = Color(0xFF6B7A99)) },
                    modifier = Modifier.width(340.dp)
                        .focusRequester(searchFieldFocus)
                        .onFocusChanged { searchFocused = it.isFocused },
                    singleLine = true,
                    shape = MaterialTheme.shapes.extraLarge,
                    colors = OutlinedTextFieldDefaults.colors(
                        unfocusedBorderColor = Color(0xFF232C42),
                        focusedBorderColor = Color(0xFFFFC94D)
                    )
                )
            } else {
                var searchBoxFocused by remember { mutableStateOf(false) }
                Surface(
                    onClick = { searchArmed = true },
                    shape = MaterialTheme.shapes.extraLarge,
                    // Der Kasten ist das fokussierbare Element — ohne eigenen
                    // Rahmen sieht man auf Fire OS 6 nicht, dass er gemeint ist.
                    color = if (searchBoxFocused) Color(0xFF232C42) else Color(0xFF0B0E14),
                    border = androidx.compose.foundation.BorderStroke(
                        if (searchBoxFocused) 3.dp else 1.dp,
                        if (searchBoxFocused) Color(0xFFFFC94D) else Color(0xFF232C42)
                    ),
                    modifier = Modifier.width(300.dp).onFocusChanged { searchBoxFocused = it.isFocused }
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 18.dp, vertical = 13.dp)) {
                        Text("🔍", fontSize = 15.sp, color = Color(0xFF6B7A99))
                        Spacer(Modifier.width(10.dp))
                        Text(searchQuery.ifBlank { "Film suchen…" }, color = if (searchQuery.isBlank()) Color(0xFF6B7A99) else Color(0xFFE8EEFC), fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
            Spacer(Modifier.width(14.dp))
            TextButton(onClick = onBack) { Text("←", fontSize = 22.sp, color = Color(0xFF8FA3C8)) }
            TextButton(onClick = onOpenSettings) { Text("⚙", fontSize = 22.sp, color = Color(0xFF8FA3C8)) }
        }

        LaunchedEffect(searchArmed) { if (searchArmed) { kotlinx.coroutines.delay(100); runCatching { searchFieldFocus.requestFocus() } } }
        LaunchedEffect(searchFocused) { if (!searchFocused && searchArmed) { kotlinx.coroutines.delay(200); if (!searchFocused) searchArmed = false } }

        if (vm.vodLoading && movies.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = Color(0xFFFFC94D)) }
        } else {
            Row(Modifier.fillMaxSize()) {
                // Kategorien-Sidebar (sortierbar/ausblendbar via Lang-OK)
                var catMenuFor by remember { mutableStateOf<Category?>(null) }
                // catMenuRefresh MUSS im Key stehen: beim Verschieben aendert sich
                // nur CategoryPrefs, categories und catMenuFor bleiben gleich —
                // ohne den Zaehler liefert remember die alte Reihenfolge aus dem
                // Cache und im Menue passiert sichtbar nichts.
                val orderedCats = remember(categories, catMenuFor, catMenuRefresh) {
                    CategoryPrefs.applyTo("movies", categories)
                }
                LazyColumn(Modifier.width(if (compact) 240.dp else 300.dp).fillMaxHeight().background(Color(0xFF11172A)).padding(vertical = 14.dp)) {
                    item { CategoryItem("Alle Filme", selectedCategory == null, onClick = { onSelectCategory(null) }, focusRequester = firstCatFocus) }
                    items(orderedCats) { cat ->
                        VodCategoryItem(
                            cat = cat,
                            selected = selectedCategory == cat.id,
                            onClick = { onSelectCategory(cat.id) },
                            onLongPress = { catMenuFor = cat },
                            onMenu = { catMenuFor = cat },
                            label = CategoryPrefs.labelOf("movies", cat)
                        )
                    }
                }
                if (catMenuFor != null) {
                    CategoryMenuDialog(
                        scope = "movies",
                        cat = catMenuFor!!,
                        cats = categories,
                        onDismiss = { catMenuFor = null; catMenuRefresh++ }
                    )
                }
                // Poster-Grid
                if (shown.isEmpty()) {
                    Box(Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.Center) {
                        Text(
                            when {
                                vm.vodCatLoading -> "Lade Filme dieser Gruppe…"
                                vm.vodError != null -> "Fehler: ${vm.vodError}"
                                selectedCategory == null -> "Wähle links eine Gruppe — die Filme werden dann geladen."
                                else -> "Keine Filme in dieser Gruppe."
                            },
                            color = if (vm.vodError != null) Color(0xFFE07070) else Color(0xFF8FA3C8),
                            fontSize = 15.sp
                        )
                    }
                } else LazyVerticalGrid(
                    columns = GridCells.Adaptive(minSize = 160.dp),
                    state = gridState,
                    contentPadding = PaddingValues(24.dp),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    itemsIndexed(shown, key = { _, m -> m.streamId }) { myIdx, movie ->
                        val isRestore = movie.streamId == focusRestoreId
                        MovieCard(
                            vm = vm,
                            movie = movie,
                            onClick = { onOpen(movie) },
                            focusRequester = if (isRestore) restoreFocus else null,
                            onFocus = { focusedIdx = myIdx }
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun MovieCard(
    vm: MainViewModel,
    movie: VodStream,
    onClick: () -> Unit,
    focusRequester: FocusRequester? = null,
    onFocus: (() -> Unit)? = null
) {
    var focused by remember { mutableStateOf(false) }
    /* Mini-Vorschau wie bei Netflix/Prime (Vorgabe Smarty 28.11.2026): bleibt der
       Fokus ~1,2 s auf dem Cover, laeuft ein kleiner STUMMER Ausschnitt des Films
       direkt in der Kachel. Fokus weg oder 20 s um -> Player wird freigegeben. */
    var vorschau by remember(movie) { mutableStateOf(false) }
    // Creds aus dem ViewModel (RAM) statt CredStore.load pro Karte: der
    // verschluesselte Prefs-Lesegriff + Keystore-Decodierung pro Komposition
    // hat beim Scrollen hunderte teure Zugriffe erzeugt (Bug-Report P2-21) —
    // und die URL nutzt den Provider-Index des Films (Multi-Line, P2-5).
    val vorschauUrl = remember(movie) { vm.movieUrlFor(movie) }
    LaunchedEffect(focused) {
        if (!focused) { vorschau = false; return@LaunchedEffect }
        kotlinx.coroutines.delay(1200)
        if (vorschauUrl.isNotBlank()) vorschau = true
    }
    LaunchedEffect(vorschau) {
        if (vorschau) { kotlinx.coroutines.delay(20_000); vorschau = false }
    }
    // TMDb-Poster-Fallback: kein stream_icon, aber tmdb-Id vorhanden -> Cover nachladen.
    var tmdbPoster by remember(movie) { mutableStateOf<String?>(null) }
    val posterUrl = movie.poster() ?: tmdbPoster
    LaunchedEffect(movie) {
        if (movie.poster() == null && !movie.tmdb.isNullOrBlank()) {
            tmdbPoster = withContext(Dispatchers.IO) { TmdbMeta.posterUrl(movie.tmdb) }
        }
    }
    Column(
        Modifier
            .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
            .onFocusChanged {
                focused = it.isFocused
                if (it.isFocused) onFocus?.invoke()
            }
            .clickable(onClick = onClick)
    ) {
        // Poster: goldener Rahmen NUR bei Fokus (eckig, wie im Menü)
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(2f / 3f)
                .border(
                    width = if (focused) 3.dp else 0.dp,
                    color = Color(0xFFFFC94D)
                )
        ) {
            AsyncImage(
                model = posterUrl,
                contentDescription = movie.name,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
            if (vorschau) {
                MiniVorschau(vorschauUrl, Modifier.fillMaxSize())
            }
            movie.rating5Based?.let { r ->
                if (r > 0) {
                    Text(
                        "★ ${String.format("%.1f", r)}",
                        color = Color(0xFF0B0E14), fontSize = 12.sp, fontWeight = FontWeight.Bold,
                        modifier = Modifier.align(Alignment.TopEnd).padding(6.dp)
                            .background(Color(0xFFFFC94D), RoundedCornerShape(6.dp)).padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }
            }
            if (focused) {
                Text(
                    "▶",
                    color = Color(0xFF0B0E14), fontSize = 40.sp, fontWeight = FontWeight.Bold,
                    modifier = Modifier.align(Alignment.Center)
                        .background(Color(0xFFFFC94D), RoundedCornerShape(12.dp)).padding(horizontal = 18.dp, vertical = 8.dp)
                )
            }
        }
        // Titel: fokussiert = voller Gold-Balken mit dunkler Schrift
        Text(
            movie.name,
            color = if (focused) Color(0xFF0B0E14) else Color(0xFFB8C4DE),
            fontSize = 13.sp, fontWeight = FontWeight.Bold,
            maxLines = 2, overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .fillMaxWidth()
                .then(if (focused) Modifier.background(Color(0xFFFFC94D)) else Modifier)
                .padding(10.dp)
        )
    }
}

// ---------- Serien-Grid ----------

@Composable
fun SeriesGrid(
    vm: MainViewModel,
    categories: List<Category>,
    shows: List<SeriesStream>,
    selectedCategory: String?,
    onSelectCategory: (String?) -> Unit,
    onOpen: (SeriesStream) -> Unit,
    focusRestoreId: String? = null,
    onBack: () -> Unit,
    onOpenSettings: () -> Unit
) {
    var searchQuery by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf("") }
    // Suchfeld erst nach Klick aktiv (wie im Filme-Tab): sonst landet der D-Pad
    // direkt im Textfeld und öffnet die Tastatur ohne Zutun.
    var seriesSearchArmed by remember { mutableStateOf(false) }
    var seriesSearchFocused by remember { mutableStateOf(false) }
    var seriesSearchBoxFocused by remember { mutableStateOf(false) }
    val seriesSearchFocus = remember { androidx.compose.ui.focus.FocusRequester() }

    val compact = LocalConfiguration.current.screenWidthDp < 1000
    var catMenuRefresh by remember { mutableStateOf(0) }
    val shown = remember(shows, selectedCategory, searchQuery, catMenuRefresh) {
        var list = shows
        if (selectedCategory != null) list = list.filter { it.categoryId == selectedCategory }
        else {
            val hiddenCats = CategoryPrefs.hiddenIds("series")
            if (hiddenCats.isNotEmpty()) list = list.filter { it.categoryId !in hiddenCats }
        }
        if (searchQuery.isNotBlank()) list = list.filter { it.name.contains(searchQuery, true) }
        list
    }

    // Ruecksprung aus der Serien-Detailseite: Fokus auf zuletzt geoeffnete Serie
    val seriesGridState = rememberLazyGridState()
    val seriesRestoreFocus = remember { androidx.compose.ui.focus.FocusRequester() }
    val firstCatFocus = remember { androidx.compose.ui.focus.FocusRequester() }
    val restoreIdx = shown.indexOfFirst { it.seriesId == focusRestoreId }
    // Gleiche Falle wie im Filme-Tab: shown.size darf kein Key sein, sonst klaut
    // der Fokus-Ruecksprung nach jedem getippten Buchstaben das Suchfeld.
    val seriesFokusSperre = seriesSearchArmed || seriesSearchFocused
    LaunchedEffect(focusRestoreId) {
        if (seriesFokusSperre) return@LaunchedEffect
        if (restoreIdx >= 0) {
            kotlinx.coroutines.delay(150)
            runCatching {
                seriesGridState.scrollToItem(restoreIdx.coerceAtLeast(0))
                seriesRestoreFocus.requestFocus()
            }
        } else {
            // Beim ersten Einstieg (kein Ruecksprung): Fokus aufs Kategoriemenue
            // statt aufs Suchfeld — D-Pad runter soll zuerst die Kategorie treffen.
            kotlinx.coroutines.delay(150)
            runCatching { firstCatFocus.requestFocus() }
        }
    }

    Column(Modifier.fillMaxSize()) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 32.dp, vertical = 20.dp)) {
            Column(Modifier.weight(1f)) {
                Text("Serien", color = Color(0xFFE8EEFC), fontSize = 24.sp, fontWeight = FontWeight.Bold)
                Text("${shown.size} Serien", color = Color(0xFF6B7A99), fontSize = 12.sp)
            }
            // Wie bei "Filme": erst ein Klick (OK) auf den Kasten, DANN geht es
            // ins Eingabefeld. Vorher war das Feld immer fokussierbar -> der
            // D-Pad landete sofort im Textfeld und öffnete die Tastatur.
            if (seriesSearchArmed) {
                OutlinedTextField(
                    value = searchQuery, onValueChange = { searchQuery = it },
                    placeholder = { Text("Serie suchen…", color = Color(0xFF6B7A99)) },
                    modifier = Modifier.width(340.dp)
                        .focusRequester(seriesSearchFocus)
                        .onFocusChanged { seriesSearchFocused = it.isFocused },
                    singleLine = true,
                    shape = MaterialTheme.shapes.extraLarge,
                    colors = OutlinedTextFieldDefaults.colors(
                        unfocusedBorderColor = Color(0xFF232C42),
                        focusedBorderColor = Color(0xFFFFC94D)
                    )
                )
            } else {
                Surface(
                    onClick = { seriesSearchArmed = true },
                    shape = MaterialTheme.shapes.extraLarge,
                    color = if (seriesSearchBoxFocused) Color(0xFF232C42) else Color(0xFF0B0E14),
                    border = androidx.compose.foundation.BorderStroke(
                        if (seriesSearchBoxFocused) 3.dp else 1.dp,
                        if (seriesSearchBoxFocused) Color(0xFFFFC94D) else Color(0xFF232C42)
                    ),
                    modifier = Modifier.width(300.dp).onFocusChanged { seriesSearchBoxFocused = it.isFocused }
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 18.dp, vertical = 13.dp)) {
                        Text("🔍", fontSize = 15.sp, color = Color(0xFF6B7A99))
                        Spacer(Modifier.width(10.dp))
                        Text(
                            searchQuery.ifBlank { "Serie suchen…" },
                            color = if (searchQuery.isBlank()) Color(0xFF6B7A99) else Color(0xFFE8EEFC),
                            fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
            Spacer(Modifier.width(14.dp))
            TextButton(onClick = onBack) { Text("←", fontSize = 22.sp, color = Color(0xFF8FA3C8)) }
            TextButton(onClick = onOpenSettings) { Text("⚙", fontSize = 22.sp, color = Color(0xFF8FA3C8)) }
        }
        LaunchedEffect(seriesSearchArmed) {
            if (seriesSearchArmed) { kotlinx.coroutines.delay(100); runCatching { seriesSearchFocus.requestFocus() } }
        }
        LaunchedEffect(seriesSearchFocused) {
            if (!seriesSearchFocused && seriesSearchArmed) {
                kotlinx.coroutines.delay(200)
                if (!seriesSearchFocused) seriesSearchArmed = false
            }
        }
        Row(Modifier.fillMaxSize()) {
            var catMenuFor by remember { mutableStateOf<Category?>(null) }
            val orderedCats = remember(categories, catMenuFor, catMenuRefresh) {
                CategoryPrefs.applyTo("series", categories)
            }
            LazyColumn(Modifier.width(if (compact) 240.dp else 300.dp).fillMaxHeight().background(Color(0xFF11172A)).padding(vertical = 14.dp)) {
                item { CategoryItem("Alle Serien", selectedCategory == null, onClick = { onSelectCategory(null) }, focusRequester = firstCatFocus) }
                items(orderedCats) { cat ->
                    VodCategoryItem(
                        cat = cat,
                        selected = selectedCategory == cat.id,
                        onClick = { onSelectCategory(cat.id) },
                        onLongPress = { catMenuFor = cat },
                        onMenu = { catMenuFor = cat },
                        label = CategoryPrefs.labelOf("series", cat)
                    )
                }
            }
            if (catMenuFor != null) {
                CategoryMenuDialog(
                    scope = "series",
                    cat = catMenuFor!!,
                    cats = categories,
                    onDismiss = { catMenuFor = null; catMenuRefresh++ }
                )
            }
            LazyVerticalGrid(
                columns = GridCells.Adaptive(minSize = 160.dp),
                state = seriesGridState,
                contentPadding = PaddingValues(24.dp),
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
                modifier = Modifier.weight(1f)
            ) {
                items(shown, key = { it.seriesId }) { show ->
                    var focused by remember { mutableStateOf(false) }
                    Column(
                        Modifier
                            .then(if (show.seriesId == focusRestoreId) Modifier.focusRequester(seriesRestoreFocus) else Modifier)
                            .onFocusChanged { focused = it.isFocused }
                            .clickable { onOpen(show) }
                    ) {
                        Box(
                            Modifier
                                .fillMaxWidth()
                                .aspectRatio(2f / 3f)
                                .border(
                                    width = if (focused) 3.dp else 0.dp,
                                    color = Color(0xFFFFC94D)
                                )
                        ) {
                            AsyncImage(model = show.cover, contentDescription = show.name, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                            if (focused) {
                                Text("▶", color = Color(0xFF0B0E14), fontSize = 40.sp, fontWeight = FontWeight.Bold, modifier = Modifier.align(Alignment.Center).background(Color(0xFFFFC94D), RoundedCornerShape(12.dp)).padding(horizontal = 18.dp, vertical = 8.dp))
                            }
                        }
                        Text(show.name, color = if (focused) Color(0xFF0B0E14) else Color(0xFFB8C4DE), fontSize = 13.sp, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.fillMaxWidth().then(if (focused) Modifier.background(Color(0xFFFFC94D)) else Modifier).padding(10.dp))
                    }
                }
            }
        }
    }
}

// ---------- Serien-Detail (Staffeln + Episoden) ----------

@Composable
fun SeriesDetail(
    vm: MainViewModel,
    show: SeriesStream,
    onPlaySeries: (List<VodPlayback>, Int) -> Unit,
    onBack: () -> Unit
) {
    var info by remember { mutableStateOf<SeriesInfo?>(null) }
    var loading by remember { mutableStateOf(true) }
    var selectedSeason by remember { mutableStateOf<Int?>(null) }

    LaunchedEffect(show.seriesId) {
        info = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { vm.fetchSeriesInfo(show) }
        loading = false
    }

    Column(Modifier.fillMaxSize()) {
        // Kopf
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 32.dp, vertical = 16.dp)) {
            TextButton(onClick = onBack) { Text("← Zurück", color = Color(0xFF8FA3C8), fontSize = 16.sp) }
            Spacer(Modifier.width(12.dp))
            Text(show.name, color = Color(0xFFE8EEFC), fontSize = 22.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }

        if (loading) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = Color(0xFFFFC94D)) }
        } else {
            val episodes = info?.episodes.orEmpty()
            val seasons = info?.seasons.orEmpty()
            // Staffel-Keys aus episodes-Map (falls seasons-Meta fehlt)
            val seasonKeys = remember(episodes) { episodes.keys.sortedBy { it.toIntOrNull() ?: 0 } }

            Column(Modifier.fillMaxSize().padding(horizontal = 32.dp)) {
                // Banner/Info-Zeile
                Row(verticalAlignment = Alignment.CenterVertically) {
                    AsyncImage(model = show.cover, contentDescription = null, contentScale = ContentScale.Crop,
                        modifier = Modifier.width(120.dp).aspectRatio(2f / 3f).clip(RoundedCornerShape(10.dp)).background(Color(0xFF141A2A)))
                    Spacer(Modifier.width(20.dp))
                    Column {
                        show.genre?.let { Text(it, color = Color(0xFF6B7A99), fontSize = 13.sp) }
                        show.plot?.let { Text(it, color = Color(0xFF8FA3C8), fontSize = 14.sp, maxLines = 3, overflow = TextOverflow.Ellipsis) }
                    }
                }
                Spacer(Modifier.height(20.dp))
                // Merken-Knopf: liest vm.watchKeys, springt nach dem Merken also
                // sofort auf "✓" um — kein lokaler Zusatz-Zustand noetig.
                DetailButton(
                    text = if (vm.isMarked("series", show.seriesId)) "✓ In meiner Liste" else "＋ Meine Liste",
                    onClick = { vm.toggleWatch(WatchItem.fromSeries(show)) }
                )
                Spacer(Modifier.height(20.dp))

                val activeSeason = seasonKeys.firstOrNull { selectedSeason == it.toIntOrNull() } ?: seasonKeys.firstOrNull()

                // Staffel-Auswahl: Dropdown (wie Prime) — alle Staffeln als vertikale Liste,
                // D-Pad hoch/runter zum Wechseln. Kein horizontales Scrollen mehr nötig.
                LazyColumn(Modifier.weight(1f)) {
                    item {
                        Text("Staffeln", color = Color(0xFF8FA3C8), fontSize = 14.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(bottom = 8.dp))
                        var seasonExpanded by remember { mutableStateOf(false) }
                        Box {
                            Surface(
                                onClick = { seasonExpanded = true },
                                shape = RoundedCornerShape(8.dp),
                                color = Color(0xFF141A2A),
                                border = androidx.compose.foundation.BorderStroke(1.dp, Color(0xFFFFC94D))
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
                                    Text("Staffel ${activeSeason ?: "?"}", color = Color(0xFFE8EEFC), fontSize = 14.sp, fontWeight = FontWeight.Bold)
                                    Spacer(Modifier.width(10.dp))
                                    Text("▾", color = Color(0xFFFFC94D), fontSize = 14.sp)
                                }
                            }
                            DropdownMenu(
                                expanded = seasonExpanded,
                                onDismissRequest = { seasonExpanded = false }
                            ) {
                                seasonKeys.forEach { sk ->
                                    DropdownMenuItem(
                                        text = {
                                            Text(
                                                "Staffel $sk",
                                                color = if (activeSeason == sk) Color(0xFFFFC94D) else Color(0xFFE8EEFC),
                                                fontWeight = if (activeSeason == sk) FontWeight.Bold else FontWeight.Normal
                                            )
                                        },
                                        onClick = { selectedSeason = sk.toIntOrNull(); seasonExpanded = false }
                                    )
                                }
                            }
                        }
                        Spacer(Modifier.height(16.dp))
                    }
                    // Episoden der gewählten Staffel
                    val eps = activeSeason?.let { episodes[it] }.orEmpty()
                    // Wiedergabeliste: Episoden der Staffel numerisch sortiert => Auto-Advance
                    val playlist = eps.sortedBy { it.episodeNum?.toIntOrNull() ?: Int.MAX_VALUE }
                    items(playlist) { ep ->
                        val idx = playlist.indexOfFirst { it.id == ep.id }
                        var epFocused by remember { mutableStateOf(false) }
                        val ctx = androidx.compose.ui.platform.LocalContext.current
                        val dlId = "series:${ep.id}"
                        val dl = VodDownloader.items.firstOrNull { it.id == dlId }
                        val dlState = when {
                            dl == null -> "idle"
                            dl.status == "complete" -> "done"
                            dl.status == "running" -> "running"
                            dl.status == "paused" -> "paused"
                            else -> "error"
                        }
                        val epTitle = ep.title ?: "Episode ${ep.episodeNum}"
                        val epResume = remember(ep.id) { ResumeStore.position(ctx, "series:${ep.id}") }
                        val epCanResume = epResume > 30_000L
                        // Queue-URLs ueber die EIGENE Line der Serie bauen — vm.creds
                        // (primaer) konnte bei mehreren Providern die falsche Line
                        // erwischen (Bug-Report P2-5).
                        fun buildList(fromStartEpId: String?): List<VodPlayback> =
                            playlist.map { e ->
                                VodPlayback(
                                    vm.episodeUrlFor(show, e),
                                    e.title ?: "${show.name} S${activeSeason}E${e.episodeNum}",
                                    key = "series:${e.id}",
                                    fromStart = e.id == fromStartEpId
                                )
                            }
                        // Ganze Zeile = Container (nicht klickbar). Der Titel-Bereich ist
                        // ein EIGENER Knopf, die kleinen Knöpfe rechts sind seine
                        // GESCHWISTER — als Kinder eines klickbaren Surface käme das
                        // D-Pad der Fernbedienung nicht an sie heran.
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = if (epFocused) Color(0xFF1A2238) else Color(0xFF10141F),
                            border = if (epFocused) androidx.compose.foundation.BorderStroke(2.dp, Color(0xFFFFC94D)) else null,
                            modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp)
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Surface(
                                    onClick = { if (vm.providerAt(show.providerIndex) != null) onPlaySeries(buildList(null), idx) },
                                    color = Color.Transparent,
                                    shape = RoundedCornerShape(10.dp),
                                    modifier = Modifier.weight(1f).onFocusChanged { epFocused = it.isFocused }
                                ) {
                                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                                        Text("S${activeSeason ?: "?"}E${ep.episodeNum ?: "-"}", color = Color(0xFF55648A), fontSize = 13.sp, fontWeight = FontWeight.Bold, modifier = Modifier.width(56.dp))
                                        Text(epTitle, color = Color(0xFFE8EEFC), fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                                        if (epCanResume) {
                                            Spacer(Modifier.width(8.dp))
                                            Text("bei ${epResume / 60000} Min", color = Color(0xFF55648A), fontSize = 12.sp)
                                        }
                                        Spacer(Modifier.width(10.dp))
                                        Text("▶", color = if (epFocused) Color(0xFFFFC94D) else Color(0xFF8FA3C8), fontSize = 14.sp)
                                    }
                                }
                                // "von Anfang an" — bei JEDER Folge (Smarty: Button muss bei allen Serien da sein,
                                // nicht nur bei angefangenen). Bei Folgen ohne gespeicherte Position ist der
                                // clear harmlos und fromStart=true startet ohnehin bei 0.
                                var rsFocus by remember(ep.id) { mutableStateOf(false) }
                                Surface(
                                    onClick = {
                                        if (vm.providerAt(show.providerIndex) != null) {
                                            ResumeStore.clear(ctx, "series:${ep.id}")
                                            onPlaySeries(buildList(ep.id), idx)
                                        }
                                    },
                                    shape = RoundedCornerShape(8.dp),
                                    color = if (rsFocus) Color(0xFFFFC94D) else Color(0xFF0B0E14),
                                    border = androidx.compose.foundation.BorderStroke(1.dp, Color(0xFFFFC94D)),
                                    modifier = Modifier.onFocusChanged { rsFocus = it.isFocused }
                                ) {
                                    Text(
                                        "↺ Von Anfang",
                                        color = if (rsFocus) Color(0xFF0B0E14) else Color(0xFFFFC94D),
                                        fontSize = 12.sp, fontWeight = FontWeight.Bold,
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                                    )
                                }
                                Spacer(Modifier.width(10.dp))
                                // Download-Knopf (pro Episode): offline speichern / Status
                                var dlFocus by remember { mutableStateOf(false) }
                                Surface(
                                    onClick = {
                                        if (vm.providerAt(show.providerIndex) != null) {
                                            val url = vm.episodeUrlFor(show, ep)
                                            when (dlState) {
                                                "idle", "error" -> VodDownloader.start(ctx, dlId, "${show.name} S${activeSeason}E${ep.episodeNum} - ${epTitle}", url, ep.containerExtension ?: "mp4", show.providerIndex)
                                                "running" -> VodDownloader.pause(dlId)
                                                "paused" -> VodDownloader.resume(ctx, dlId)
                                                "done" -> { /* bereits heruntergeladen */ }
                                            }
                                        }
                                    },
                                    shape = RoundedCornerShape(8.dp),
                                    color = if (dlFocus) Color(0xFF1A2238) else Color(0xFF0B0E14),
                                    border = androidx.compose.foundation.BorderStroke(1.dp, when (dlState) {
                                        "done" -> Color(0xFF6FCF9F)
                                        "running", "paused" -> Color(0xFFFFC94D)
                                        else -> Color(0xFF3A4666)
                                    }),
                                    modifier = Modifier.onFocusChanged { dlFocus = it.isFocused }
                                ) {
                                    Text(
                                        when (dlState) {
                                            "idle" -> "⬇"
                                            "running" -> "${(dl?.progress?.times(100)?.toInt() ?: 0)}%"
                                            "paused" -> "▶"
                                            "done" -> "✓"
                                            else -> "⚠"
                                        },
                                        color = when (dlState) {
                                            "done" -> Color(0xFF6FCF9F)
                                            "running", "paused" -> Color(0xFFFFC94D)
                                            "error" -> Color(0xFFFF6B6B)
                                            else -> Color(0xFF8FA3C8)
                                        },
                                        fontSize = 14.sp, fontWeight = FontWeight.Bold,
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                                    )
                                }
                                Spacer(Modifier.width(14.dp))
                            }
                        }
                    }
                }
            }
        }
    }
}

// ---------- Film-Detailseite ----------

/** Jahr aus dem Filmtitel ziehen ("EN - Foo (2026)" -> "2026"), sonst aus added-Timestamp. */
fun movieYear(movie: VodStream): String {
    val m = Regex("\\((\\d{4})\\)").find(movie.name)
    if (m != null) return m.groupValues[1]
    val added = movie.added?.toLongOrNull() ?: return ""
    val cal = java.util.Calendar.getInstance()
    cal.timeInMillis = added * 1000L
    return cal.get(java.util.Calendar.YEAR).toString()
}

/**
 * Button im Film-/Serien-Detail.
 *
 * Der Fokus war praktisch unsichtbar, weil alle Buttons dauerhaft einen goldenen
 * 1dp-Rahmen hatten — man konnte nicht erkennen, wo man gerade steht. Hier:
 *   - ohne Fokus: dezenter Rahmen
 *   - mit Fokus:  3dp goldener Rahmen + hellerer Hintergrund
 *   - disabled:   gedämpft, nicht fokussierbar
 */
@Composable
fun DetailButton(
    text: String,
    onClick: () -> Unit,
    primary: Boolean = false,
    enabled: Boolean = true,
    subtitle: String? = null,
    focusRequester: FocusRequester? = null
) {
    var focused by remember { mutableStateOf(false) }
    val bg = when {
        !enabled -> Color(0xFF1A1F2E)
        primary -> if (focused) Color(0xFFFFD97A) else Color(0xFFFFC94D)
        focused -> Color(0xFF2A3450)
        else -> Color(0xFF141A2A)
    }
    val fg = when {
        !enabled -> Color(0xFF5A6478)
        primary -> Color(0xFF0B0E14)
        focused -> Color(0xFFFFD97A)
        else -> Color(0xFFE8EEFC)
    }
    Surface(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(12.dp),
        color = bg,
        border = androidx.compose.foundation.BorderStroke(
            width = if (focused && enabled) 3.dp else 1.dp,
            color = when {
                !enabled -> Color(0xFF2A3245)
                focused -> Color(0xFFFFD97A)
                primary -> Color(0xFFFFC94D)
                else -> Color(0xFF3A4666)
            }
        ),
        modifier = Modifier
            .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
            .onFocusChanged { focused = it.isFocused }
    ) {
        Column(
            Modifier.padding(horizontal = 28.dp, vertical = 13.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(text, color = fg, fontSize = 17.sp, fontWeight = FontWeight.Bold)
            subtitle?.let {
                Text(it, color = if (!enabled) Color(0xFF4A5468) else Color(0xFF8FA3C8), fontSize = 12.sp)
            }
        }
    }
}

/** Liegt ein echtes externes Speichermedium (USB/SD) vor? Interner Speicher zaehlt NICHT. */
fun hasExternalStorage(ctx: android.content.Context): Boolean {
    return runCatching {
        val dirs = ctx.getExternalFilesDirs(null)
        dirs.size > 1 && dirs[1] != null
    }.getOrDefault(false)
}

@Composable
fun MovieDetail(
    vm: MainViewModel,
    movie: VodStream,
    onPlay: (VodPlayback) -> Unit,
    onBack: () -> Unit
) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val playFocus = remember { FocusRequester() }

    // TMDB-Metadaten (Beschreibung, Genres, Laufzeit) via Backend-Proxy laden
    var tmdbMeta by remember { mutableStateOf<TmdbMeta.MovieMeta?>(null) }
    var tmdbTried by remember { mutableStateOf(false) }
    LaunchedEffect(movie.streamId) {
        tmdbTried = true
        tmdbMeta = kotlinx.coroutines.withContext(Dispatchers.IO) {
            movie.tmdb?.takeIf { it.isNotBlank() }?.let { TmdbMeta.fetchMovie(it) }
        }
    }

    // Fokus beim Öffnen auf "Abspielen" legen
    LaunchedEffect(Unit) {
        kotlinx.coroutines.delay(120)
        runCatching { playFocus.requestFocus() }
    }

    Row(Modifier.fillMaxSize().background(Color(0xFF0B0E14)).padding(40.dp)) {
        // Cover links
        Box(
            Modifier
                .width(320.dp)
                .aspectRatio(2f / 3f)
                .clip(RoundedCornerShape(16.dp))
                .background(Color(0xFF141A2A))
        ) {
            AsyncImage(model = movie.poster(), contentDescription = movie.name, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        }
        Spacer(Modifier.width(40.dp))

        // Infos rechts
        Column(Modifier.weight(1f)) {
            // Kopfzeile: Zurück links, "Meine Liste" rechts. Der Merken-Knopf
            // sitzt hier statt bei den Action-Buttons: die Infospalte scrollt
            // nicht, jede zusaetzliche Zeile wuerde die Beschreibung abschneiden.
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                TextButton(onClick = onBack) {
                    Text("← Zurück", color = Color(0xFF8FA3C8), fontSize = 15.sp)
                }
                Spacer(Modifier.weight(1f))
                DetailButton(
                    text = if (vm.isMarked("movie", movie.streamId)) "✓ In meiner Liste" else "＋ Meine Liste",
                    onClick = { vm.toggleWatch(WatchItem.fromMovie(movie)) }
                )
            }
            Spacer(Modifier.height(8.dp))
            Text(
                movie.name,
                color = Color(0xFFE8EEFC), fontSize = 28.sp, fontWeight = FontWeight.Bold,
                maxLines = 2, overflow = TextOverflow.Ellipsis
            )
            Spacer(Modifier.height(10.dp))
            // Meta-Zeile: Jahr · Kategorie · Bewertung
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                val year = movieYear(movie)
                if (year.isNotBlank()) Text(year, color = Color(0xFF6B7A99), fontSize = 15.sp)
                if (movie.categoryName.isNotBlank()) Text(movie.categoryName, color = Color(0xFF6B7A99), fontSize = 15.sp)
                movie.rating5Based?.let { r ->
                    if (r > 0) {
                        Text(
                            "★ ${String.format("%.1f", r)}",
                            color = Color(0xFF0B0E14), fontSize = 14.sp, fontWeight = FontWeight.Bold,
                            modifier = Modifier.background(Color(0xFFFFC94D), RoundedCornerShape(6.dp)).padding(horizontal = 8.dp, vertical = 3.dp)
                        )
                    }
                }
            }
            Spacer(Modifier.height(18.dp))

            // Action-Buttons: Abspielen (bzw. Fortsetzen) + Trailer
            Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                val resumePos = remember(movie.streamId) { ResumeStore.position(ctx, "movie:${movie.streamId}") }
                val canResume = resumePos > 30_000L  // unter 30s lohnt Fortsetzen nicht
                DetailButton(
                    text = if (canResume) "▶ Fortsetzen" else "▶ Abspielen",
                    subtitle = if (canResume) "bei ${resumePos / 60000} Min" else null,
                    primary = true,
                    focusRequester = playFocus,
                    onClick = {
                        // URL ueber den Provider-Index des Films (Multi-Line, Bug-Report P2-5)
                        val url = vm.movieUrlFor(movie)
                        if (url.isBlank()) return@DetailButton
                        onPlay(VodPlayback(url, movie.name, key = "movie:${movie.streamId}", startPosMs = if (canResume) resumePos else 0L))
                    }
                )
                if (canResume) {
                    // Zweiter Button: von vorne beginnen (löscht die gespeicherte Position)
                    DetailButton(
                        text = "↺ Von vorne",
                        onClick = {
                            val url = vm.movieUrlFor(movie)
                            if (url.isBlank()) return@DetailButton
                            ResumeStore.clear(ctx, "movie:${movie.streamId}")
                            onPlay(VodPlayback(url, movie.name, key = "movie:${movie.streamId}", startPosMs = 0L, fromStart = true))
                        }
                    )
                }
                if (movie.hasTrailer()) {
                    DetailButton(
                        text = "▶ Trailer",
                        onClick = {
                            // YouTube-Trailer öffnen (App oder Browser)
                            runCatching {
                                val url = "https://www.youtube.com/watch?v=${movie.trailer}"
                                ctx.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url)))
                            }
                        }
                    )
                }
                // Download-Button: VOD lokal speichern (mit Resume-Support)
                // Ohne echtes externes Medium (USB/SD) wird nicht auf den internen
                // Speicher ausgewichen — der Stick ist randvoll. Button bleibt
                // ausgegraut mit Hinweis.
                val dl = VodDownloader.items.firstOrNull { it.id == "movie:${movie.streamId}" }
                val dlState = when {
                    dl == null -> "idle"
                    dl.status == "complete" -> "done"
                    dl.status == "running" -> "running"
                    dl.status == "paused" -> "paused"
                    else -> "error"
                }
                val hasStorage = remember { hasExternalStorage(ctx) }
                DetailButton(
                    text = when {
                        !hasStorage && dlState == "idle" -> "⬇ Herunterladen"
                        dlState == "idle" -> "⬇ Herunterladen"
                        dlState == "running" -> "⏸ ${(dl?.progress?.times(100)?.toInt() ?: 0)}%"
                        dlState == "paused" -> "▶ Fortsetzen"
                        dlState == "done" -> "✓ Heruntergeladen"
                        else -> "⚠ Erneut versuchen"
                    },
                    subtitle = if (!hasStorage && dlState == "idle") "Kein Speichermedium vorhanden" else null,
                    enabled = hasStorage || dlState != "idle",
                    onClick = {
                        // Download-URL vom Provider des Films; persistiert wird sie
                        // nicht mehr (Credentials!) — Resume baut sie neu (P2-5/P2-14).
                        val url = vm.movieUrlFor(movie)
                        if (url.isBlank()) return@DetailButton
                        when (dlState) {
                            "idle", "error" -> VodDownloader.start(ctx, "movie:${movie.streamId}", movie.name, url, movie.containerExtension ?: "mp4", movie.providerIndex)
                            "running" -> VodDownloader.pause("movie:${movie.streamId}")
                            "paused" -> VodDownloader.resume(ctx, "movie:${movie.streamId}")
                            "done" -> { /* bereits heruntergeladen */ }
                        }
                    }
                )
            }
            Spacer(Modifier.height(20.dp))

            // Beschreibung: TMDB-Metadaten (via Backend-Proxy), sonst Platzhalter
            when {
                tmdbMeta?.overview != null -> {
                    tmdbMeta?.tagline?.let {
                        Text(it, color = Color(0xFFFFC94D), fontSize = 15.sp, fontStyle = androidx.compose.ui.text.font.FontStyle.Italic)
                        Spacer(Modifier.height(6.dp))
                    }
                    // Genres + Laufzeit als Meta-Chips
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        tmdbMeta?.runtime?.let { rt ->
                            Text("${rt} Min", color = Color(0xFF0B0E14), fontSize = 12.sp, fontWeight = FontWeight.Bold,
                                modifier = Modifier.background(Color(0xFF55648A), RoundedCornerShape(6.dp)).padding(horizontal = 8.dp, vertical = 3.dp))
                        }
                        tmdbMeta?.genres?.take(3)?.forEach { g ->
                            Text(g, color = Color(0xFF8FA3C8), fontSize = 12.sp,
                                modifier = Modifier.background(Color(0xFF141A2A), RoundedCornerShape(6.dp)).padding(horizontal = 8.dp, vertical = 3.dp))
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                    Text(
                        tmdbMeta?.overview ?: "",
                        color = Color(0xFFB8C4DE), fontSize = 15.sp, lineHeight = 22.sp
                    )
                }
                movie.tmdb.isNullOrBlank() -> Text(
                    "Dieser Anbieter liefert keine Inhaltsbeschreibung für diesen Titel.",
                    color = Color(0xFF55648A), fontSize = 14.sp, maxLines = 2, overflow = TextOverflow.Ellipsis
                )
                else -> Text(
                    if (tmdbTried) "Keine Beschreibung zu diesem Titel gefunden." else "Beschreibung wird geladen…",
                    color = Color(0xFF55648A), fontSize = 14.sp
                )
            }
        }
    }
}

// ---------- Kategorie-Verwaltung (Lang-OK in der VOD-Sidebar) ----------

/** Kategorie-Eintrag mit Langdruck (OK lange drücken) => Verwaltungs-Menü. */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun VodCategoryItem(
    cat: Category,
    selected: Boolean,
    onClick: () -> Unit,
    onLongPress: () -> Unit,
    onMenu: (() -> Unit)? = null,
    label: String = cat.name
) {
    var focused by remember { mutableStateOf(false) }
    Surface(
        color = when {
            selected -> Color(0xFF0A0D16)
            focused -> Color(0xFF1B2438)
            else -> Color.Transparent
        },
        shape = MaterialTheme.shapes.medium,
        border = if (focused) androidx.compose.foundation.BorderStroke(2.dp, Color(0xFFFFC94D)) else null,
        modifier = Modifier.fillMaxWidth()
            .onFocusChanged { focused = it.isFocused }
            // FireTV: MENU-Taste => Kategorie verwalten (Sortieren/Ausblenden/Umbenennen)
            .onPreviewKeyEvent { e ->
                val m = onMenu
                if (m != null && e.key == Key.Menu && e.type == KeyEventType.KeyDown) { m(); true } else false
            }
            .combinedClickable(onClick = onClick, onLongClick = onLongPress)
    ) {
        // Siehe CategoryItem: Balken-hoehe braucht IntrinsicSize.Min (P3-27).
        Row(Modifier.height(IntrinsicSize.Min)) {
            if (selected) Box(Modifier.width(5.dp).fillMaxHeight().background(Color(0xFFFFC94D)))
            Text(
                label.ifBlank { cat.name },
                color = when {
                    selected -> Color(0xFFFFC94D)
                    focused -> Color(0xFFE8EEFC)
                    else -> Color(0xFF8FA3C8)
                },
                fontSize = 14.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp).weight(1f)
            )
            if (CategoryPrefs.isHidden(hiddenScopeFor(cat), cat.id)) {
                Text("👁", fontSize = 12.sp, modifier = Modifier.padding(end = 10.dp))
            }
        }
    }
}

/** Hilfs-Dummy: hidden-Markierung im Item brauchen wir nicht anzeigen — Scope kommt vom Aufrufer. */
private var currentScope = "movies"
private fun hiddenScopeFor(@Suppress("UNUSED_PARAMETER") cat: Category): String = currentScope

/**
 * Kategorie-Verwaltung (Langdruck-OK in der VOD-Sidebar).
 * Modi: 0 = Einzel-Kategorie (Sort/Umbenennen/Ausblenden),
 *       1 = Mehrfach-Markierung (Block-Sort/Mehrfach-Ausblenden),
 *       2 = Umbenennen (Textfeld).
 */
@Composable
fun CategoryMenuDialog(scope: String, cat: Category, cats: List<Category>, onDismiss: () -> Unit) {
    var mode by remember { mutableStateOf(0) }
    var marked by remember { mutableStateOf(setOf(cat.id)) }
    var label by remember { mutableStateOf(CategoryPrefs.customLabel(scope, cat.id) ?: cat.name) }
    var refresh by remember { mutableStateOf(0) }
    val visible = remember(cats, refresh) { CategoryPrefs.applyTo(scope, cats) }
    val hasCustom = remember(refresh) { CategoryPrefs.customLabel(scope, cat.id) != null }
    val renameFocus = remember { FocusRequester() }
    val kbd = LocalSoftwareKeyboardController.current
    LaunchedEffect(mode) {
        if (mode == 2) { kotlinx.coroutines.delay(150); runCatching { renameFocus.requestFocus() } }
        if (mode == 0) runCatching { kbd?.hide() }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                when (mode) {
                    0 -> CategoryPrefs.labelOf(scope, cat)
                    1 -> "Kategorien markieren (${marked.size} gewählt)"
                    else -> "Kategorie umbenennen"
                },
                color = Color(0xFFE8EEFC), fontSize = 18.sp, fontWeight = FontWeight.Bold,
                maxLines = 2, overflow = TextOverflow.Ellipsis
            )
        },
        text = {
            when (mode) {
                0 -> Column {
                    Text("Kategorie sortieren, umbenennen oder ausblenden",
                        color = Color(0xFF6B7A99), fontSize = 13.sp)
                    Spacer(Modifier.height(16.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        MenuBtn("▲ Nach oben") { CategoryPrefs.moveUp(scope, cat.id, cats); refresh++; onDismiss() }
                        MenuBtn("▼ Nach unten") { CategoryPrefs.moveDown(scope, cat.id, cats); refresh++; onDismiss() }
                    }
                    Spacer(Modifier.height(10.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        MenuBtn("✏️ Umbenennen") {
                            label = CategoryPrefs.customLabel(scope, cat.id) ?: cat.name
                            mode = 2
                        }
                        if (hasCustom) {
                            MenuBtn("🔁 Name zurücksetzen", fg = Color(0xFF8FA3C8)) {
                                CategoryPrefs.setLabel(scope, cat.id, null); refresh++
                            }
                        }
                        MenuBtn("🎯 Mehrere markieren") {
                            marked = setOf(cat.id); mode = 1
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        MenuBtn("🚫 Ausblenden", fg = Color(0xFFFF9B9B), bg = Color(0xFF2A1A1A), bd = Color(0xFF664444)) {
                            CategoryPrefs.hide(scope, cat.id); refresh++; onDismiss()
                        }
                        MenuBtn("👁 Alle wieder einblenden", fg = Color(0xFF8FA3C8)) {
                            CategoryPrefs.unhideAll(scope); refresh++; onDismiss()
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    MenuBtn("♻️ Alles zurücksetzen (Reihenfolge · Namen · Ausblenden)", fg = Color(0xFF8FA3C8)) {
                        CategoryPrefs.resetAll(scope); refresh++
                    }
                }
                1 -> Column {
                    Text("Anklicken markiert. ", color = Color(0xFF6B7A99), fontSize = 13.sp)
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        MiniBtn("✅ Alle markieren") { marked = visible.map { it.id }.toSet() }
                        MiniBtn("⬜ Aufheben") { marked = emptySet() }
                        MiniBtn("👁 Alle einblenden") { CategoryPrefs.unhideAll(scope); refresh++ }
                    }
                    Spacer(Modifier.height(6.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        MiniBtn("▲ Block oben (${marked.size})") {
                            if (marked.isNotEmpty()) { CategoryPrefs.moveBlock(scope, marked.toList(), cats, true); refresh++ }
                        }
                        MiniBtn("▼ Block unten (${marked.size})") {
                            if (marked.isNotEmpty()) { CategoryPrefs.moveBlock(scope, marked.toList(), cats, false); refresh++ }
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        MiniBtn("🚫 Nur Markierte behalten", red = true) {
                            val toHide = visible.filter { it.id !in marked }.map { it.id }
                            if (toHide.isNotEmpty()) { CategoryPrefs.hideMany(scope, toHide); refresh++ }
                        }
                        MiniBtn("🚫 Markierte ausblenden (${marked.size})", red = true) {
                            if (marked.isNotEmpty()) { CategoryPrefs.hideMany(scope, marked.toList()); refresh++ }
                        }
                        MiniBtn("✓ Fertig", gold = true) { onDismiss() }
                    }
                    Spacer(Modifier.height(8.dp))
                    Text("Markiert: ${marked.size} von ${visible.size}",
                        color = Color(0xFF8FA3C8), fontSize = 12.sp)
                    Spacer(Modifier.height(8.dp))
                    BoxWithConstraints {
                        // Variabel zur Screen-Höhe: bis 60 % des Dialogs, aber
                        // mindestens die Liste unter den Buttons (TV: 1080p).
                        val maxList = (maxHeight * 0.62f).coerceIn(300.dp, 520.dp)
                        // Namen EINMAL vorab holen statt pro Zeile und Frame.
                        // labelOf() liest SharedPreferences — bei 50+ Eintraegen
                        // und einem Tastendruck waren das 50 Dateizugriffe.
                        val namen = remember(visible, refresh) {
                            visible.associate { it.id to CategoryPrefs.labelOf(scope, it) }
                        }
                        val focusedRowId = remember { mutableStateOf<String?>(null) }
                        // LazyColumn statt Column+verticalScroll: nur sichtbare
                        // Zeilen werden gebaut und gehalten. Die alte Variante
                        // hielt ALLE Zeilen gleichzeitig — auf einem 874-MB-Stick
                        // der Grund, warum das Abwaehlen haengen blieb.
                        LazyColumn(
                            modifier = Modifier
                                .heightIn(max = maxList)
                                .fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            items(visible, key = { it.id }) { c ->
                                val isMarked = c.id in marked
                                val rowF = (focusedRowId.value == c.id)
                                Surface(
                                    onClick = { marked = if (isMarked) marked - c.id else marked + c.id },
                                    shape = RoundedCornerShape(8.dp),
                                    color = when {
                                        rowF -> if (isMarked) Color(0xFF2A3A66) else Color(0xFF243055)
                                        isMarked -> Color(0xFF1E2A45)
                                        else -> Color(0xFF141A2A)
                                    },
                                    border = when {
                                        rowF -> androidx.compose.foundation.BorderStroke(2.dp, Color(0xFFFFC94D))
                                        isMarked -> androidx.compose.foundation.BorderStroke(1.dp, Color(0xFFFFC94D))
                                        else -> null
                                    },
                                    modifier = Modifier.fillMaxWidth()
                                        .onFocusChanged {
                                            if (it.isFocused) focusedRowId.value = c.id
                                            else if (focusedRowId.value == c.id) focusedRowId.value = null
                                        }
                                ) {
                                    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 9.dp)) {
                                        Text(if (isMarked) "☑" else "☐", fontSize = 16.sp, color = Color(0xFFE8EEFC))
                                        Spacer(Modifier.width(10.dp))
                                        Text(namen[c.id] ?: c.name,
                                            color = if (isMarked) Color(0xFFE8EEFC) else Color(0xFF8FA3C8),
                                            fontSize = 14.sp,
                                            fontWeight = if (isMarked) FontWeight.SemiBold else FontWeight.Normal,
                                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f))
                                    }
                                }
                            }
                        }
                    }
                }

                else -> Column {
                    Text("Neuen Namen für die Kategorie eingeben (leer = Original-Name).",
                        color = Color(0xFF6B7A99), fontSize = 13.sp)
                    Spacer(Modifier.height(12.dp))
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = Color(0xFF141A2A),
                        border = androidx.compose.foundation.BorderStroke(1.dp, Color(0xFF3A4666))
                    ) {
                        TextField(
                            value = label,
                            onValueChange = { label = it },
                            modifier = Modifier.fillMaxWidth()
                                .focusRequester(renameFocus)
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            singleLine = true,
                            placeholder = { Text(cat.name, color = Color(0xFF55627F)) },
                            colors = TextFieldDefaults.colors(
                                focusedTextColor = Color(0xFFE8EEFC),
                                unfocusedTextColor = Color(0xFFE8EEFC),
                                focusedContainerColor = Color.Transparent,
                                unfocusedContainerColor = Color.Transparent,
                                focusedIndicatorColor = Color.Transparent,
                                unfocusedIndicatorColor = Color.Transparent
                            )
                        )
                    }
                }
            }
        },
        confirmButton = {
            if (mode == 2) {
                TextButton(onClick = {
                    val t = label.trim()
                    CategoryPrefs.setLabel(scope, cat.id, t.ifEmpty { null })
                    refresh++; onDismiss()
                }) { Text("Speichern", color = Color(0xFFFFC94D), fontSize = 15.sp) }
            }
        },
        dismissButton = {
            if (mode != 2) {
                TextButton(onClick = onDismiss) { Text("Schließen", color = Color(0xFF6B7A99)) }
            }
        },
        containerColor = Color(0xFF10141F),
        // TV: volle, vom Bildschirm angepasste Breite statt Material-Auto-Breite —
        // sonst liegt das Menü am Rand und die Markier-Liste ist nicht lesbar.
        modifier = Modifier.fillMaxWidth(0.92f),
        properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)
    )
}

@Composable
private fun MenuBtn(
    text: String,
    fg: Color = Color(0xFFE8EEFC),
    bg: Color = Color(0xFF141A2A),
    bd: Color = Color(0xFF3A4666),
    onClick: () -> Unit
) {
    // TV-Fokus: deutlicher Gold-Rahmen + hellerer Grund + hellerer Text
    val focused = remember { mutableStateOf(false) }
    val isGold = (bg == Color(0xFFFFC94D))
    val ring = if (isGold) Color(0xFF1A2238) else Color(0xFFFFC94D)
    val bgF = if (isGold) Color(0xFFFFD975) else Color(0xFF1B2438)
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(10.dp),
        color = if (focused.value) bgF else bg,
        border = androidx.compose.foundation.BorderStroke(
            if (focused.value) 2.dp else 1.dp,
            if (focused.value) ring else bd
        ),
        modifier = Modifier.onFocusChanged { focused.value = it.isFocused }
    ) {
        Text(text, color = if (focused.value && isGold) Color(0xFFFFFFFF) else fg, fontSize = 14.sp,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp))
    }
}
@Composable
private fun MiniBtn(text: String, red: Boolean = false, gold: Boolean = false, onClick: () -> Unit) {
    val label = text
    val fg = when { gold -> Color(0xFF0A0D16); red -> Color(0xFFFF9B9B); else -> Color(0xFFE8EEFC) }
    val bg = when { gold -> Color(0xFFFFC94D); red -> Color(0xFF2A1A1A); else -> Color(0xFF141A2A) }
    val bd = when { gold -> Color(0xFFFFC94D); red -> Color(0xFF664444); else -> Color(0xFF3A4666) }
    // TV-Fokus: deutlicher Rahmen (non-gold: Gold-Ring, gold: dunkler Ring)
    val focused = remember { mutableStateOf(false) }
    val ring = if (gold) Color(0xFF1A2238) else Color(0xFFFFC94D)
    val bgF = if (gold) Color(0xFFFFD975) else if (red) Color(0xFF3A2424) else Color(0xFF1B2438)
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(7.dp),
        color = if (focused.value) bgF else bg,
        border = androidx.compose.foundation.BorderStroke(
            if (focused.value) 2.dp else 1.dp,
            if (focused.value) ring else bd
        ),
        modifier = Modifier.onFocusChanged { focused.value = it.isFocused }
    ) {
        Text(label, color = fg, fontSize = 12.sp,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp))
    }
}


// ---------- Downloads-Übersicht (offline verfügbare VOD-Titel) ----------

@Composable
fun DownloadsScreen(
    appCtx: android.content.Context,
    onPlay: (VodPlayback) -> Unit,
    onBack: () -> Unit
) {
    val ctx = appCtx
    // Reaktiv auf die Downloader-Liste reagieren (Compose-State).
    val items = VodDownloader.items
    val finished = items.filter { it.status == "complete" }
    var deleteConfirmFor by remember { mutableStateOf<DownloadItem?>(null) }

    Column(Modifier.fillMaxSize()) {
        // Kopfzeile
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 20.dp)
        ) {
            Column(Modifier.weight(1f)) {
                Text("Downloads", color = Color(0xFFE8EEFC), fontSize = 24.sp, fontWeight = FontWeight.Bold)
                Text(
                    if (finished.isEmpty()) "Keine offline verfügbaren Titel"
                    else "${finished.size} offline verfügbar",
                    color = Color(0xFF6B7A99), fontSize = 12.sp
                )
            }
            TextButton(onClick = onBack) { Text("← Zurück", color = Color(0xFF8FA3C8), fontSize = 16.sp) }
        }

        if (finished.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("📥", fontSize = 44.sp)
                    Spacer(Modifier.height(12.dp))
                    Text("Noch keine Downloads", color = Color(0xFFE8EEFC), fontSize = 18.sp, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "In der Filmdetailseite „⬇ Herunterladen“ wählen,\num einen Film offline verfügbar zu machen.",
                        color = Color(0xFF6B7A99), fontSize = 14.sp, textAlign = TextAlign.Center
                    )
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(horizontal = 32.dp, vertical = 8.dp)
            ) {
                items(finished, key = { it.id }) { d ->
                    val file = VodDownloader.localFile(ctx, d.id)
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth().padding(vertical = 10.dp)
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(d.title, color = Color(0xFFE8EEFC), fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Spacer(Modifier.height(3.dp))
                            Text(
                                "✓ offline · ${d.downloadedBytes / 1024 / 1024} MB",
                                color = Color(0xFF6FCF9F), fontSize = 12.sp
                            )
                        }
                        Spacer(Modifier.width(16.dp))
                        // Abspielen (nur wenn Datei wirklich da)
                        Surface(
                            onClick = {
                                if (file != null) {
                                    onPlay(VodPlayback(file.toURI().toString(), d.title, key = "vod:download:${d.id}", startPosMs = 0L))
                                }
                            },
                            enabled = file != null,
                            shape = RoundedCornerShape(10.dp),
                            color = Color(0xFF141A2A),
                            border = androidx.compose.foundation.BorderStroke(1.dp, Color(0xFFFFC94D))
                        ) {
                            Text("▶ Abspielen", color = Color(0xFFFFC94D), fontSize = 14.sp, fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp))
                        }
                        Spacer(Modifier.width(10.dp))
                        TextButton(onClick = { deleteConfirmFor = d }) {
                            Text("🗑 Löschen", color = Color(0xFFFF6B6B), fontSize = 14.sp)
                        }
                    }
                }
            }
        }
    }

    // Lösch-Bestätigung
    deleteConfirmFor?.let { d ->
        AlertDialog(
            onDismissRequest = { deleteConfirmFor = null },
            title = { Text("Download löschen?", color = Color(0xFFE8EEFC), fontSize = 20.sp, fontWeight = FontWeight.Bold) },
            text = { Text("„${d.title}“ (${d.downloadedBytes / 1024 / 1024} MB) wird vom Gerät entfernt.", color = Color(0xFF8FA3C8), fontSize = 14.sp) },
            confirmButton = {
                TextButton(onClick = { VodDownloader.delete(ctx, d.id); deleteConfirmFor = null }) {
                    Text("Löschen", color = Color(0xFFFF6B6B), fontSize = 15.sp)
                }
            },
            dismissButton = {
                TextButton(onClick = { deleteConfirmFor = null }) { Text("Abbrechen", color = Color(0xFF6B7A99), fontSize = 15.sp) }
            },
            containerColor = Color(0xFF10141F)
        )
    }
}

// ---------- Meine Liste (gemerkte Filme + Serien) ----------

/**
 * Merkliste als Poster-Grid.
 *
 * Bewusst ohne Kategorien-Sidebar und ohne Suchfeld: die Eintraege tragen alle
 * Daten selbst (siehe WatchItem), es gibt also nichts nachzuladen und nichts
 * zu filtern — die Liste ist per Definition kurz.
 */
@Composable
fun WatchlistGrid(
    vm: MainViewModel,
    onOpenMovie: (VodStream) -> Unit,
    onOpenSeries: (SeriesStream) -> Unit,
    onBack: () -> Unit,
    onOpenSettings: () -> Unit
) {
    // Einmal in der Composition lesen (nicht im Lazy-Grid-Scope), damit jede
    // Aenderung der Liste sicher eine Neuzeichnung ausloest.
    val entries = vm.watchItems

    Column(Modifier.fillMaxSize()) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 32.dp, vertical = 20.dp)) {
            Column(Modifier.weight(1f)) {
                Text("Meine Liste", color = Color(0xFFE8EEFC), fontSize = 24.sp, fontWeight = FontWeight.Bold)
                Text(
                    if (entries.isEmpty()) "Filme und Serien, die du dir gemerkt hast"
                    else "${entries.size} gemerkt",
                    color = Color(0xFF6B7A99), fontSize = 12.sp
                )
            }
            TextButton(onClick = onBack) { Text("←", fontSize = 22.sp, color = Color(0xFF8FA3C8)) }
            TextButton(onClick = onOpenSettings) { Text("⚙", fontSize = 22.sp, color = Color(0xFF8FA3C8)) }
        }

        if (entries.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.padding(horizontal = 60.dp)
                ) {
                    Text("＋", fontSize = 44.sp, color = Color(0xFFFFC94D), fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(12.dp))
                    Text("Noch nichts gemerkt", color = Color(0xFFE8EEFC), fontSize = 18.sp, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "Öffne einen Film oder eine Serie und tippe auf „＋ Meine Liste“.",
                        color = Color(0xFF6B7A99), fontSize = 14.sp, textAlign = TextAlign.Center
                    )
                }
            }
        } else {
            LazyVerticalGrid(
                columns = GridCells.Adaptive(minSize = 160.dp),
                contentPadding = PaddingValues(24.dp),
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
                modifier = Modifier.weight(1f)
            ) {
                items(entries, key = { it.key() }) { item ->
                    WatchlistCard(
                        item = item,
                        onOpen = {
                            // Die Detailseiten bekommen ein aus dem Eintrag
                            // rekonstruiertes Objekt — der echte Katalog-Eintrag
                            // ist nicht geladen (siehe WatchItem.toMovie).
                            if (item.kind == "series") onOpenSeries(item.toSeries())
                            else onOpenMovie(item.toMovie())
                        },
                        onRemove = { vm.toggleWatch(item) }
                    )
                }
            }
        }
    }
}

/**
 * Eine Karte der Merkliste: Poster (2:3) + Titel + Badge "Film"/"Serie".
 *
 * Der Entfernen-Knopf ist ein GESCHWISTER der klickbaren Karte, kein Kind:
 * klickbare Kinder in einem klickbaren Container bekommen auf Fire TV keinen
 * D-Pad-Fokus — dort kommt man mit der Fernbedienung nie hin.
 */
@Composable
private fun WatchlistCard(item: WatchItem, onOpen: () -> Unit, onRemove: () -> Unit) {
    var focused by remember(item.key()) { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth()) {
        Column(
            Modifier
                .onFocusChanged { focused = it.isFocused }
                .clickable(onClick = onOpen)
        ) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .aspectRatio(2f / 3f)
                    .background(Color(0xFF141A2A))
                    .border(width = if (focused) 3.dp else 0.dp, color = Color(0xFFFFC94D))
            ) {
                AsyncImage(
                    model = item.poster, contentDescription = item.name,
                    contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()
                )
                // Badge: die Liste mischt Filme und Serien — ohne Kennzeichnung
                // waere am Cover nicht erkennbar, was sich dahinter verbirgt.
                Text(
                    if (item.kind == "series") "Serie" else "Film",
                    color = Color(0xFFFFC94D), fontSize = 11.sp, fontWeight = FontWeight.Bold,
                    modifier = Modifier.align(Alignment.TopStart).padding(6.dp)
                        .background(Color(0xE60B0E14), RoundedCornerShape(6.dp))
                        .padding(horizontal = 7.dp, vertical = 2.dp)
                )
                if (focused) {
                    Text(
                        "▶", color = Color(0xFF0B0E14), fontSize = 40.sp, fontWeight = FontWeight.Bold,
                        modifier = Modifier.align(Alignment.Center)
                            .background(Color(0xFFFFC94D), RoundedCornerShape(12.dp))
                            .padding(horizontal = 18.dp, vertical = 8.dp)
                    )
                }
            }
            Text(
                item.name,
                color = if (focused) Color(0xFF0B0E14) else Color(0xFFB8C4DE),
                fontSize = 13.sp, fontWeight = FontWeight.Bold,
                maxLines = 2, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth()
                    .then(if (focused) Modifier.background(Color(0xFFFFC94D)) else Modifier)
                    .padding(10.dp)
            )
        }
        // Immer sichtbar statt nur bei Fokus: ein Knopf, der beim Hindern
        // verschwindet, reisst den Fokus mit (das Element, auf dem er steht,
        // ist dann weg). So ist er ein fester D-Pad-Stopp unter der Karte.
        Box(Modifier.fillMaxWidth().padding(top = 6.dp), contentAlignment = Alignment.TopStart) {
            MiniBtn("Entfernen", red = true, onClick = onRemove)
        }
    }
}

/**
 * Kleiner stummer Vorschau-Player fuer die Cover-Kachel (Netflix-/Prime-Stil).
 * Wird nur waehrend des Fokus gehalten, danach sofort freigegeben - deshalb
 * ein eigener ExoPlayer je Kachel und kein Teilen des Haupt-Players.
 */
@androidx.compose.runtime.Composable
private fun MiniVorschau(url: String, modifier: Modifier = Modifier) {
    var erstesBild by remember(url) { mutableStateOf(false) }
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val exo = remember(url) {
        androidx.media3.exoplayer.ExoPlayer.Builder(ctx).build().apply {
            volume = 1f   // Vorschau MIT Ton (Vorgabe Smarty 28.11.2026)
            setMediaItem(androidx.media3.common.MediaItem.fromUri(url))
            prepare()
            playWhenReady = true
            android.util.Log.i("SmartysVorschau", "start " + LogMask.url(url))
        }
    }
    androidx.compose.runtime.DisposableEffect(exo) {
        val horcher = object : androidx.media3.common.Player.Listener {
            override fun onRenderedFirstFrame() { erstesBild = true }
        }
        exo.addListener(horcher)
        onDispose {
            exo.removeListener(horcher)
            android.util.Log.i("SmartysVorschau", "stop")
            runCatching { exo.release() }
        }
    }
    androidx.compose.ui.viewinterop.AndroidView(
        factory = { c ->
            androidx.media3.ui.PlayerView(c).apply {
                player = exo
                useController = false
                isFocusable = false
                isClickable = false
            }.also { pv -> pv.resizeMode = androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_ZOOM }
        },
        modifier = modifier.alpha(if (erstesBild) 1f else 0f)
    )
}
