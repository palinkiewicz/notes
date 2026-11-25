package pl.dakil.notes

import kotlinx.coroutines.flow.filterNotNull
import androidx.compose.ui.platform.LocalContext
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.material3.adaptive.currentWindowAdaptiveInfo
import androidx.compose.material3.adaptive.navigationsuite.NavigationSuiteItem
import androidx.compose.material3.adaptive.navigationsuite.NavigationSuiteScaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import kotlinx.coroutines.launch
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.window.core.layout.WindowSizeClass
import androidx.lifecycle.viewmodel.compose.viewModel
import pl.dakil.notes.data.StoreRef
import pl.dakil.notes.editor.EditorScreen
import pl.dakil.notes.editor.NoteViewModel
import pl.dakil.notes.editor.text.TextNoteScreen
import pl.dakil.notes.editor.text.TextNoteViewModel
import pl.dakil.notes.format.NoteKind
import androidx.compose.runtime.DisposableEffect
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import pl.dakil.notes.library.LibraryScreen
import pl.dakil.notes.library.LibraryViewModel
import pl.dakil.notes.library.R as LibraryR
import pl.dakil.notes.ui.designsystem.AnimatedIcon
import pl.dakil.notes.ui.designsystem.rememberHaptics
import pl.dakil.notes.ui.icons.NotesIcons
import pl.dakil.notes.ui.motion.blockInputWhileExiting
import pl.dakil.notes.ui.motion.fadeThrough
import pl.dakil.notes.ui.motion.pushScreen
import pl.dakil.notes.ui.motion.screenTransitionGround

/** The app's top-level destinations. */
enum class Destination {
    LIBRARY,
    SETTINGS,
}

/**
 * What a destination is called in the navigation container.
 *
 * Kept out of the enum: a constructor argument would put English in a type that four other files
 * pattern-match on, and there is no `Context` there to translate it with.
 */
@Composable
private fun Destination.label(): String = stringResource(
    when (this) {
        Destination.LIBRARY -> R.string.nav_notes
        Destination.SETTINGS -> R.string.nav_settings
    },
)

/**
 * The app shell.
 *
 * `NavigationSuiteScaffold` picks its own container from the window size class — the expressive
 * short navigation bar on a phone, a wide navigation rail on an unfolded foldable or a tablet. That
 * is one composable covering every form factor with no manual branching, which is exactly what the
 * "use the platform's components" constraint is asking for.
 *
 * `navigation-compose` is deliberately absent: with two top-level destinations and an editor pushed
 * over them, a saved enum plus a nullable open-note reference is the whole state machine. That
 * saves a dependency and a second source of truth for "where am I".
 *
 * The two `AnimatedContent`s are what makes that pair of values read as navigation. They carry the
 * two different Material moves on purpose: the destinations are peers and fade through each other,
 * while the editor arrives over the shell from the side and leaves the way it came.
 */
@Composable
fun NotesApp(container: AppContainer, darkTheme: Boolean) {
    var destination by rememberSaveable { mutableStateOf(Destination.LIBRARY) }
    var openNote by rememberSaveable { mutableStateOf<String?>(null) }
    // Bumped when the Notes tab is tapped while already open; the library scrolls to its top.
    var libraryReselected by remember { mutableIntStateOf(0) }
    val haptics = rememberHaptics()

    // `WindowWidthSizeClass` is deprecated in window 1.5; breakpoints are the current API.
    // 840dp is the expanded threshold — the point at which a docked tool rail and a wider list
    // stop crowding the page.
    val expanded = currentWindowAdaptiveInfo().windowSizeClass
        .isWidthAtLeastBreakpoint(WindowSizeClass.WIDTH_DP_EXPANDED_LOWER_BOUND)

    val libraryViewModel: LibraryViewModel = viewModel(
        factory = LibraryViewModel.factory(
            container.store,
            container.index,
            container.repository,
            container.settings,
            // Resolved here: the view model puts both into text the user reads, and has no context
            // of its own to translate them with.
            rootFolderName = stringResource(LibraryR.string.library_root_folder),
            untitledName = stringResource(LibraryR.string.library_untitled),
            // Adopting a folder replaces the backend underneath every ref this screen is holding.
            rootChanges = container.store.rootChanges,
            trash = container.trash,
        )
    )
    val noteViewModel: NoteViewModel = viewModel(
        factory = NoteViewModel.factory(container.repository, container.settings, container.viewStates)
    )
    val textNoteViewModel: TextNoteViewModel = viewModel(
        factory = TextNoteViewModel.factory(container.repository, container.settings, container.viewStates)
    )

    LaunchedEffect(Unit) { libraryViewModel.start() }
    val appScope = rememberCoroutineScope()
    // The library's own remembered state — its scroll position above all — outlives the editor
    // being pushed over it. Without a holder, `AnimatedContent` disposes the library while a note
    // is open and every return lands back at the top of the list.
    val savedScreens = rememberSaveableStateHolder()

    // Only the editor that is actually open is flushed: the other one still holds the last note it
    // had, and flushing that would rewrite a file nobody has touched.
    //
    // The flush happens before `openNote` is cleared, so the save is issued as the closing animation
    // starts rather than after half a second of sliding.
    //
    // The library is re-read from the index once the save has landed, not rescanned: the write
    // updates the index itself, and a rescan racing the write could read the file half-written.
    fun closeEditor() {
        val ref = openNote
        val saving = if (ref != null && NoteKind.of(ref.substringAfterLast('/')) == NoteKind.TEXT) {
            textNoteViewModel.flush()
        } else {
            noteViewModel.flush()
        }
        openNote = null
        appScope.launch {
            saving?.join()
            libraryViewModel.reloadFromIndex()
        }
    }

    // A PDF handed over by another app: closed into the library, made a note of at its root, and
    // opened. Whatever was open is flushed first by closeEditor, so its last edit lands before the
    // new note takes the editor.
    val context = LocalContext.current
    LaunchedEffect(Unit) {
        container.incomingPdf.filterNotNull().collect { uri ->
            container.incomingPdf.value = null
            container.awaitLibraryRoot()
            if (openNote != null) closeEditor()
            destination = Destination.LIBRARY
            libraryViewModel.importPdf(
                context.contentResolver,
                uri,
                context.cacheDir.resolve("import"),
                intoRoot = true,
            ) { openNote = it.value }
        }
    }

    // A launcher shortcut's new note: the same path as a shared PDF, and for the same reason at the
    // root — the shortcut was tapped from outside the app, with no folder in mind.
    LaunchedEffect(Unit) {
        container.requestedNote.filterNotNull().collect { kind ->
            container.requestedNote.value = null
            container.awaitLibraryRoot()
            if (openNote != null) closeEditor()
            destination = Destination.LIBRARY
            libraryViewModel.createNote("", kind, intoRoot = true) { openNote = it.value }
        }
    }

    // Without these the system back gesture falls through to the activity and finishes it, so
    // backing out of a note drops the user onto whatever app was behind this one. A destination you
    // can only leave by finding the right button on screen is not a navigated screen.
    //
    // They stay here, outside the animation: `AnimatedContent` composes both the outgoing and the
    // incoming screen at once, and a back handler registered inside would briefly exist twice.
    BackHandler(enabled = openNote != null) { closeEditor() }
    BackHandler(enabled = openNote == null && destination != Destination.LIBRARY) {
        destination = Destination.LIBRARY
    }

    AnimatedContent(
        targetState = openNote,
        modifier = Modifier.screenTransitionGround(),
        // Opening a note pushes; closing it pops. The direction is the only thing that tells a user
        // which of the two just happened.
        transitionSpec = { pushScreen(forward = targetState != null) },
        // Only "is a note open" is a navigation step. The ref itself is not: renaming a note hands
        // back a new one for the same open editor, and keying on the string would push that editor
        // out and slide an identical one in over it. With the key unchanged the content is simply
        // recomposed with the new ref, which is all a rename should cost.
        contentKey = { it != null },
        label = "editor",
    ) { note ->
        Box(Modifier.fillMaxSize().then(blockInputWhileExiting())) {
            if (note != null) {
                // The editor takes the whole window: on a phone the navigation bar would eat scarce
                // page height, and on a tablet the docked tool rail already occupies that edge.
                //
                // The file extension picks the editor. Nothing extra is saved for it, because a note
                // that could disagree with its own file name about what it is would be worse than no
                // record.
                if (NoteKind.of(note.substringAfterLast('/')) == NoteKind.TEXT) {
                    LaunchedEffect(note) { textNoteViewModel.open(StoreRef(note)) }
                    TextNoteScreen(
                        viewModel = textNoteViewModel,
                        onNavigateBack = ::closeEditor,
                        expanded = expanded,
                        // A note's file name is its identity here, so a rename hands back a new ref.
                        // The editors keep the document they already have — their `open` is a no-op
                        // for a note they are holding — but leaving this pointing at the old name
                        // would flush the note to a file that no longer exists, and reopen nothing
                        // after a process death.
                        onRenamed = { openNote = it.value },
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    LaunchedEffect(note) { noteViewModel.open(StoreRef(note)) }
                    EditorScreen(
                        viewModel = noteViewModel,
                        onNavigateBack = ::closeEditor,
                        darkTheme = darkTheme,
                        expanded = expanded,
                        onRenamed = { openNote = it.value },
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            } else {
                savedScreens.SaveableStateProvider("shell") {
                // Held inside the shell's own saved state, so it survives the editor too.
                val tabScreens = rememberSaveableStateHolder()
                NavigationSuiteScaffold(
                    navigationItems = {
                        for (entry in Destination.entries) {
                            val selected = destination == entry
                            NavigationSuiteItem(
                                selected = selected,
                                onClick = {
                                    if (selected) {
                                        // Tapping the tab you are on takes you to its top, the
                                        // way every other Android app's tabs behave.
                                        if (entry == Destination.LIBRARY) libraryReselected++
                                    } else {
                                        haptics.tick()
                                        destination = entry
                                    }
                                },
                                icon = {
                                    AnimatedIcon(
                                        outlined = when (entry) {
                                            Destination.LIBRARY -> NotesIcons.Note
                                            Destination.SETTINGS -> NotesIcons.Settings
                                        },
                                        filled = when (entry) {
                                            Destination.LIBRARY -> NotesIcons.NoteFill
                                            Destination.SETTINGS -> NotesIcons.SettingsFill
                                        },
                                        selected = selected,
                                        contentDescription = null,
                                    )
                                },
                                label = { Text(entry.label()) },
                            )
                        }
                    },
                ) {
                    AnimatedContent(
                        targetState = destination,
                        modifier = Modifier.screenTransitionGround(),
                        transitionSpec = { fadeThrough() },
                        label = "destination",
                    ) { screen ->
                        when (screen) {
                            Destination.LIBRARY -> {
                                // Once the library is a folder the user chose, this app is no
                                // longer the only thing writing to it: Syncthing, a cloud client or
                                // a file manager can all land a note while the app is in the
                                // background. SAF has no change stream worth listening to
                                // (`StoreCapabilities.watch` is false for it), so coming back to
                                // the foreground is the moment to look again.
                                val owner = LocalLifecycleOwner.current
                                DisposableEffect(owner, openNote) {
                                    val observer = LifecycleEventObserver { _, event ->
                                        // Only with no editor over the top: closing one already
                                        // refreshes, and refreshing underneath an open note would
                                        // rescan on every return from the keyboard.
                                        if (event == Lifecycle.Event.ON_RESUME && openNote == null) {
                                            libraryViewModel.refresh()
                                        }
                                    }
                                    owner.lifecycle.addObserver(observer)
                                    onDispose { owner.lifecycle.removeObserver(observer) }
                                }
                                // Saved across a trip to Settings, or the tab's
                                // `AnimatedContent` throws its state away: the cards would cascade
                                // in again on every return and the scroll position would be lost.
                                tabScreens.SaveableStateProvider("library") {
                                    LibraryScreen(
                                        viewModel = libraryViewModel,
                                        onOpenNote = { openNote = it.value },
                                        reselected = libraryReselected,
                                    )
                                }
                            }

                            Destination.SETTINGS -> SettingsScreen(
                                container.settings,
                                container.libraryRoot,
                                container.backupRunner,
                                container.syncCoordinator,
                                container.viewStates,
                                container.trash,
                            )
                        }
                    }
                }
                }
            }
        }
    }
}
