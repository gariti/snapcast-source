package com.lattice.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** Everything the shell and its sheets share. Owned by MainActivity, seeded from prefs. */
class AppState(
    host: String, slotIndex: Int, partyMode: Boolean, psk: String, termZoom: Float,
    dialBandDp: Int, dialPosition: Int, dialRight: Boolean, lastPage: String?,
    val onHostChange: (String) -> Unit,
    val onSlotChange: (Int) -> Unit,
    val onPartyModeChange: (Boolean) -> Unit,
    val onPskChange: (String) -> Unit,
    val onTermZoomChange: (Float) -> Unit,
    val onDialChange: (bandDp: Int, position: Int, right: Boolean) -> Unit,
    val onLastPageChange: (String) -> Unit,
    val onStartCapture: (String, Int, String) -> Unit,
    val onStopCapture: () -> Unit,
) {
    var host by mutableStateOf(host)
    var slotIndex by mutableStateOf(slotIndex)
    var partyMode by mutableStateOf(partyMode)
    var psk by mutableStateOf(psk)
    /** The desk's pinned key id when it is device-paired ([DevicePairing], a v=2 link); "" otherwise. */
    var deviceHk by mutableStateOf("")
    /** Paired at all: by the shared code, or by this phone's device key. */
    val paired: Boolean get() = psk.isNotBlank() || deviceHk.isNotBlank()
    /** Pinch zoom on the terminal, live while a pinch is in flight. */
    var termZoom by mutableStateOf(termZoom)
    /** The dial's touch band: height (dp), centre (% of the height), and the edge used last. */
    var dialBandDp by mutableStateOf(dialBandDp)
    var dialPosition by mutableStateOf(dialPosition)
    var dialRight by mutableStateOf(dialRight)
    /** The page to open on: "todo", "desk", "list" or "s:<b>/<s>"; null = never opened (the list). */
    var lastPage by mutableStateOf(lastPage)
    /** A one-shot request from an intent (a notification, the Converse tile); [SessionLogic.open] says what it may do. */
    var openRequest by mutableStateOf<SessionLogic.OpenRequest?>(null)
    /**
     * The todo widget opened the app (one-shot): the Todo page, scrolled to
     * this todo; [com.lattice.app.todo.Todos.DONE] = on its done fold; "" = the top.
     */
    var todoFocus by mutableStateOf<String?>(null)
}
