package io.github.vlukyanets.lemonflow.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.Box
import androidx.compose.ui.Alignment
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.res.stringResource
import io.github.vlukyanets.lemonflow.R
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.IntOffset
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.runtime.toMutableStateList
import androidx.lifecycle.viewmodel.navigation3.rememberViewModelStoreNavEntryDecorator
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberSaveableStateHolderNavEntryDecorator
import androidx.navigation3.ui.NavDisplay
import io.github.vlukyanets.lemonflow.data.AttachmentOwner
import io.github.vlukyanets.lemonflow.ui.attach.AttachmentLibraryScreen
import io.github.vlukyanets.lemonflow.ui.attach.AttachmentViewerScreen
import io.github.vlukyanets.lemonflow.ui.attach.AttachmentsScreen
import io.github.vlukyanets.lemonflow.ui.about.AboutScreen
import io.github.vlukyanets.lemonflow.ui.about.LicensesScreen
import io.github.vlukyanets.lemonflow.ui.catalog.CatalogScreen
import io.github.vlukyanets.lemonflow.ui.catalog.ItemEditorScreen
import io.github.vlukyanets.lemonflow.ui.catalog.UpcomingScreen
import io.github.vlukyanets.lemonflow.ui.day.DayScreen
import io.github.vlukyanets.lemonflow.ui.history.HistoryScreen
import io.github.vlukyanets.lemonflow.ui.history.HistorySearchScreen
import io.github.vlukyanets.lemonflow.ui.lock.isAppCovered
import io.github.vlukyanets.lemonflow.ui.search.SearchScreen
import io.github.vlukyanets.lemonflow.ui.search.SearchTarget
import io.github.vlukyanets.lemonflow.ui.settings.SettingsScreen
import kotlinx.coroutines.launch
import java.time.LocalDate

/** Navigation keys. Encoded as strings so the back stack survives rotation and process death. */
sealed interface Screen {
    data object Day : Screen
    data object Catalog : Screen
    data object Settings : Screen
    data object About : Screen
    data object Licenses : Screen
    /** [copyOf]: a new item filled in from that one (CAT-14). */
    data class ItemEditor(val itemId: String?, val projectId: String?, val copyOf: String? = null) : Screen
    data class History(val date: LocalDate) : Screen
    data class Attachments(val owner: AttachmentOwner) : Screen
    data class AttachmentViewer(val attachmentId: String) : Screen
    data object AttachmentLibrary : Screen
    data object Upcoming : Screen
    data object Search : Screen
    data object HistorySearch : Screen

    /** The tab a main screen belongs to; null for the screens opened from them. */
    val tab: Tab?
        get() = when (this) {
            Day -> Tab.DAY
            is History -> Tab.HISTORY
            Catalog -> Tab.CATALOG
            Settings -> Tab.SETTINGS
            else -> null
        }

    fun encode(): String = when (this) {
        Day -> "day"
        Catalog -> "catalog"
        Upcoming -> "upcoming"
        Search -> "search"
        HistorySearch -> "history-search"
        Settings -> "settings"
        About -> "about"
        Licenses -> "licenses"
        AttachmentLibrary -> "library"
        is ItemEditor -> "item|${itemId.orEmpty()}|${projectId.orEmpty()}|${copyOf.orEmpty()}"
        is History -> "history|$date"
        is Attachments -> "attachments|${if (owner is AttachmentOwner.Item) "item" else "project"}|${owner.id}"
        is AttachmentViewer -> "attachment|$attachmentId"
    }

    companion object {
        fun decode(value: String): Screen = when {
            value == "catalog" -> Catalog
            value == "upcoming" -> Upcoming
            value == "search" -> Search
            value == "history-search" -> HistorySearch
            value == "settings" -> Settings
            value == "about" -> About
            value == "licenses" -> Licenses
            value == "library" -> AttachmentLibrary
            value.startsWith("attachments|") -> value.split("|").let {
                Attachments(if (it[1] == "item") AttachmentOwner.Item(it[2]) else AttachmentOwner.Project(it[2]))
            }
            value.startsWith("attachment|") -> AttachmentViewer(value.removePrefix("attachment|"))
            value.startsWith("item|") -> value.split("|").let { ItemEditor(it[1].ifEmpty { null }, it[2].ifEmpty { null }, it.getOrNull(3)?.ifEmpty { null }) }
            value.startsWith("history|") -> History(LocalDate.parse(value.removePrefix("history|")))
            else -> Day
        }
    }
}

private val BackStackSaver = listSaver<SnapshotStateList<Screen>, String>(
    save = { stack -> stack.map { it.encode() } },
    restore = { saved -> saved.map(Screen::decode).toMutableStateList() },
)

// The library default is a 700 ms crossfade (and a scale-down on predictive back), which shows the
// window through both screens. Opaque horizontal slides instead, like the system activity transitions.
private val SlideSpec = tween<IntOffset>(durationMillis = 300, easing = FastOutSlowInEasing)

/** Back: the top screen slides out to the right above the one it uncovers. */
private fun popTransition(): ContentTransform =
    (slideInHorizontally(SlideSpec) { -it / 4 } togetherWith slideOutHorizontally(SlideSpec) { it })
        .apply { targetContentZIndex = -1f }

/**
 * Moves with their own transitions. Paging between days: an earlier day comes in from the left,
 * a later one from the right. Switching tabs: a short crossfade, the island staying in place.
 */
private enum class Move { EARLIER, LATER, TAB }

private fun moveTransition(move: Move): ContentTransform {
    if (move == Move.TAB) return fadeIn(tween(200)) togetherWith fadeOut(tween(200))
    val sign = if (move == Move.EARLIER) -1 else 1
    return slideInHorizontally(SlideSpec) { sign * it } togetherWith slideOutHorizontally(SlideSpec) { -sign * it }
}

@Composable
fun AppNavigation() {
    val backStack = rememberSaveable(saver = BackStackSaver) { mutableListOf<Screen>(Screen.Day).toMutableStateList() }
    // Set together with the back stack change it describes and read by the transition specs;
    // every other navigation clears it, so plain push and Back keep their own slides.
    var move by remember { mutableStateOf<Move?>(null) }

    // A screen moves on only while it is on top: during a slide the screen going away still
    // takes taps, and a double tap would open a screen twice (one key twice on the back stack
    // ends the app) or close two.
    fun go(from: Screen, screen: Screen) {
        if (backStack.last() != from) return
        move = null
        backStack.add(screen)
    }
    fun back(how: Move? = null) {
        if (backStack.size <= 1) return
        move = how
        backStack.removeAt(backStack.lastIndex)
    }
    fun back(from: Screen, how: Move? = null) {
        if (backStack.last() == from) back(how)
    }
    fun openHistoryDate(date: LocalDate) {
        val current = backStack.last() as? Screen.History ?: return
        move = if (date < current.date) Move.EARLIER else Move.LATER
        backStack[backStack.lastIndex] = Screen.History(date)
    }

    // The tabs: the day is always at the bottom of the back stack, any other tab right above it,
    // so Back from a tab returns to the day. [screen] null is the day itself.
    fun showTab(screen: Screen?, how: Move? = Move.TAB) {
        move = how
        if (backStack.size > 1) backStack.removeRange(1, backStack.size)
        screen?.let(backStack::add)
    }
    val container = appContainer()
    val scope = rememberCoroutineScope()
    // Counts tab taps: History waits for the database, and a tab tapped meanwhile wins.
    var tabTaps by remember { mutableIntStateOf(0) }
    fun selectTab(tab: Tab) {
        val tap = ++tabTaps
        if (backStack.last().tab == tab) return
        when (tab) {
            Tab.DAY -> showTab(null)
            // History opens on yesterday, the last closed day.
            Tab.HISTORY -> scope.launch {
                val today = runCatching { container.days.refresh() }.getOrNull() ?: return@launch
                if (tap == tabTaps) showTab(Screen.History(today.minusDays(1)))
            }
            Tab.CATALOG -> showTab(Screen.Catalog)
            Tab.SETTINGS -> showTab(Screen.Settings)
        }
    }

    // Screens on the back stack with edits not saved yet (the item editor), asked before a
    // notification tap, a share or Quick add clears the back stack.
    val unsaved = remember { mutableMapOf<Screen, () -> Boolean>() }
    var confirmLeave by rememberSaveable { mutableStateOf(false) }

    // Where the question leads once edits are dropped: a day in History ("2026-12-05"), else the day.
    var leaveToHistory by rememberSaveable { mutableStateOf<String?>(null) }
    fun leave() {
        val history = leaveToHistory?.let(LocalDate::parse)
        leaveToHistory = null
        showTab(history?.let { Screen.History(it) }, how = null)
    }
    fun hasUnsaved(): Boolean {
        unsaved.keys.retainAll(backStack.toSet())
        return backStack.drop(1).any { unsaved[it]?.invoke() == true }
    }

    // An area or project picked in the search, for the catalog to open up and scroll to.
    var reveal by rememberSaveable { mutableStateOf<String?>(null) }
    fun showInCatalog(key: String) {
        reveal = key
        showTab(Screen.Catalog, how = null)
    }

    // A tap on the sticky notification returns to the day screen. The handled request is saved,
    // so recreating the activity doesn't repeat it; the day entry itself is kept with its state.
    val todayRequest by container.openTodayRequests.collectAsState()
    var handledRequest by rememberSaveable { mutableLongStateOf(0L) }
    LaunchedEffect(todayRequest) {
        if (todayRequest != 0L && todayRequest != handledRequest) {
            handledRequest = todayRequest
            // The question waits on top; a share or Quick add waits for the day screen.
            leaveToHistory = null
            if (hasUnsaved()) confirmLeave = true else leave()
        }
    }

    // DAY-9: a tap on the day summary opens that day in History, asking first like the above.
    val historyRequest by container.openHistoryRequests.collectAsState()
    var handledHistory by rememberSaveable { mutableLongStateOf(0L) }
    LaunchedEffect(historyRequest) {
        val (request, date) = historyRequest ?: return@LaunchedEffect
        if (request == handledHistory) return@LaunchedEffect
        handledHistory = request
        leaveToHistory = date.toString()
        if (hasUnsaved()) confirmLeave = true else leave()
    }

    // The main screens leave room for the island (TabIslandSpace); the island itself is one, drawn
    // over them all, so switching tabs animates its highlight instead of swapping two bars.
    Box(Modifier.fillMaxSize()) {
        NavDisplay(
            backStack = backStack,
            modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background),
            onBack = { back() },
            transitionSpec = {
                move?.let(::moveTransition)
                    ?: (slideInHorizontally(SlideSpec) { it } togetherWith slideOutHorizontally(SlideSpec) { -it / 4 })
            },
            popTransitionSpec = { move?.let(::moveTransition) ?: popTransition() },
            // The gesture always drags the screen away to the right, so its slide never follows the move.
            predictivePopTransitionSpec = { popTransition() },
            entryDecorators = listOf(
                rememberSaveableStateHolderNavEntryDecorator(),
                rememberViewModelStoreNavEntryDecorator(),
            ),
            entryProvider = entryProvider {
                entry<Screen.Day> { key ->
                    DayScreen(
                        onOpenCatalog = { selectTab(Tab.CATALOG) },
                        // A swipe to the right: yesterday comes in from the left, as in history.
                        onOpenHistory = { if (backStack.last() == key) showTab(Screen.History(it), how = Move.EARLIER) },
                        onOpenSearch = { go(key, Screen.Search) },
                        onOpenAttachments = { go(key, Screen.Attachments(AttachmentOwner.Item(it))) },
                        tabs = { TabIslandSpace(Tab.DAY) },
                    )
                }
                // Moving between past days replaces the history screen, so Back always returns to the day.
                entry<Screen.History> { key ->
                    HistoryScreen(
                        key.date,
                        onOpenDate = { if (backStack.last() == key) openHistoryDate(it) },
                        onOpenToday = { back(key, Move.LATER) },
                        onOpenSearch = { go(key, Screen.HistorySearch) },
                        tabs = { TabIslandSpace(Tab.HISTORY) },
                    )
                }
                // DAY-11: a day picked opens in History in place of the search and the day below
                // it; today's opens the day screen.
                entry<Screen.HistorySearch> { key ->
                    HistorySearchScreen(
                        onBack = { back(key) },
                        onOpenDay = { date ->
                            if (backStack.last() == key) {
                                scope.launch {
                                    val today = runCatching { container.days.refresh() }.getOrNull() ?: return@launch
                                    if (backStack.last() == key) showTab(if (date < today) Screen.History(date) else null, how = null)
                                }
                            }
                        },
                    )
                }
                entry<Screen.Catalog> { key ->
                    CatalogScreen(
                        onEditItem = { itemId, projectId -> go(key, Screen.ItemEditor(itemId, projectId)) },
                        onCopyItem = { go(key, Screen.ItemEditor(null, null, copyOf = it)) },
                        onOpenAttachments = { go(key, Screen.Attachments(AttachmentOwner.Project(it))) },
                        onOpenUpcoming = { go(key, Screen.Upcoming) },
                        onOpenSearch = { go(key, Screen.Search) },
                        reveal = reveal,
                        onRevealed = { reveal = null },
                        tabs = { TabIslandSpace(Tab.CATALOG) },
                    )
                }
                entry<Screen.Search> { key ->
                    SearchScreen(
                        onBack = { back(key) },
                        onOpen = { target ->
                            when (target) {
                                is SearchTarget.Item -> go(key, Screen.ItemEditor(target.id, null))
                                is SearchTarget.Attachment -> go(key, Screen.AttachmentViewer(target.id))
                                is SearchTarget.Area -> if (backStack.last() == key) showInCatalog("a:${target.id}")
                                is SearchTarget.Project -> if (backStack.last() == key) showInCatalog("p:${target.id}")
                            }
                        },
                    )
                }
                entry<Screen.Upcoming> { key ->
                    UpcomingScreen(onBack = { back(key) }, onEditItem = { itemId, projectId -> go(key, Screen.ItemEditor(itemId, projectId)) })
                }
                entry<Screen.ItemEditor> { key ->
                    ItemEditorScreen(
                        key.itemId,
                        key.projectId,
                        key.copyOf,
                        onDone = { back(key) },
                        onOpenAttachment = { go(key, Screen.AttachmentViewer(it)) },
                        onUnsaved = { check -> unsaved[key] = check },
                    )
                }
                entry<Screen.Attachments> { key ->
                    AttachmentsScreen(key.owner, onBack = { back(key) }, onOpen = { go(key, Screen.AttachmentViewer(it)) })
                }
                entry<Screen.AttachmentViewer> { key -> AttachmentViewerScreen(key.attachmentId, onBack = { back(key) }) }
                entry<Screen.AttachmentLibrary> { key -> AttachmentLibraryScreen(onBack = { back(key) }, onOpen = { go(key, Screen.AttachmentViewer(it)) }) }
                entry<Screen.Settings> { key ->
                    SettingsScreen(
                        onOpenAbout = { go(key, Screen.About) },
                        onOpenAttachments = { go(key, Screen.AttachmentLibrary) },
                        tabs = { TabIslandSpace(Tab.SETTINGS) },
                    )
                }
                entry<Screen.About> { key -> AboutScreen(onBack = { back(key) }, onOpenLicenses = { go(key, Screen.Licenses) }) }
                entry<Screen.Licenses> { key -> LicensesScreen(onBack = { back(key) }) }
            },
        )

        // Not over the lock cover: a dialog opened after it would sit above it (see LockGate).
        if (confirmLeave && !isAppCovered()) {
            AlertDialog(
                onDismissRequest = { confirmLeave = false },
                title = { Text(stringResource(R.string.discard_changes_title)) },
                confirmButton = {
                    TextButton(onClick = { confirmLeave = false; leave() }) { Text(stringResource(R.string.discard)) }
                },
                dismissButton = { TextButton(onClick = { confirmLeave = false }) { Text(stringResource(R.string.keep_editing)) } },
            )
        }

        // Shown over the main screens only; a screen opened from one covers it, as it slides in.
        // The tab lit up is the one the screens below belong to, so it doesn't move while hidden.
        val selected = backStack.lastOrNull { it.tab != null }?.tab ?: Tab.DAY
        AnimatedVisibility(
            visible = backStack.last().tab != null,
            modifier = Modifier.align(Alignment.BottomCenter),
            enter = fadeIn(tween(200)) + slideInVertically(tween(250)) { it / 2 },
            exit = fadeOut(tween(150)) + slideOutVertically(tween(200)) { it / 2 },
        ) {
            TabIsland(selected, ::selectTab)
        }
    }
}
