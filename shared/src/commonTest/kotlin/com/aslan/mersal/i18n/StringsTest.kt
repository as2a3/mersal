package com.aslan.mersal.i18n

import com.aslan.mersal.node.NodeError
import com.aslan.mersal.ui.displayMessage
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

class StringsTest {
    @Test
    fun systemFollowsTheDeviceLanguage() {
        assertSame(ArabicStrings, stringsFor(AppLanguage.System, "ar"))
        assertSame(ArabicStrings, stringsFor(AppLanguage.System, "ar-SA"))
        assertSame(ArabicStrings, stringsFor(AppLanguage.System, "AR_eg"))
        assertSame(EnglishStrings, stringsFor(AppLanguage.System, "en"))
        assertSame(EnglishStrings, stringsFor(AppLanguage.System, "tr"))
        assertSame(EnglishStrings, stringsFor(AppLanguage.System, ""))
    }

    @Test
    fun anExplicitChoiceWins() {
        assertSame(EnglishStrings, stringsFor(AppLanguage.English, "ar"))
        assertSame(ArabicStrings, stringsFor(AppLanguage.Arabic, "en"))
    }

    @Test
    fun tagsRoundTripAndUnknownIsSystem() {
        AppLanguage.entries.forEach { assertEquals(it, AppLanguage.fromTag(it.tag)) }
        assertEquals(AppLanguage.Arabic, AppLanguage.fromTag(" ar\n"))
        assertEquals(AppLanguage.System, AppLanguage.fromTag("fr"))
        assertEquals(AppLanguage.System, AppLanguage.fromTag(null))
    }

    @Test
    fun setAppliesAndSaves() {
        val saved = mutableListOf<AppLanguage>()
        AppLocale.init(object : LanguageStore {
            override fun load() = AppLanguage.Arabic
            override fun save(language: AppLanguage) {
                saved += language
            }
        })
        try {
            assertEquals(AppLanguage.Arabic, AppLocale.language.value)
            assertSame(ArabicStrings, AppLocale.strings)
            AppLocale.set(AppLanguage.English)
            assertSame(EnglishStrings, AppLocale.strings)
            assertEquals(listOf(AppLanguage.English), saved)
        } finally {
            AppLocale.set(AppLanguage.System)
        }
    }

    @Test
    fun directionMatchesTheLanguage() {
        assertTrue(ArabicStrings.isRtl)
        assertFalse(EnglishStrings.isRtl)
    }

    @Test
    fun arabicPluralForms() {
        fun items(n: Int) = ArabicStrings.sendItemsTo(n)
        assertEquals("إرسال عنصر واحد إلى", items(1))
        assertEquals("إرسال عنصرين إلى", items(2))
        assertEquals("إرسال 3 عناصر إلى", items(3))
        assertEquals("إرسال 10 عناصر إلى", items(10))
        assertEquals("إرسال 11 عنصرًا إلى", items(11))
        assertEquals("إرسال 99 عنصرًا إلى", items(99))
        assertEquals("إرسال 100 عنصر إلى", items(100))
        assertEquals("إرسال 102 عنصر إلى", items(102))
        assertEquals("إرسال 103 عناصر إلى", items(103))
        assertEquals("إرسال 111 عنصرًا إلى", items(111))
    }

    @Test
    fun englishKeepsItsWording() {
        assertEquals("Send 1 item to", EnglishStrings.sendItemsTo(1))
        assertEquals("Send 5 items to", EnglishStrings.sendItemsTo(5))
        assertEquals("2 items, 3 KB in total", EnglishStrings.offerSummary(2, 3 * 1024))
        assertEquals("pairing failed: peer_rejected", EnglishStrings.nodeError(NodeError.PairingFailed("peer_rejected")))
        assertEquals("could not connect to Laptop", EnglishStrings.nodeError(NodeError.ConnectFailed("Laptop")))
    }

    @Test
    fun peerTextIsSanitizedAndIsolatedInArabic() {
        // A peer's bidi override must not survive; the name is wrapped in an isolate instead.
        val line = ArabicStrings.pairedWith("Evil‮txeT")
        assertEquals("تم الاقتران مع ⁨EviltxeT⁩", line)
        assertEquals("could not connect to EviltxeT", EnglishStrings.nodeError(NodeError.ConnectFailed("Evil‮txeT")))
    }

    @Test
    fun unknownReasonCodesAreShownAsIs() {
        assertEquals("فشل النقل: انقطع الاتصال", ArabicStrings.nodeError(NodeError.TransferFailed("disconnected")))
        assertEquals("فشل النقل: ⁨weird⁩", ArabicStrings.nodeError(NodeError.TransferFailed("weird")))
    }

    @Test
    fun everyNodeErrorHasArabicText() {
        val errors = listOf(
            NodeError.SaveReceivedFailed("a", null), NodeError.ReceiveFailed("a", "busy"), NodeError.PairInApp,
            NodeError.NotStarted, NodeError.Unexpected("x"), NodeError.AdvertiseFailed("x"),
            NodeError.SaveStateFailed("trust", "x"), NodeError.ReadStateFailed("settings", "x"), NodeError.DeviceNotFound,
            NodeError.ConnectFailed("a"), NodeError.DeviceIdMismatch, NodeError.PairingInProgress, NodeError.NotPaired,
            NodeError.FingerprintMismatch, NodeError.Rejected("declined"), NodeError.TransferFailed("integrity"),
            NodeError.SavePairingFailed("a", "x"), NodeError.PairingThrottled, NodeError.PairingFailed("version"),
        )
        errors.forEach { assertTrue(ArabicStrings.nodeError(it).isNotBlank(), it.toString()) }
    }

    @Test
    fun displayMessageKeepsBalancedIsolatesOnly() {
        assertEquals("a ⁨b⁩ c", displayMessage("a ⁨b⁩ c", 200))
        assertEquals("a b", displayMessage("a‮ ‏b\u0007", 200))
        assertEquals("ab", displayMessage("a⁩b", 200)) // A stray closing isolate is dropped.
        // A cut inside an isolate still closes it.
        assertEquals("ab⁨cd…⁩", displayMessage("ab⁨cdefgh⁩", 6))
    }
}
