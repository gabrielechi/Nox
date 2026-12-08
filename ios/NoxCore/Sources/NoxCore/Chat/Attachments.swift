import Foundation
import Synchronization

/// A file chosen to be sent: a copy in the app's own storage (photos and documents are copied out of the picker
/// first, because their security-scoped URLs do not outlive the picker).
public struct OutgoingFile: Sendable {
    /// Name shown to the recipient (no folders).
    public var name: String
    public var url: URL
    /// Size announced before reading, used for progress only.
    public var length: Int64
    public var lastModifiedUtc: Date?

    public init(name: String, url: URL, length: Int64, lastModifiedUtc: Date?) {
        self.name = name; self.url = url; self.length = length; self.lastModifiedUtc = lastModifiedUtc
    }

    /// The file at `url`, with the name and size of the file system.
    public init(url: URL, name: String? = nil) {
        let values = try? url.resourceValues(forKeys: [.fileSizeKey, .contentModificationDateKey])
        self.init(name: name ?? url.lastPathComponent, url: url, length: Int64(values?.fileSize ?? 0),
                  lastModifiedUtc: values?.contentModificationDate)
    }

    /// What `ChatAttachment.localPath` keeps for the sender's bubble.
    public var reference: String { url.path }
}

/// Where attachments live on this device. Downloads are decrypted into `workDirectory`, checked (every chunk
/// authenticated and the length equal to the encrypted metadata) and only then published: a damaged or altered file
/// never reaches the user's folders.
public protocol AttachmentStorage: Sendable {
    /// Private folder for temporary files: encrypted copies being uploaded and decrypted files being checked.
    var workDirectory: URL { get }

    /// Moves a verified file to its final place, under `fileName` or a free variant ("name (1).ext"); `reserved`
    /// holds the names already taken by this download. Returns the reference stored in the message.
    func publish(staged: URL, fileName: String, reserved: inout Set<String>) throws -> String

    /// True while the file at `reference` still exists (the user may have deleted it).
    func exists(_ reference: String) -> Bool
}

/// Downloads saved in a folder (the app's Documents/NOX folder, visible in the Files app).
public struct DirectoryAttachmentStorage: AttachmentStorage {
    public let directory: URL
    public let workDirectory: URL

    public init(directory: URL, workDirectory: URL) {
        self.directory = directory
        self.workDirectory = workDirectory
    }

    public func publish(staged: URL, fileName: String, reserved: inout Set<String>) throws -> String {
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        let target = Self.availableFile(directory, safeFileName(fileName), reserved: reserved)
        reserved.insert(target.lastPathComponent.lowercased())
        try FileManager.default.moveItem(at: staged, to: target)
        return target.path
    }

    public func exists(_ reference: String) -> Bool {
        var isDirectory: ObjCBool = false
        return FileManager.default.fileExists(atPath: reference, isDirectory: &isDirectory) && !isDirectory.boolValue
    }

    /// `name` if free, otherwise "name (1).ext", "name (2).ext"…
    public static func availableFile(_ directory: URL, _ name: String, reserved: Set<String> = []) -> URL {
        let first = directory.appendingPathComponent(name)
        if !FileManager.default.fileExists(atPath: first.path) && !reserved.contains(name.lowercased()) { return first }
        let (stem, ext) = splitExtension(name)
        var counter = 1
        while true {
            let candidate = directory.appendingPathComponent("\(stem) (\(counter))\(ext)")
            if !FileManager.default.fileExists(atPath: candidate.path) &&
                !reserved.contains(candidate.lastPathComponent.lowercased()) { return candidate }
            counter += 1
        }
    }
}

let maximumFileNameLength = 200

/// The file name without folders or characters that file systems refuse; "file" when nothing is left.
public func safeFileName(_ name: String) -> String {
    let base = name.replacingOccurrences(of: "\\", with: "/").split(separator: "/", omittingEmptySubsequences: false)
        .last.map(String.init) ?? ""
    var cleaned = String(base.filter { ch in
        !(ch.unicodeScalars.first.map { $0.value < 32 } ?? false) && !"<>:\"|?*".contains(ch)
    }).trimmingCharacters(in: .whitespaces)
    while cleaned.hasSuffix(".") { cleaned.removeLast() }
    if cleaned.isEmpty { cleaned = "file" }
    return String(cleaned.prefix(maximumFileNameLength))
}

/// "photo.jpeg" → ("photo", ".jpeg"); a leading dot is part of the name.
public func splitExtension(_ name: String) -> (String, String) {
    guard let dot = name.lastIndex(of: "."), dot != name.startIndex else { return (name, "") }
    return (String(name[..<dot]), String(name[dot...]))
}

/// Makes the JPEG preview of a photo or video, with the tools of the platform.
public protocol ThumbnailMaker: Sendable {
    /// JPEG of at most `ChatThumbnails.maximumSide` pixels on the longest side, or nil.
    func create(_ file: OutgoingFile, mediaKind: String) async -> Data?
}

/// Previews of the photos and videos sent in the chat. The picture is made by the sender's device and travels inside
/// the encrypted message: the server never sees it. The recipient only accepts small JPEG files.
public enum ChatThumbnails {
    public static let maximumSide = 320
    public static let maximumBytes = 24 * 1024

    /// "image" or "video" for the files that get a preview, from the extension.
    public static func mediaKind(of fileName: String) -> String? {
        switch ChatFormat.fileIconKey(fileName) {
        case "image": "image"
        case "video": "video"
        default: nil
        }
    }

    public static func isValid(_ jpeg: Data?) -> Bool {
        guard let jpeg, (4...maximumBytes).contains(jpeg.count) else { return false }
        let b = [UInt8](jpeg.prefix(3))
        return b == [0xFF, 0xD8, 0xFF]
    }
}

/// Byte counter of a send or a download. Workers add bytes; the interface reads `fraction` on its own schedule,
/// so large files show steady progress without flooding the UI with events.
public final class TransferProgress: Sendable {
    public let total: Int64
    private let done = Atomic<Int64>(0)

    public init(totalBytes: Int64) { total = max(0, totalBytes) }

    public var completed: Int64 { min(done.load(ordering: .relaxed), total) }
    public var fraction: Double { total == 0 ? 1 : Double(completed) / Double(total) }
    public var percent: Int { total == 0 ? 100 : Int(completed * 100 / total) }

    public func add(_ bytes: Int64) {
        if bytes > 0 { done.add(bytes, ordering: .relaxed) }
    }

    /// Exact size of a file encrypted in the ZKTF format.
    public static func ciphertextLength(_ plaintextLength: Int64) -> Int64 { Zktf.encryptedLength(plaintextLength) }
}
