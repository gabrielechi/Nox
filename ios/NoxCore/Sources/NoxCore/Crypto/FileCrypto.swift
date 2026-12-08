import Foundation

/// Keys of one file of a transfer, derived from the root key of the exchange.
public struct FileKeys: Sendable {
    public let contentKey: Data
    public let metadataKey: Data

    /// HKDF(root, "ZKT-FILE-CONTENT-KEY-V1:{id N}:{index}") and the same with "ZKT-FILE-METADATA-KEY-V1".
    /// The id is the Guid in .NET "N" form (lowercase, no dashes): `UUID.uuidString` would give other keys.
    public static func derive(rootKey: Data, transferId: UUID, fileIndex: Int) throws -> FileKeys {
        try require(rootKey.count == 32, "Root key must be 32 bytes.")
        try require(fileIndex >= 0, "File index must be non-negative.")
        let id = Guid.n(transferId)
        return FileKeys(contentKey: Hkdf.derive(rootKey, info: "ZKT-FILE-CONTENT-KEY-V1:\(id):\(fileIndex)"),
                        metadataKey: Hkdf.derive(rootKey, info: "ZKT-FILE-METADATA-KEY-V1:\(id):\(fileIndex)"))
    }
}

/// Metadata of a transferred file, encrypted apart from the content (JSON, camelCase).
public struct FileMetadata: Sendable, Equatable {
    public var originalFileName: String
    public var plaintextLength: Int64
    public var contentType: String?
    public var lastModifiedUtc: Date?

    public init(originalFileName: String, plaintextLength: Int64, contentType: String? = nil,
                lastModifiedUtc: Date? = nil) {
        self.originalFileName = originalFileName
        self.plaintextLength = plaintextLength
        self.contentType = contentType
        self.lastModifiedUtc = lastModifiedUtc
    }

    public var json: JSON {
        .object(JSONObject([
            ("originalFileName", .string(originalFileName)),
            ("plaintextLength", .int64(plaintextLength)),
            ("contentType", .optional(contentType.map(JSON.string))),
            ("lastModifiedUtc", .optional(lastModifiedUtc.map(JSON.date))),
        ]))
    }

    public func protect(metadataKey: Data) throws -> Data {
        try validate()
        try require(metadataKey.count == 32, "Metadata key must be 32 bytes.")
        return try AesGcm.encrypt(json.serialized(), key: metadataKey)
    }

    public static func unprotect(_ blob: Data, metadataKey: Data) throws -> FileMetadata {
        try require(metadataKey.count == 32, "Metadata key must be 32 bytes.")
        let plaintext = try AesGcm.decrypt(blob, key: metadataKey)
        guard let object = try? JSON.parse(plaintext).objectValue,
              let name = object.string("originalFileName"), let length = object.int64("plaintextLength") else {
            throw CryptoFailure("Invalid file metadata.")
        }
        let metadata = FileMetadata(originalFileName: name, plaintextLength: length,
                                    contentType: object.string("contentType"),
                                    lastModifiedUtc: object.date("lastModifiedUtc"))
        do { try metadata.validate() } catch { throw CryptoFailure("Invalid file metadata.") }
        return metadata
    }

    private func validate() throws {
        try require(!originalFileName.trimmingCharacters(in: .whitespaces).isEmpty, "Original file name is required.")
        try require(plaintextLength >= 0, "Plaintext length must be non-negative.")
    }
}

/// The ZKTF container of file content: a sequence of chunks, each
/// `"ZKTF" ‖ int32LE(1) ‖ int32LE(index) ‖ int32LE(length) ‖ AES-GCM(chunk ≤ 1 MiB)`, no associated data.
/// Same content key for every chunk, each with its own random nonce; indices are consecutive from 0.
/// Streams between file handles one chunk at a time: a file is never held whole in memory.
public enum Zktf {
    public static let chunkSize = 1024 * 1024
    public static let version: Int32 = 1
    static let magic = Data("ZKTF".utf8)
    static let headerLength = 16

    /// Size of the container for a plaintext of `plaintextLength` bytes.
    public static func encryptedLength(_ plaintextLength: Int64) -> Int64 {
        let chunks = (plaintextLength + Int64(chunkSize) - 1) / Int64(chunkSize)
        return plaintextLength + chunks * Int64(headerLength + AesGcm.overhead)
    }

    /// Encrypts `input` to `output`; `onProgress` receives the plaintext bytes done so far. Returns the length.
    @discardableResult
    public static func encrypt(from input: FileHandle, to output: FileHandle, contentKey: Data,
                               onProgress: (Int64) -> Void = { _ in }) throws -> Int64 {
        try require(contentKey.count == 32, "File key must be 32 bytes.")
        var index: Int32 = 0
        var total: Int64 = 0
        while true {
            try Task.checkCancellation()
            let chunk = try readFully(input, count: chunkSize)
            if chunk.isEmpty { break }
            let sealed = try AesGcm.encrypt(chunk, key: contentKey)
            try output.write(contentsOf: Bytes.concat(magic, Bytes.int32LE(version), Bytes.int32LE(index),
                                                      Bytes.int32LE(Int32(sealed.count)), sealed))
            index += 1
            total += Int64(chunk.count)
            onProgress(total)
            if chunk.count < chunkSize { break }
        }
        return total
    }

    /// Decrypts a container; fails with `CryptoFailure` on any alteration. Returns the plaintext length.
    @discardableResult
    public static func decrypt(from input: FileHandle, to output: FileHandle, contentKey: Data,
                               onProgress: (Int64) -> Void = { _ in }) throws -> Int64 {
        try require(contentKey.count == 32, "File key must be 32 bytes.")
        var expected: Int32 = 0
        var total: Int64 = 0
        while true {
            try Task.checkCancellation()
            let header = try readFully(input, count: headerLength)
            if header.isEmpty { break }
            guard header.count == headerLength else { throw CryptoFailure("Incomplete encrypted file chunk header.") }
            guard header.prefix(4) == magic else { throw CryptoFailure("Invalid encrypted file magic.") }
            guard Bytes.readInt32LE(header, at: 4) == version else { throw CryptoFailure("Unsupported encrypted file version.") }
            guard Bytes.readInt32LE(header, at: 8) == expected else { throw CryptoFailure("Unexpected encrypted file chunk index.") }
            let length = Int(Bytes.readInt32LE(header, at: 12))
            guard length > AesGcm.overhead, length <= chunkSize + AesGcm.overhead else {
                throw CryptoFailure("Invalid encrypted chunk length.")
            }
            let chunk = try readFully(input, count: length)
            guard chunk.count == length else { throw CryptoFailure("Incomplete encrypted chunk.") }
            let plain = try AesGcm.decrypt(chunk, key: contentKey)
            try output.write(contentsOf: plain)
            total += Int64(plain.count)
            expected += 1
            onProgress(total)
        }
        return total
    }

    /// In-memory variants, for small data and tests.
    public static func encrypt(_ data: Data, contentKey: Data) throws -> Data {
        var out = Data()
        var index: Int32 = 0
        var offset = 0
        let d = data.rebased
        while offset < d.count {
            let end = min(offset + chunkSize, d.count)
            let sealed = try AesGcm.encrypt(d[offset..<end], key: contentKey)
            out.append(Bytes.concat(magic, Bytes.int32LE(version), Bytes.int32LE(index), Bytes.int32LE(Int32(sealed.count)), sealed))
            index += 1
            offset = end
        }
        return out
    }

    public static func decrypt(_ container: Data, contentKey: Data) throws -> Data {
        let d = container.rebased
        var out = Data()
        var offset = 0
        var expected: Int32 = 0
        while offset < d.count {
            guard offset + headerLength <= d.count else { throw CryptoFailure("Incomplete encrypted file chunk header.") }
            let header = d[offset..<(offset + headerLength)].rebased
            guard header.prefix(4) == magic else { throw CryptoFailure("Invalid encrypted file magic.") }
            guard Bytes.readInt32LE(header, at: 4) == version else { throw CryptoFailure("Unsupported encrypted file version.") }
            guard Bytes.readInt32LE(header, at: 8) == expected else { throw CryptoFailure("Unexpected encrypted file chunk index.") }
            let length = Int(Bytes.readInt32LE(header, at: 12))
            guard length > AesGcm.overhead, length <= chunkSize + AesGcm.overhead else {
                throw CryptoFailure("Invalid encrypted chunk length.")
            }
            offset += headerLength
            guard offset + length <= d.count else { throw CryptoFailure("Incomplete encrypted chunk.") }
            out.append(try AesGcm.decrypt(d[offset..<(offset + length)], key: contentKey))
            offset += length
            expected += 1
        }
        return out
    }

    private static func readFully(_ handle: FileHandle, count: Int) throws -> Data {
        var data = Data()
        while data.count < count {
            guard let part = try handle.read(upToCount: count - data.count), !part.isEmpty else { break }
            data.append(part)
        }
        return data
    }
}
