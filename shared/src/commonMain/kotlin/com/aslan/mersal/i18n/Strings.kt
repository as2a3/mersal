package com.aslan.mersal.i18n

import com.aslan.mersal.node.NodeError
import com.aslan.mersal.ui.displayFileName
import com.aslan.mersal.ui.displaySafe

/**
 * Every user-facing text, in one language. Arguments are raw (they may come from a peer or an
 * exception): implementations make each one display-safe before putting it in a sentence.
 * Numbers are always written with Western digits, so codes and sizes read the same on both devices.
 */
interface Strings {
    /** True for a right-to-left language. */
    val isRtl: Boolean

    /**
     * Already display-safe text shown on its own (a device name, a path, a URL), made to keep its
     * own direction in this language's layout: "/Users/me" must not become "Users/me/" in Arabic.
     */
    fun standalone(text: String): String

    // --- Devices and threads ---
    val settings: String
    val receivingAsk: String
    val receivingOnlyMine: String
    val badgePaired: String
    val badgeNew: String
    val unpair: String
    val pair: String
    val open: String
    fun sending(peer: String): String

    /** A peer's platform ("android", "ios", "desktop"), for its row in the device list. */
    fun platformName(platform: String): String

    // --- Threads ---
    val devices: String
    val newNearby: String
    val lookingForDevices: String
    val onThisNetwork: String
    val notNearby: String
    val notPaired: String
    val threadEmpty: String
    val chooseDevice: String
    val messagePlaceholder: String
    val attachFiles: String
    val deviceOptions: String
    val delivered: String
    val notDelivered: String
    val sendingShort: String
    val copiedToClipboard: String
    val notNearbyToSend: String
    fun pairToSend(peer: String): String

    /** A preview of this device's own last message: "You: photo.jpg". [text] is already display-safe. */
    fun fromYou(text: String): String
    fun fileCount(count: Int): String

    // --- Appearance ---
    val appearance: String
    val themeMode: String
    val modeSystem: String
    val modeLight: String
    val modeDark: String
    val homeStyle: String
    val styleThreads: String
    val styleThreadsHint: String
    val styleOrbit: String
    val styleOrbitHint: String
    val styleCalm: String
    val styleCalmHint: String

    // --- Orbit and Calm homes ---
    val whosNearby: String
    val orbitHint: String
    val you: String
    fun visibleAs(name: String): String
    val sendSomething: String
    val sendSomethingHint: String
    val sendTo: String
    val noDeviceToSendTo: String
    val recentlyReceived: String
    val nothingReceivedYet: String
    fun moreDevices(count: Int): String

    // --- Onboarding ---
    val onboardingSkip: String
    val onboardingNext: String
    val onboardingStart: String
    val intro1Title: String
    val intro1Body: String
    val intro2Title: String
    val intro2Body: String
    val intro3Title: String
    val intro3Body: String
    val intro4Title: String
    val intro4Body: String
    fun pageOf(page: Int, count: Int): String

    // --- Dialogs ---
    fun pairWith(peer: String): String
    fun replacesPairing(peer: String): String
    val checkCode: String
    val match: String
    val cancel: String
    fun wantsToSend(peer: String, trusted: Boolean): String
    val unpairedWarning: String

    /** "3 items, 12 MB in total". */
    fun offerSummary(count: Int, totalBytes: Long): String
    fun textItem(text: String): String
    fun linkItem(url: String): String
    fun andMore(count: Int): String
    val accept: String
    val decline: String
    val send: String
    fun fileSize(bytes: Long): String

    /** A peer's file name (shortened, extension kept) with its size: "photo.jpg (2 MB)". */
    fun fileWithSize(name: String, bytes: Long): String

    // --- Settings ---
    val back: String
    val deviceName: String
    val saveName: String
    val seenAsHint: String
    val editName: String
    val receiving: String
    val onlyMyDevices: String
    val onlyMyDevicesHint: String
    val languageAuto: String
    val receivedFiles: String
    val changeFolder: String
    val resetFolder: String
    val downloadsMersal: String
    val onMyIphoneMersal: String
    fun folderPickFailed(detail: String): String
    fun saveFolderUnavailable(default: String): String
    val policyAsk: String
    val policyOnlyMine: String
    val language: String
    val languageSystem: String

    // --- Messages ---
    fun sentItems(count: Int, peer: String): String
    fun pairedWith(peer: String): String
    fun textTooLong(max: Int): String
    val refuseLink: String
    fun couldntHandleEvent(detail: String): String
    fun couldntCopy(detail: String): String
    fun couldntOpenLink(detail: String): String
    fun couldntShowFile(detail: String): String
    fun couldntReadSize(name: String): String
    fun discoveryFailed(starting: Boolean, detail: String): String
    fun couldNotStart(detail: String): String
    fun nodeError(error: NodeError): String

    // --- Platform actions ---
    val showInFolder: String
    val showInFiles: String
    val sendFilesTitle: String
    val couldntOpenPicker: String
    val someFilesUnreadable: String
    val saveToPhotos: String
    val savedToPhotos: String
    fun couldntSaveToPhotos(detail: String): String
    val photosFileNotFound: String
    val photosUnreadable: String
    val photosRestricted: String
    val photosAllowInSettings: String
    val unknownError: String

    // --- iOS app start ---
    fun keychainRefusedStore(status: String): String
    val sharedStorageUnavailableReinstall: String
    fun couldNotMoveIdentity(detail: String): String
    fun couldNotMovePairings(detail: String): String

    // --- Share extension ---
    val appName: String
    val loading: String
    val shareAgain: String
    val sent: String
    val couldntSend: String
    val noPairedNearby: String
    fun sendItemsTo(count: Int): String
    val notIncluded: String
    val close: String
    fun nothingLoaded(reason: String): String
    val nothingToShare: String
    val defaultItemName: String
    val unsupportedItem: String
    val itemUnreadable: String
    val openAppToFinishSetup: String
    fun keychainRefusedLoad(status: String): String
    val sharedStorageUnavailable: String
    val notReady: String
    val anotherSendInProgress: String
    val nothingToSend: String
    fun couldntRead(name: String): String
    fun sendFailed(detail: String): String
}

/** U+2068 FIRST STRONG ISOLATE … U+2069 POP DIRECTIONAL ISOLATE: keeps [s] from reordering the sentence around it. */
internal fun isolate(s: String): String = "⁨$s⁩"

private fun detailOf(s: String): String = displaySafe(s, 160)

object EnglishStrings : Strings {
    private fun peer(s: String) = displaySafe(s, 40)

    override val isRtl = false
    override fun standalone(text: String) = text

    override val settings = "Settings"
    override val receivingAsk = "Receiving: ask me"
    override val receivingOnlyMine = "Receiving: only my devices"
    override val badgePaired = "Paired"
    override val badgeNew = "New"
    override val unpair = "Unpair"
    override val pair = "Pair"
    override val open = "Open"
    override fun sending(peer: String) = "Sending to ${peer(peer)}…"

    override val devices = "Devices"
    override val newNearby = "New nearby"
    override val lookingForDevices = "Looking for devices on this network…"
    override val onThisNetwork = "On this network"
    override val notNearby = "Not nearby"
    override val notPaired = "Not paired"
    override val threadEmpty = "Nothing here yet. Send a file, some text or a link."
    override val chooseDevice = "Choose a device to send to"
    override val messagePlaceholder = "Text or link to send…"
    override val attachFiles = "Attach files"
    override val deviceOptions = "Device options"
    override val delivered = "Delivered"
    override val notDelivered = "Not delivered"
    override val sendingShort = "Sending…"
    override val copiedToClipboard = "Copied to clipboard"
    override val notNearbyToSend = "This device isn't on the network right now."
    override fun pairToSend(peer: String) = "Pair with ${peer(peer)} to send to it."
    override fun fromYou(text: String) = "You: $text"
    override fun fileCount(count: Int) = if (count == 1) "1 file" else "$count files"

    override val appearance = "Appearance"
    override val themeMode = "Theme"
    override val modeSystem = "System"
    override val modeLight = "Light"
    override val modeDark = "Dark"
    override val homeStyle = "Home screen style"
    override val styleThreads = "Threads"
    override val styleThreadsHint = "Your devices as a list, each with its latest message"
    override val styleOrbit = "Orbit"
    override val styleOrbitHint = "Nearby devices around you on a radar"
    override val styleCalm = "Calm"
    override val styleCalmHint = "One big send button, devices and what you received"

    override val whosNearby = "Who's nearby"
    override val orbitHint = "Tap a device to open it, or a new one to pair."
    override val you = "You"
    override fun visibleAs(name: String) = "Visible as ${peer(name)}"
    override val sendSomething = "Send something"
    override val sendSomethingHint = "Files, photos or text, to a device nearby"
    override val sendTo = "Send to"
    override val noDeviceToSendTo = "None of your paired devices is on this network."
    override val recentlyReceived = "Recently received"
    override val nothingReceivedYet = "Nothing received yet"
    override fun moreDevices(count: Int) = "+$count more"

    override val onboardingSkip = "Skip"
    override val onboardingNext = "Next"
    override val onboardingStart = "Get started"
    override val intro1Title = "Send anything to your devices"
    override val intro1Body = "Files, photos, text and links go straight between your phone and computer on the same Wi-Fi. No account, no internet."
    override val intro2Title = "Pair once"
    override val intro2Body = "Open Mersal on both devices, tap Pair and check that the same code shows on both. From then on, they know each other."
    override val intro3Title = "It stays between your devices"
    override val intro3Body = "Everything travels encrypted, directly from one device to the other. Nothing is uploaded anywhere."
    override val intro4Title = "Make it yours"
    override val intro4Body = "Pick light or dark and how your home screen looks. You can change this later in Settings."
    override fun pageOf(page: Int, count: Int) = "Page $page of $count"
    override fun platformName(platform: String) = displaySafe(platform, 20)

    override fun pairWith(peer: String) = "Pair with ${peer(peer)}"
    override fun replacesPairing(peer: String) = "This will replace your existing pairing with ${peer(peer)}"
    override val checkCode = "Check that this code matches on the other device:"
    override val match = "Match"
    override val cancel = "Cancel"
    override fun wantsToSend(peer: String, trusted: Boolean) =
        if (trusted) "${peer(peer)} wants to send" else "${peer(peer)} (Unknown device) wants to send"
    override val unpairedWarning = "This device is not paired. Its name is not verified."
    override fun offerSummary(count: Int, totalBytes: Long) =
        "$count item${if (count == 1) "" else "s"}, ${fileSize(totalBytes)} in total"
    override fun textItem(text: String) = "Text: " + displaySafe(text, 60)
    override fun linkItem(url: String) = "Link: " + displaySafe(url, 60)
    override fun andMore(count: Int) = "and $count more"
    override val accept = "Accept"
    override val decline = "Decline"
    override val send = "Send"
    override fun fileWithSize(name: String, bytes: Long) = "${displayFileName(name, 60)} (${fileSize(bytes)})"
    override fun fileSize(bytes: Long) = when {
        bytes < 1024 -> "$bytes B"
        bytes < 1024 * 1024 -> "${bytes / 1024} KB"
        else -> "${bytes / (1024 * 1024)} MB"
    }

    override val back = "Back"
    override val deviceName = "Device name"
    override val saveName = "Save name"
    override val seenAsHint = "How others see you on the network"
    override val editName = "Edit name"
    override val receiving = "Receiving"
    override val onlyMyDevices = "Only my devices"
    override val onlyMyDevicesHint = "When off, you're asked before an unknown device can send"
    override val languageAuto = "Auto"
    override val receivedFiles = "Received files"
    override val changeFolder = "Change"
    override val resetFolder = "Reset to default"
    override val downloadsMersal = "Downloads › Mersal"
    override val onMyIphoneMersal = "On My iPhone › Mersal"
    override fun folderPickFailed(detail: String) = "Couldn't open the folder picker: $detail"
    override fun saveFolderUnavailable(default: String) =
        "The chosen folder is no longer available. Files are saved to $default instead."
    override val policyAsk = "Ask me for unknown devices"
    override val policyOnlyMine = "Only my paired devices"
    override val language = "Language"
    override val languageSystem = "System default"

    override fun sentItems(count: Int, peer: String) =
        "Sent ${if (count == 1) "1 item" else "$count items"} to ${peer(peer)}"
    override fun pairedWith(peer: String) = "Paired with ${peer(peer)}"
    override fun textTooLong(max: Int) = "Text is too long (max $max characters)"
    override val refuseLink = "Refusing to open this link"
    override fun couldntHandleEvent(detail: String) = "Couldn't handle event: ${detailOf(detail)}"
    override fun couldntCopy(detail: String) = "Couldn't copy to clipboard: ${detailOf(detail)}"
    override fun couldntOpenLink(detail: String) = "Couldn't open link: ${detailOf(detail)}"
    override fun couldntShowFile(detail: String) = "Couldn't show file: ${detailOf(detail)}"
    override fun couldntReadSize(name: String) = "Couldn't read size of ${displayFileName(name, 60)}"
    override fun discoveryFailed(starting: Boolean, detail: String) =
        "Discovery could not ${if (starting) "start" else "stop"}: ${detailOf(detail)}"
    override fun couldNotStart(detail: String) = "Mersal could not start: ${detailOf(detail)}"

    override fun nodeError(error: NodeError): String = when (error) {
        is NodeError.SaveReceivedFailed -> "could not save files from ${peer(error.from)}: ${detailOf(error.detail.toString())}"
        is NodeError.ReceiveFailed -> "receive from ${peer(error.from)} failed: ${detailOf(error.reason)}"
        NodeError.PairInApp -> "Pair devices in the Mersal app"
        NodeError.NotStarted -> "not started"
        is NodeError.Unexpected -> detailOf(error.detail)
        is NodeError.AdvertiseFailed -> "could not advertise: ${detailOf(error.detail)}"
        is NodeError.SaveStateFailed -> "could not save ${error.what}: ${detailOf(error.detail)}"
        is NodeError.ReadStateFailed -> "could not read saved ${error.what}: ${detailOf(error.detail)}"
        NodeError.DeviceNotFound -> "device not found"
        is NodeError.ConnectFailed -> "could not connect to ${peer(error.name)}"
        NodeError.DeviceIdMismatch -> "device id mismatch"
        NodeError.PairingInProgress -> "another pairing is in progress"
        NodeError.NotPaired -> "not paired"
        NodeError.FingerprintMismatch -> "fingerprint mismatch"
        is NodeError.Rejected -> "rejected: ${detailOf(error.reason)}"
        is NodeError.TransferFailed -> "transfer failed: ${detailOf(error.reason)}"
        is NodeError.SavePairingFailed -> "could not save pairing with ${peer(error.name)}: ${detailOf(error.detail)}"
        NodeError.PairingThrottled -> "Pairing refused — too many attempts, try again in a minute"
        is NodeError.PairingFailed -> "pairing failed: ${detailOf(error.reason)}"
    }

    override val showInFolder = "Show in folder"
    override val showInFiles = "Show in Files"
    override val sendFilesTitle = "Send files"
    override val couldntOpenPicker = "Couldn't open the file picker"
    override val someFilesUnreadable = "Some files couldn't be read"
    override val saveToPhotos = "Save to Photos"
    override val savedToPhotos = "Saved to Photos"
    override fun couldntSaveToPhotos(detail: String) = "Couldn't save to Photos: ${detailOf(detail)}"
    override val photosFileNotFound = "file not found"
    override val photosUnreadable = "unreadable file"
    override val photosRestricted = "Saving to Photos is restricted on this device"
    override val photosAllowInSettings = "Allow Mersal to add to Photos in Settings"
    override val unknownError = "unknown error"

    override fun keychainRefusedStore(status: String) =
        "The Keychain refused to store this device's identity (OSStatus $status)."
    override val sharedStorageUnavailableReinstall =
        "Mersal's shared storage is unavailable. Update or reinstall the app (you may need to pair again)."
    override fun couldNotMoveIdentity(detail: String) =
        "Could not move this device's identity to shared storage (${detailOf(detail)})."
    override fun couldNotMovePairings(detail: String) =
        "Could not move your pairings and settings to shared storage (${detailOf(detail)})."

    override val appName = "Mersal"
    override val loading = "Loading…"
    override val shareAgain = "Then share again."
    override val sent = "Sent"
    override val couldntSend = "Couldn't send"
    override val noPairedNearby = "No paired devices nearby. Pair devices in the Mersal app first."
    override fun sendItemsTo(count: Int) = if (count == 1) "Send 1 item to" else "Send $count items to"
    override val notIncluded = "Not included"
    override val close = "Close"
    override fun nothingLoaded(reason: String) = "Nothing could be loaded. $reason"
    override val nothingToShare = "There was nothing to share."
    override val defaultItemName = "Item"
    override val unsupportedItem = "This kind of item can't be sent."
    override val itemUnreadable = "It could not be loaded."
    override val openAppToFinishSetup = "Open Mersal to finish setup."
    override fun keychainRefusedLoad(status: String) =
        "The Keychain refused to load this device's identity (OSStatus $status)."
    override val sharedStorageUnavailable = "Mersal's shared storage is unavailable."
    override val notReady = "Not ready"
    override val anotherSendInProgress = "Another send is in progress"
    override val nothingToSend = "Nothing to send"
    override fun couldntRead(name: String) = "Couldn't read ${displayFileName(name, 60)}"
    override fun sendFailed(detail: String) = "Send failed: ${detailOf(detail)}"
}

/**
 * Arabic (Modern Standard). Every peer-provided name is wrapped in [isolate], so a Latin name in an
 * Arabic sentence (or the reverse) never reorders the words around it.
 */
object ArabicStrings : Strings {
    private fun peer(s: String) = isolate(displaySafe(s, 40))
    private fun detail(s: String) = isolate(detailOf(s))

    /**
     * Arabic plural forms (CLDR): 0, 1, 2, 3–10 (by the last two digits), 11–99 (by the last two
     * digits), and the rest (100, 101, 102, …).
     */
    internal fun plural(n: Long, zero: String, one: String, two: String, few: String, many: String, other: String): String {
        val m = n % 100
        return when {
            n == 0L -> zero
            n == 1L -> one
            n == 2L -> two
            m in 3..10 -> few
            m in 11..99 -> many
            else -> other
        }
    }

    /** The reason codes the protocol uses, in words; anything else is shown as is. */
    private fun reason(code: String): String = when (code) {
        "declined" -> "رفض الجهاز الآخر الاستلام"
        "busy" -> "الجهاز الآخر مشغول"
        "untrusted" -> "لا يقبل الجهاز الآخر إلا من أجهزته المقترنة"
        "disconnected" -> "انقطع الاتصال"
        "integrity" -> "حجم الملف أو بصمته غير مطابقَين"
        "protocol" -> "رسالة غير متوقعة من الجهاز الآخر"
        "version" -> "إصدار مرسال على الجهاز الآخر غير متوافق"
        "peer_rejected" -> "رفض الجهاز الآخر الرمز"
        else -> detail(code)
    }

    private fun stateName(what: String): String = when (what) {
        "settings" -> "الإعدادات"
        "trust" -> "الأجهزة المقترنة"
        else -> isolate(displaySafe(what, 20))
    }

    override val isRtl = true
    override fun standalone(text: String) = isolate(text)

    override val settings = "الإعدادات"
    override val receivingAsk = "الاستلام: اسألني"
    override val receivingOnlyMine = "الاستلام: من أجهزتي فقط"
    override val badgePaired = "مقترن"
    override val badgeNew = "جديد"
    override val unpair = "إلغاء الاقتران"
    override val pair = "اقتران"
    override val open = "فتح"
    override fun sending(peer: String) = "جارٍ الإرسال إلى ${peer(peer)}…"

    override val devices = "الأجهزة"
    override val newNearby = "أجهزة جديدة قريبة"
    override val lookingForDevices = "جارٍ البحث عن أجهزة على هذه الشبكة…"
    override val onThisNetwork = "على هذه الشبكة"
    override val notNearby = "ليس قريباً"
    override val notPaired = "غير مقترن"
    override val threadEmpty = "لا شيء هنا بعد. أرسل ملفاً أو نصاً أو رابطاً."
    override val chooseDevice = "اختر جهازاً للإرسال إليه"
    override val messagePlaceholder = "نص أو رابط للإرسال…"
    override val attachFiles = "إرفاق ملفات"
    override val deviceOptions = "خيارات الجهاز"
    override val delivered = "تم التسليم"
    override val notDelivered = "لم يُسلَّم"
    override val sendingShort = "جارٍ الإرسال…"
    override val copiedToClipboard = "نُسخ إلى الحافظة"
    override val notNearbyToSend = "هذا الجهاز ليس على الشبكة الآن."
    override fun pairToSend(peer: String) = "اقترن بـ${peer(peer)} لترسل إليه."
    override fun fromYou(text: String) = "أنت: " + isolate(text)
    override fun fileCount(count: Int) =
        plural(count.toLong(), "لا ملفات", "ملف واحد", "ملفان", "$count ملفات", "$count ملفاً", "$count ملف")

    override val appearance = "المظهر"
    override val themeMode = "السمة"
    override val modeSystem = "حسب النظام"
    override val modeLight = "فاتح"
    override val modeDark = "داكن"
    override val homeStyle = "نمط الشاشة الرئيسية"
    override val styleThreads = "محادثات"
    override val styleThreadsHint = "أجهزتك في قائمة، مع آخر رسالة لكل جهاز"
    override val styleOrbit = "مدار"
    override val styleOrbitHint = "الأجهزة القريبة حولك على رادار"
    override val styleCalm = "هادئ"
    override val styleCalmHint = "زر إرسال كبير، والأجهزة، وما استلمته"

    override val whosNearby = "من القريب منك"
    override val orbitHint = "اضغط على جهاز لفتحه، أو على جهاز جديد للاقتران به."
    override val you = "أنت"
    override fun visibleAs(name: String) = "جهازك ظاهر باسم ${peer(name)}"
    override val sendSomething = "أرسل شيئاً"
    override val sendSomethingHint = "ملفات أو صور أو نص، إلى أي جهاز قريب"
    override val sendTo = "إرسال إلى"
    override val noDeviceToSendTo = "لا يوجد أيٌّ من أجهزتك المقترنة على هذه الشبكة."
    override val recentlyReceived = "المستلَمة مؤخراً"
    override val nothingReceivedYet = "لم يُستلَم شيء بعد"
    override fun moreDevices(count: Int) = "+⁦$count⁩ أخرى"

    override val onboardingSkip = "تخطٍّ"
    override val onboardingNext = "التالي"
    override val onboardingStart = "ابدأ"
    override val intro1Title = "أرسل أي شيء إلى أجهزتك"
    override val intro1Body = "ملفات وصور ونصوص وروابط تنتقل مباشرة بين هاتفك وحاسوبك على شبكة الواي فاي نفسها. بلا حساب وبلا إنترنت."
    override val intro2Title = "اقترن مرة واحدة"
    override val intro2Body = "افتح مرسال على الجهازين، واضغط «اقتران»، وتأكد أن الرمز نفسه يظهر على كليهما. بعدها يتعرّف كلٌّ منهما على الآخر."
    override val intro3Title = "يبقى بين أجهزتك"
    override val intro3Body = "ينتقل كل شيء مشفّراً من جهاز إلى آخر مباشرة، ولا يُرفع أي شيء إلى أي مكان."
    override val intro4Title = "اجعله على ذوقك"
    override val intro4Body = "اختر الوضع الفاتح أو الداكن، وشكل شاشتك الرئيسية. يمكنك تغيير ذلك لاحقاً من الإعدادات."
    override fun pageOf(page: Int, count: Int) = "الصفحة ⁦$page⁩ من ⁦$count⁩"
    override fun platformName(platform: String) = when (platform.lowercase()) {
        "android" -> "أندرويد"
        "ios" -> "iOS"
        "desktop" -> "حاسوب"
        else -> isolate(displaySafe(platform, 20))
    }

    override fun pairWith(peer: String) = "الاقتران مع ${peer(peer)}"
    override fun replacesPairing(peer: String) = "سيحلّ هذا محل اقترانك الحالي مع ${peer(peer)}"
    override val checkCode = "تأكّد من أن هذا الرمز مطابق لما يظهر على الجهاز الآخر:"
    override val match = "متطابق"
    override val cancel = "إلغاء"
    override fun wantsToSend(peer: String, trusted: Boolean) =
        if (trusted) "يريد ${peer(peer)} إرسال ملفات إليك" else "يريد ${peer(peer)} (جهاز غير معروف) إرسال ملفات إليك"
    override val unpairedWarning = "هذا الجهاز غير مقترن، واسمه غير موثَّق."
    override fun offerSummary(count: Int, totalBytes: Long): String {
        val items = plural(
            count.toLong(),
            zero = "لا عناصر", one = "عنصر واحد", two = "عنصران",
            few = "$count عناصر", many = "$count عنصرًا", other = "$count عنصر",
        )
        return "$items، بحجم إجمالي ${fileSize(totalBytes)}"
    }
    override fun textItem(text: String) = "نص: " + isolate(displaySafe(text, 60))
    override fun linkItem(url: String) = "رابط: " + isolate(displaySafe(url, 60))
    override fun andMore(count: Int) = plural(
        count.toLong(),
        zero = "", one = "وعنصر آخر", two = "وعنصران آخران",
        few = "و$count عناصر أخرى", many = "و$count عنصرًا آخر", other = "و$count عنصر آخر",
    )
    override val accept = "قبول"
    override val decline = "رفض"
    override val send = "إرسال"
    // The leading RLM makes the line right to left even though it starts with a (Latin) file name.
    override fun fileWithSize(name: String, bytes: Long) =
        "\u200F${isolate(displayFileName(name, 60))} (${fileSize(bytes)})"
    override fun fileSize(bytes: Long) = when {
        bytes < 1024 -> "$bytes بايت"
        bytes < 1024 * 1024 -> "${bytes / 1024} ك.ب"
        else -> "${bytes / (1024 * 1024)} م.ب"
    }

    override val back = "رجوع"
    override val deviceName = "اسم الجهاز"
    override val saveName = "حفظ الاسم"
    override val seenAsHint = "هكذا يراك الآخرون على الشبكة"
    override val editName = "تعديل الاسم"
    override val receiving = "الاستقبال"
    override val onlyMyDevices = "من أجهزتي فقط"
    override val onlyMyDevicesHint = "عند الإيقاف نسألك قبل أن يرسل إليك جهاز غير معروف"
    override val languageAuto = "تلقائي"
    override val receivedFiles = "الملفات المستلمة"
    override val changeFolder = "تغيير"
    override val resetFolder = "استعادة الافتراضي"
    override val downloadsMersal = "التنزيلات ‹ Mersal"
    override val onMyIphoneMersal = "على الـ iPhone ‹ Mersal"
    override fun folderPickFailed(detail: String) = "تعذّر فتح منتقي المجلدات: ${isolate(detail)}"
    override fun saveFolderUnavailable(default: String) =
        "المجلد المختار لم يعد متاحاً. ستُحفظ الملفات في ${isolate(default)} بدلاً منه."
    override val policyAsk = "اسألني عند الإرسال من أجهزة غير معروفة"
    override val policyOnlyMine = "أجهزتي المقترنة فقط"
    override val language = "اللغة"
    override val languageSystem = "لغة النظام"

    override fun sentItems(count: Int, peer: String): String {
        val items = plural(
            count.toLong(),
            zero = "لا عناصر", one = "عنصر واحد", two = "عنصرين",
            few = "$count عناصر", many = "$count عنصرًا", other = "$count عنصر",
        )
        return "تم إرسال $items إلى ${peer(peer)}"
    }
    override fun pairedWith(peer: String) = "تم الاقتران مع ${peer(peer)}"
    override fun textTooLong(max: Int) = "النص طويل جدًا (الحد الأقصى $max حرف)"
    override val refuseLink = "رُفض فتح هذا الرابط"
    override fun couldntHandleEvent(detail: String) = "تعذّرت معالجة حدث: ${detail(detail)}"
    override fun couldntCopy(detail: String) = "تعذّر النسخ إلى الحافظة: ${detail(detail)}"
    override fun couldntOpenLink(detail: String) = "تعذّر فتح الرابط: ${detail(detail)}"
    override fun couldntShowFile(detail: String) = "تعذّر عرض الملف: ${detail(detail)}"
    override fun couldntReadSize(name: String) = "تعذّرت قراءة حجم ${isolate(displayFileName(name, 60))}"
    override fun discoveryFailed(starting: Boolean, detail: String) =
        "${if (starting) "تعذّر بدء" else "تعذّر إيقاف"} البحث عن الأجهزة: ${detail(detail)}"
    override fun couldNotStart(detail: String) = "تعذّر تشغيل مرسال: ${detail(detail)}"

    override fun nodeError(error: NodeError): String = when (error) {
        is NodeError.SaveReceivedFailed ->
            "تعذّر حفظ الملفات الواردة من ${peer(error.from)}: ${detail(error.detail ?: unknownError)}"
        is NodeError.ReceiveFailed -> "فشل الاستلام من ${peer(error.from)}: ${reason(error.reason)}"
        NodeError.PairInApp -> "اقرن الأجهزة من تطبيق مرسال"
        NodeError.NotStarted -> "لم يبدأ مرسال بعد"
        is NodeError.Unexpected -> detail(error.detail)
        is NodeError.AdvertiseFailed -> "تعذّر إظهار هذا الجهاز للأجهزة القريبة: ${detail(error.detail)}"
        is NodeError.SaveStateFailed -> "تعذّر حفظ ${stateName(error.what)}: ${detail(error.detail)}"
        is NodeError.ReadStateFailed -> "تعذّرت قراءة ${stateName(error.what)} المحفوظة: ${detail(error.detail)}"
        NodeError.DeviceNotFound -> "لم يُعثَر على الجهاز"
        is NodeError.ConnectFailed -> "تعذّر الاتصال بالجهاز ${peer(error.name)}"
        NodeError.DeviceIdMismatch -> "معرّف الجهاز غير مطابق"
        NodeError.PairingInProgress -> "هناك عملية اقتران أخرى جارية"
        NodeError.NotPaired -> "الجهاز غير مقترن"
        NodeError.FingerprintMismatch -> "بصمة الجهاز غير مطابقة"
        is NodeError.Rejected -> "رُفض الإرسال: ${reason(error.reason)}"
        is NodeError.TransferFailed -> "فشل النقل: ${reason(error.reason)}"
        is NodeError.SavePairingFailed -> "تعذّر حفظ الاقتران مع ${peer(error.name)}: ${detail(error.detail)}"
        NodeError.PairingThrottled -> "رُفض الاقتران بسبب كثرة المحاولات، حاول مجددًا بعد دقيقة"
        is NodeError.PairingFailed -> "فشل الاقتران: ${reason(error.reason)}"
    }

    override val showInFolder = "إظهار في المجلد"
    override val showInFiles = "إظهار في الملفات"
    override val sendFilesTitle = "إرسال ملفات"
    override val couldntOpenPicker = "تعذّر فتح منتقي الملفات"
    override val someFilesUnreadable = "تعذّرت قراءة بعض الملفات"
    override val saveToPhotos = "حفظ في الصور"
    override val savedToPhotos = "تم الحفظ في الصور"
    override fun couldntSaveToPhotos(detail: String) = "تعذّر الحفظ في الصور: ${detail(detail)}"
    override val photosFileNotFound = "الملف غير موجود"
    override val photosUnreadable = "تعذّرت قراءة الملف"
    override val photosRestricted = "الحفظ في الصور مقيَّد على هذا الجهاز"
    override val photosAllowInSettings = "اسمح لمرسال بالإضافة إلى الصور من الإعدادات"
    override val unknownError = "خطأ غير معروف"

    override fun keychainRefusedStore(status: String) =
        "رفضت سلسلة المفاتيح حفظ هوية هذا الجهاز (OSStatus ⁦$status⁩)."
    override val sharedStorageUnavailableReinstall =
        "مساحة التخزين المشتركة لمرسال غير متاحة. حدّث التطبيق أو أعد تثبيته (قد تحتاج إلى الاقتران من جديد)."
    override fun couldNotMoveIdentity(detail: String) =
        "تعذّر نقل هوية هذا الجهاز إلى مساحة التخزين المشتركة (${detail(detail)})."
    override fun couldNotMovePairings(detail: String) =
        "تعذّر نقل اقتراناتك وإعداداتك إلى مساحة التخزين المشتركة (${detail(detail)})."

    override val appName = "مرسال"
    override val loading = "جارٍ التحميل…"
    override val shareAgain = "ثم شارك مرة أخرى."
    override val sent = "تم الإرسال"
    override val couldntSend = "تعذّر الإرسال"
    override val noPairedNearby = "لا توجد أجهزة مقترنة قريبة. اقرن الأجهزة من تطبيق مرسال أولًا."
    override fun sendItemsTo(count: Int) = plural(
        count.toLong(),
        zero = "إرسال إلى", one = "إرسال عنصر واحد إلى", two = "إرسال عنصرين إلى",
        few = "إرسال $count عناصر إلى", many = "إرسال $count عنصرًا إلى", other = "إرسال $count عنصر إلى",
    )
    override val notIncluded = "لم يُضمَّن"
    override val close = "إغلاق"
    override fun nothingLoaded(reason: String) = "تعذّر تحميل أي عنصر. $reason"
    override val nothingToShare = "لم يكن هناك ما يمكن مشاركته."
    override val defaultItemName = "عنصر"
    override val unsupportedItem = "لا يمكن إرسال هذا النوع من العناصر."
    override val itemUnreadable = "تعذّر تحميله."
    override val openAppToFinishSetup = "افتح مرسال لإكمال الإعداد."
    override fun keychainRefusedLoad(status: String) =
        "رفضت سلسلة المفاتيح تحميل هوية هذا الجهاز (OSStatus ⁦$status⁩)."
    override val sharedStorageUnavailable = "مساحة التخزين المشتركة لمرسال غير متاحة."
    override val notReady = "غير جاهز بعد"
    override val anotherSendInProgress = "هناك عملية إرسال أخرى جارية"
    override val nothingToSend = "لا يوجد ما يُرسَل"
    override fun couldntRead(name: String) = "تعذّرت قراءة ${isolate(displayFileName(name, 60))}"
    override fun sendFailed(detail: String) = "فشل الإرسال: ${detail(detail)}"
}
