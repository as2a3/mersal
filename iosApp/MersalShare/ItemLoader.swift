import Foundation
import UniformTypeIdentifiers

/// One shared item, ready to hand to the Kotlin ShareSession.
enum LoadedItem {
    /// A copy in the extension's tmp dir, streamed from disk when sent.
    case file(url: URL, name: String, mime: String?)
    case text(String)
    case link(String)
}

/// An item that could not be loaded; the others can still be sent.
struct ItemFailure: Identifiable {
    let id = UUID()
    let name: String
    let message: String
}

/// What the attachments of the share request turned into, in their original order.
struct LoadResult {
    var items: [LoadedItem] = []
    var failures: [ItemFailure] = []
}

/// Loads the share request's NSItemProviders into sendable items. Files are copied (never read into
/// memory) into `tmp/<uuid>/<original name>`, because the URLs the providers hand out are deleted as
/// soon as their completion handler returns.
enum ItemLoader {
    /// At most this many providers load at once.
    static let maxConcurrentLoads = 4

    /// Loads all [providers], at most [maxConcurrentLoads] at a time.
    static func load(_ providers: [NSItemProvider]) async -> LoadResult {
        var outcomes = [Result<LoadedItem, LoadError>?](repeating: nil, count: providers.count)
        await withTaskGroup(of: (Int, Result<LoadedItem, LoadError>).self) { group in
            var next = 0
            func addNext() {
                guard next < providers.count else { return }
                let index = next
                let provider = providers[index]
                next += 1
                group.addTask { (index, await loadOne(provider)) }
            }
            for _ in 0..<min(maxConcurrentLoads, providers.count) { addNext() }
            while let (index, outcome) = await group.next() {
                outcomes[index] = outcome
                addNext()
            }
        }
        var result = LoadResult()
        for outcome in outcomes {
            switch outcome {
            case .success(let item)?: result.items.append(item)
            case .failure(let error)?: result.failures.append(ItemFailure(name: error.name, message: error.message))
            case nil: break
            }
        }
        return result
    }

    /// Deletes the copies made by [load].
    static func removeCopies(of items: [LoadedItem]) {
        for case .file(let url, _, _) in items {
            try? FileManager.default.removeItem(at: url.deletingLastPathComponent())
        }
    }

    struct LoadError: Error {
        let name: String
        let message: String
    }

    private static func loadOne(_ provider: NSItemProvider) async -> Result<LoadedItem, LoadError> {
        let label = provider.suggestedName ?? "Item"
        if provider.hasItemConformingToTypeIdentifier(UTType.fileURL.identifier) {
            return await loadURL(provider, type: .fileURL, label: label)
        }
        if let type = fileType(of: provider, conformingTo: [.image, .movie]) {
            return await loadFile(provider, type: type, label: label)
        }
        if provider.hasItemConformingToTypeIdentifier(UTType.url.identifier) {
            return await loadURL(provider, type: .url, label: label)
        }
        if provider.hasItemConformingToTypeIdentifier(UTType.plainText.identifier) {
            return await loadText(provider, label: label)
        }
        if let type = fileType(of: provider, conformingTo: [.data]) {
            return await loadFile(provider, type: type, label: label)
        }
        return .failure(LoadError(name: label, message: "This kind of item can't be sent."))
    }

    /// The provider's most specific registered type that conforms to one of [types].
    private static func fileType(of provider: NSItemProvider, conformingTo types: [UTType]) -> String? {
        provider.registeredTypeIdentifiers.first { id in
            guard let type = UTType(id) else { return false }
            return types.contains { type.conforms(to: $0) }
        }
    }

    /// `loadFileRepresentation`, copied inside the completion handler (the URL is deleted after it).
    private static func loadFile(_ provider: NSItemProvider, type: String, label: String) async -> Result<LoadedItem, LoadError> {
        let suggested = provider.suggestedName
        return await withCheckedContinuation { continuation in
            _ = provider.loadFileRepresentation(forTypeIdentifier: type) { url, error in
                guard let url else {
                    continuation.resume(returning: .failure(LoadError(name: label, message: describe(error))))
                    return
                }
                let name = fileName(suggested: suggested, source: url, type: type)
                continuation.resume(returning: copy(url, as: name, label: label))
            }
        }
    }

    /// A URL item: a file URL is copied and sent as a file, any other URL is sent as a link.
    private static func loadURL(_ provider: NSItemProvider, type: UTType, label: String) async -> Result<LoadedItem, LoadError> {
        await loadItem(provider, type: type, label: label) { item in
            let url: URL?
            switch item {
            case let value as URL: url = value
            case let value as NSURL: url = value as URL
            case let value as Data: url = URL(dataRepresentation: value, relativeTo: nil)
            case let value as String: url = URL(string: value)
            default: url = nil
            }
            guard let url else { return nil }
            return fromURL(url, label: label)
        }
    }

    /// Text, however the provider holds it (a string, an attributed string, UTF-8 data, or a file).
    private static func loadText(_ provider: NSItemProvider, label: String) async -> Result<LoadedItem, LoadError> {
        await loadItem(provider, type: .plainText, label: label) { item in
            switch item {
            case let value as String: return .success(.text(value))
            case let value as NSAttributedString: return .success(.text(value.string))
            case let value as Data: return String(data: value, encoding: .utf8).map { .success(.text($0)) }
            case let value as URL: return fromURL(value, label: label)
            default: return nil
            }
        }
    }

    /// `loadItem` (which hands back whatever class the sender registered), converted by [convert];
    /// nil from it means the item had an unusable class.
    private static func loadItem(
        _ provider: NSItemProvider, type: UTType, label: String,
        convert: @escaping (NSSecureCoding) -> Result<LoadedItem, LoadError>?
    ) async -> Result<LoadedItem, LoadError> {
        let id = provider.registeredTypeIdentifiers.first { UTType($0)?.conforms(to: type) == true } ?? type.identifier
        return await withCheckedContinuation { continuation in
            provider.loadItem(forTypeIdentifier: id, options: nil) { item, error in
                guard let item else {
                    continuation.resume(returning: .failure(LoadError(name: label, message: describe(error))))
                    return
                }
                let result = convert(item)
                    ?? .failure(LoadError(name: label, message: "This kind of item can't be sent."))
                continuation.resume(returning: result)
            }
        }
    }

    /// A file URL becomes a copied file, any other URL a link.
    private static func fromURL(_ url: URL, label: String) -> Result<LoadedItem, LoadError> {
        guard url.isFileURL else { return .success(.link(url.absoluteString)) }
        let scoped = url.startAccessingSecurityScopedResource()
        defer { if scoped { url.stopAccessingSecurityScopedResource() } }
        return copy(url, as: url.lastPathComponent, label: label)
    }

    /// Copies [source] to `tmp/<uuid>/<name>` (a file-system copy, never through memory).
    private static func copy(_ source: URL, as name: String, label: String) -> Result<LoadedItem, LoadError> {
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString, isDirectory: true)
        let target = dir.appendingPathComponent(name, isDirectory: false)
        do {
            try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
            try FileManager.default.copyItem(at: source, to: target)
        } catch {
            try? FileManager.default.removeItem(at: dir)
            return .failure(LoadError(name: label, message: describe(error)))
        }
        let mime = UTType(filenameExtension: target.pathExtension)?.preferredMIMEType
        return .success(.file(url: target, name: name, mime: mime))
    }

    /// The original name: the provider's suggested name, given the file's extension if it has none.
    private static func fileName(suggested: String?, source: URL, type: String) -> String {
        guard let suggested, !suggested.isEmpty else { return source.lastPathComponent }
        let safe = suggested.replacingOccurrences(of: "/", with: "_")
        if !(safe as NSString).pathExtension.isEmpty { return safe }
        let ext = source.pathExtension.isEmpty ? (UTType(type)?.preferredFilenameExtension ?? "") : source.pathExtension
        return ext.isEmpty ? safe : "\(safe).\(ext)"
    }

    private static func describe(_ error: Error?) -> String {
        error?.localizedDescription ?? "It could not be loaded."
    }
}
