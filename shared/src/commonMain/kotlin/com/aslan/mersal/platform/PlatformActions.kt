package com.aslan.mersal.platform

import com.aslan.mersal.transfer.OutgoingItem

/** Context-free host actions; app-lifetime. Implementations throw on failure; the view model reports it. */
interface PlatformActions {
    fun copyToClipboard(text: String)

    fun openLink(url: String)

    fun openFile(path: String)
}

/** Picks files to send. May be bound to a window or activity, so it is supplied by the UI host. */
fun interface FilePicker {
    fun pick(onPicked: (List<OutgoingItem>) -> Unit)
}
