package com.aslan.mersal.platform

import com.aslan.mersal.transfer.OutgoingItem

/** Things the UI needs from the host platform. */
interface PlatformActions {
    fun pickFiles(onPicked: (List<OutgoingItem>) -> Unit)

    fun copyToClipboard(text: String)

    fun openLink(url: String)

    fun openFile(path: String)
}
