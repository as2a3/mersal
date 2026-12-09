import Foundation
import Shared

/// The share sheet's state machine over the Kotlin ShareSession. Main-thread only: the session's
/// callbacks arrive on the main queue.
@MainActor
final class ShareModel: ObservableObject {
    enum Phase: Equatable {
        /// The session is starting and/or the items are loading.
        case loading
        /// Pick a device (or the empty state when none is listed).
        case devices
        case needsSetup(String)
        case sending(device: String, progress: Double)
        case done
        case error(String)
    }

    @Published private(set) var phase: Phase = .loading
    @Published private(set) var devices: [ShareDevice] = []
    @Published private(set) var failures: [ItemFailure] = []
    @Published private(set) var itemCount = 0

    /// Called once, with true when the items were sent (completeRequest) or false (cancelRequest).
    var onFinish: ((Bool) -> Void)?

    private let session = ShareSession()
    private var observation: Shared.Cancellable?
    private var items: [LoadedItem] = []
    private var sessionReady = false
    private var itemsLoaded = false
    private var finished = false

    func start(providers: [NSItemProvider]) {
        session.start { [weak self] state in self?.sessionStarted(state) }
        Task {
            let result = await ItemLoader.load(providers)
            itemsLoaded(result)
        }
    }

    private func sessionStarted(_ state: ShareState) {
        switch state {
        case let setup as ShareState.NeedsSetup:
            phase = .needsSetup(setup.message)
        case let failed as ShareState.Failed:
            phase = .error(failed.message)
        default:
            sessionReady = true
            observation = session.observeDevices { [weak self] list in self?.devices = list }
            showDevicesIfReady()
        }
    }

    private func itemsLoaded(_ result: LoadResult) {
        if finished {
            ItemLoader.removeCopies(of: result.items)
            return
        }
        items = result.items
        failures = result.failures
        itemCount = result.items.count
        itemsLoaded = true
        if items.isEmpty, case .loading = phase {
            let reason = result.failures.first.map { "\($0.name): \($0.message)" } ?? "There was nothing to share."
            phase = .error("Nothing could be loaded. \(reason)")
            return
        }
        showDevicesIfReady()
    }

    private func showDevicesIfReady() {
        if sessionReady, itemsLoaded, case .loading = phase { phase = .devices }
    }

    func send(to device: ShareDevice) {
        guard case .devices = phase, !items.isEmpty else { return }
        phase = .sending(device: device.name, progress: 0)
        session.send(
            deviceId: device.deviceId,
            items: items.map(Self.shareItem),
            onProgress: { [weak self] fraction in
                guard let self, case .sending(let name, _) = self.phase else { return }
                self.phase = .sending(device: name, progress: fraction.doubleValue)
            },
            onDone: { [weak self] message in self?.sendDone(message) }
        )
    }

    private func sendDone(_ message: String?) {
        guard !finished else { return }
        if let message {
            phase = .error(message)
            return
        }
        phase = .done
        DispatchQueue.main.asyncAfter(deadline: .now() + 1) { [weak self] in self?.finish(sent: true) }
    }

    /// Every way out (Cancel, Close, swipe-down, done): stops the send and the session, then ends the
    /// request. Idempotent.
    func finish(sent: Bool) {
        guard !finished else { return }
        finished = true
        observation?.cancel()
        observation = nil
        session.cancel()
        session.close()
        ItemLoader.removeCopies(of: items)
        items = []
        onFinish?(sent)
        onFinish = nil
    }

    private static func shareItem(_ item: LoadedItem) -> ShareItem {
        switch item {
        case let .file(url, name, mime): return ShareItem.companion.fileItem(path: url.path, name: name, mime: mime)
        case let .text(text): return ShareItem.companion.textItem(text: text)
        case let .link(url): return ShareItem.companion.linkItem(url: url)
        }
    }
}
