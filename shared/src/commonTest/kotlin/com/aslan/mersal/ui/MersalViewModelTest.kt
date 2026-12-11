package com.aslan.mersal.ui

import com.aslan.mersal.i18n.ArabicStrings
import com.aslan.mersal.i18n.EnglishStrings
import com.aslan.mersal.node.IncomingPrompt
import com.aslan.mersal.node.NearbyDevice
import com.aslan.mersal.node.NodeController
import com.aslan.mersal.node.NodeError
import com.aslan.mersal.node.NodeEvent
import com.aslan.mersal.node.PairingPrompt
import com.aslan.mersal.node.SendProgress
import com.aslan.mersal.platform.FileAction
import com.aslan.mersal.platform.PlatformActions
import com.aslan.mersal.transfer.OutgoingItem
import com.aslan.mersal.transfer.ReceivePolicy
import com.aslan.mersal.transfer.ReceivedItem
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

private class FakeController : NodeController {
    override val localName = MutableStateFlow("me")
    override val nearby: StateFlow<List<NearbyDevice>> = MutableStateFlow(emptyList())
    override val pairingPrompt: StateFlow<PairingPrompt?> = MutableStateFlow(null)
    override val incomingPrompt: StateFlow<IncomingPrompt?> = MutableStateFlow(null)
    override val events = MutableSharedFlow<NodeEvent>(extraBufferCapacity = 100)
    override val policy: StateFlow<ReceivePolicy> = MutableStateFlow(ReceivePolicy.ASK)
    override val activeSends = MutableStateFlow<List<SendProgress>>(emptyList())
    val sent = mutableListOf<Pair<String, List<OutgoingItem>>>()

    override fun pair(deviceId: String) = Unit
    override fun send(deviceId: String, items: List<OutgoingItem>) { sent += deviceId to items }
    override fun setPolicy(p: ReceivePolicy) = Unit
    override fun setName(name: String) = Unit
    override fun unpair(deviceId: String) = Unit
}

private class RecordingActions : PlatformActions {
    val copied = mutableListOf<String>()
    val links = mutableListOf<String>()
    var failCopy = false
    override fun copyToClipboard(text: String) { if (failCopy) error("clipboard unavailable"); copied += text }
    var failOpen = false
    override fun openLink(url: String) { if (failOpen) error("nope"); links += url }
    override val revealFileLabel = "Show"
    override fun revealFile(path: String) = Unit
    val actionRuns = mutableListOf<String>()
    var offerActions = false
    override fun fileActions(path: String) =
        if (offerActions) listOf(FileAction("Extra") { actionRuns += path }) else super.fileActions(path)
}

@OptIn(ExperimentalCoroutinesApi::class)
class MersalViewModelTest {
    @Test
    fun fileActionsAreEmptyByDefaultAndExposedWhenOffered() = runTest {
        val (_, a, vm) = setup()
        assertTrue(vm.fileActions("/x/a.jpg").isEmpty())
        a.offerActions = true
        val actions = vm.fileActions("/x/a.jpg")
        assertEquals(listOf("Extra"), actions.map { it.label })
        actions.single().run()
        assertEquals(listOf("/x/a.jpg"), a.actionRuns)
    }

    @Test
    fun reportInfoIsPublic() = runTest {
        val (_, _, vm) = setup()
        vm.reportInfo("Saved to Photos")
        assertEquals("Saved to Photos", vm.info.value)
    }

    private fun TestScope.setup(): Triple<FakeController, RecordingActions, MersalViewModel> {
        val c = FakeController()
        val a = RecordingActions()
        return Triple(c, a, MersalViewModel(c, a, backgroundScope) { EnglishStrings })
    }

    @Test
    fun receivedTextIsCopiedNotOpened() = runTest(UnconfinedTestDispatcher()) {
        val (c, a, vm) = setup()
        c.events.emit(NodeEvent.Received("x", ReceivedItem.Text("hi")))
        assertEquals(listOf("hi"), a.copied)
        assertTrue(a.links.isEmpty())
        assertEquals(listOf<ReceivedItem>(ReceivedItem.Text("hi")), vm.received.value)
    }

    @Test
    fun receivedLinkIsNotOpenedAutomatically() = runTest(UnconfinedTestDispatcher()) {
        val (c, a, vm) = setup()
        c.events.emit(NodeEvent.Received("x", ReceivedItem.Link("https://a.b")))
        assertTrue(a.links.isEmpty())
        assertTrue(a.copied.isEmpty())
        assertEquals(1, vm.received.value.size)
    }

    @Test
    fun sendTextDetectsLinks() = runTest(UnconfinedTestDispatcher()) {
        val (c, _, vm) = setup()
        vm.sendText("d", "  https://a.b/c ")
        vm.sendText("d", "hello")
        vm.sendText("d", "see https://a.b/c")
        vm.sendText("d", "   ")
        assertEquals(
            listOf<List<OutgoingItem>>(
                listOf(OutgoingItem.Link("https://a.b/c")),
                listOf(OutgoingItem.Text("hello")),
                listOf(OutgoingItem.Text("see https://a.b/c")),
            ),
            c.sent.map { it.second },
        )
    }

    @Test
    fun sendTextRefusesOversizedText() = runTest(UnconfinedTestDispatcher()) {
        val (c, _, vm) = setup()
        vm.sendText("d", "a".repeat(MAX_TEXT_CHARS + 1))
        assertTrue(c.sent.isEmpty())
        assertTrue(vm.messages.value != null)
        vm.dismissMessage()
        assertNull(vm.messages.value)
    }

    @Test
    fun errorsSurfaceAsMessages() = runTest(UnconfinedTestDispatcher()) {
        val (c, _, vm) = setup()
        c.events.emit(NodeEvent.Error(NodeError.Unexpected("boom")))
        assertEquals("boom", vm.messages.value)
    }

    @Test
    fun receivedListCapsAt50NewestFirst() = runTest(UnconfinedTestDispatcher()) {
        val (c, _, vm) = setup()
        repeat(60) { c.events.emit(NodeEvent.Received("x", ReceivedItem.Link("https://a.b/$it"))) }
        val r = vm.received.value
        assertEquals(50, r.size)
        assertEquals(ReceivedItem.Link("https://a.b/59"), r.first())
        assertEquals(ReceivedItem.Link("https://a.b/10"), r.last())
    }

    @Test
    fun onlyPlainHttpLinksAreOpenable() = runTest(UnconfinedTestDispatcher()) {
        val (_, a, vm) = setup()
        assertTrue(vm.canOpen("https://example.com/a?b=c"))
        listOf("file:///etc/passwd", "smb://host/share", "intent://x#Intent;end", "https://", "ftp://a.b",
            "https://a.b/\u202Efdp.exe", "https://a.b/\u0000", "https://a.b/" + "x".repeat(MAX_OPEN_URL)).forEach {
            assertTrue(!vm.canOpen(it), it)
            vm.openLink(it)
        }
        assertTrue(a.links.isEmpty())
        assertTrue(vm.messages.value != null)
        vm.dismissMessage()
        vm.openLink("https://example.com")
        assertEquals(listOf("https://example.com"), a.links)
    }

    @Test
    fun clipboardFailureIsReportedAndLaterEventsStillHandled() = runTest(UnconfinedTestDispatcher()) {
        val (c, a, vm) = setup()
        a.failCopy = true
        c.events.emit(NodeEvent.Received("x", ReceivedItem.Text("hi")))
        assertTrue(vm.messages.value!!.contains("clipboard unavailable"), vm.messages.value)
        assertEquals(listOf<ReceivedItem>(ReceivedItem.Text("hi")), vm.received.value)

        a.failCopy = false
        c.events.emit(NodeEvent.Received("x", ReceivedItem.Text("again")))
        c.events.emit(NodeEvent.Error(NodeError.Unexpected("later")))
        assertEquals(listOf("again"), a.copied)
        assertEquals(2, vm.received.value.size)
        assertEquals("later", vm.messages.value)
    }

    @Test
    fun sentAndPairedShowInfoSeparateFromErrors() = runTest(UnconfinedTestDispatcher()) {
        val (c, _, vm) = setup()
        c.events.emit(NodeEvent.Sent("Laptop", 2))
        assertEquals("Sent 2 items to Laptop", vm.info.value)
        c.events.emit(NodeEvent.Sent("Laptop", 1))
        assertEquals("Sent 1 item to Laptop", vm.info.value)
        c.events.emit(NodeEvent.Paired("Phone"))
        assertEquals("Paired with Phone", vm.info.value)
        assertNull(vm.messages.value)
        vm.dismissInfo()
        assertNull(vm.info.value)
    }

    @Test
    fun activeSendsShowProgress() = runTest(UnconfinedTestDispatcher()) {
        val (c, _, vm) = setup()
        assertEquals(emptyList(), vm.sendStatus.value)
        c.activeSends.value = listOf(SendProgress("t1", "d1", "Laptop", 0, 200))
        assertEquals(listOf(SendStatus("Laptop", 0)), vm.sendStatus.value)
        c.activeSends.value = listOf(
            SendProgress("t1", "d1", "Laptop", 50, 200),
            SendProgress("t2", "d2", "Phone", 0, 0),
        )
        assertEquals(listOf(SendStatus("Laptop", 25), SendStatus("Phone", null)), vm.sendStatus.value)
        c.activeSends.value = emptyList()
        assertEquals(emptyList(), vm.sendStatus.value)
    }

    @Test
    fun openFailureIsReported() = runTest(UnconfinedTestDispatcher()) {
        val (_, a, vm) = setup()
        a.failOpen = true
        vm.openLink("https://example.com")
        assertTrue(vm.messages.value!!.contains("nope"))
    }

    @Test
    fun messagesFollowTheLanguage() = runTest(UnconfinedTestDispatcher()) {
        val c = FakeController()
        var strings: com.aslan.mersal.i18n.Strings = EnglishStrings
        val vm = MersalViewModel(c, RecordingActions(), backgroundScope) { strings }
        c.events.emit(NodeEvent.Sent("Laptop", 3))
        assertEquals("Sent 3 items to Laptop", vm.info.value)
        strings = ArabicStrings
        c.events.emit(NodeEvent.Sent("Laptop", 3))
        assertEquals("تم إرسال 3 عناصر إلى \u2068Laptop\u2069", vm.info.value)
        c.events.emit(NodeEvent.Error(NodeError.Rejected("declined")))
        assertEquals("رُفض الإرسال: رفض الجهاز الآخر الاستلام", vm.messages.value)
    }
}
