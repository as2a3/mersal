package com.aslan.mersal.platform

import com.aslan.mersal.transfer.OutgoingItem

/** Context-free host actions; app-lifetime. Implementations throw on failure; the view model reports it. */
interface PlatformActions {
    fun copyToClipboard(text: String)

    fun openLink(url: String)

    /** Label of the button that runs [revealFile] on a received file, e.g. "Open" or "Show in folder". */
    val revealFileLabel: String

    /**
     * Shows a received file without ever executing it: desktop only reveals it in its folder;
     * Android may open it in a (sandboxed) viewer app.
     */
    fun revealFile(path: String)
}

/** Picks files to send. May be bound to a window or activity, so it is supplied by the UI host. */
fun interface FilePicker {
    fun pick(onPicked: (List<OutgoingItem>) -> Unit)
}
