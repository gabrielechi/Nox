import Foundation

/// Malformed JSON, or a value of the wrong type where one is required.
public struct JSONError: Error, CustomStringConvertible, Sendable {
    public let description: String
    public init(_ description: String) { self.description = description }
}

/// A JSON value that keeps the order of object members and the exact text of numbers.
///
/// NOX needs both: the vault must write back unknown members as they were, `long` values of .NET can exceed 2^53,
/// and the serialized PQXDH header is authenticated byte by byte. `JSONSerialization`/`Codable` give no control on
/// either, so NOX reads and writes JSON with this type, following System.Text.Json and kotlinx.serialization:
/// no escaping of `/` or non-ASCII characters, compact output.
public enum JSON: Sendable, Equatable {
    case null
    case bool(Bool)
    case number(String)
    case string(String)
    case array([JSON])
    case object(JSONObject)

    public static func int(_ value: Int) -> JSON { .number(String(value)) }
    public static func int64(_ value: Int64) -> JSON { .number(String(value)) }
    public static func data(_ value: Data) -> JSON { .string(Bytes.toBase64(value)) }
    public static func optional(_ value: JSON?) -> JSON { value ?? .null }

    public var isNull: Bool { if case .null = self { true } else { false } }

    public var objectValue: JSONObject? { if case .object(let o) = self { o } else { nil } }
    public var arrayValue: [JSON]? { if case .array(let a) = self { a } else { nil } }
    public var stringValue: String? { if case .string(let s) = self { s } else { nil } }
    public var boolValue: Bool? { if case .bool(let b) = self { b } else { nil } }

    public var int64Value: Int64? {
        guard case .number(let text) = self else { return nil }
        if let value = Int64(text) { return value }
        if let double = Double(text), double.rounded() == double, abs(double) < 9.2e18 { return Int64(double) }
        return nil
    }

    public var intValue: Int? { int64Value.flatMap { Int(exactly: $0) } }
    public var doubleValue: Double? { if case .number(let t) = self { Double(t) } else { nil } }

    // MARK: Parsing

    public static func parse(_ data: Data) throws -> JSON {
        var parser = Parser(bytes: [UInt8](data))
        parser.skipWhitespace()
        let value = try parser.value(depth: 0)
        parser.skipWhitespace()
        guard parser.index == parser.bytes.count else { throw JSONError("Unexpected data after the JSON value.") }
        return value
    }

    public static func parse(_ text: String) throws -> JSON { try parse(Data(text.utf8)) }

    // MARK: Writing

    public func serialized() -> Data {
        var out = [UInt8]()
        write(to: &out)
        return Data(out)
    }

    public func serializedString() -> String { String(decoding: serialized(), as: UTF8.self) }

    private func write(to out: inout [UInt8]) {
        switch self {
        case .null: out.append(contentsOf: Array("null".utf8))
        case .bool(let b): out.append(contentsOf: Array((b ? "true" : "false").utf8))
        case .number(let text): out.append(contentsOf: Array(text.utf8))
        case .string(let s): JSON.writeString(s, to: &out)
        case .array(let items):
            out.append(UInt8(ascii: "["))
            for (index, item) in items.enumerated() {
                if index > 0 { out.append(UInt8(ascii: ",")) }
                item.write(to: &out)
            }
            out.append(UInt8(ascii: "]"))
        case .object(let object):
            out.append(UInt8(ascii: "{"))
            for (index, member) in object.members.enumerated() {
                if index > 0 { out.append(UInt8(ascii: ",")) }
                JSON.writeString(member.key, to: &out)
                out.append(UInt8(ascii: ":"))
                member.value.write(to: &out)
            }
            out.append(UInt8(ascii: "}"))
        }
    }

    private static let hexDigits = Array("0123456789abcdef".utf8)

    private static func writeString(_ s: String, to out: inout [UInt8]) {
        out.append(UInt8(ascii: "\""))
        for byte in s.utf8 {
            switch byte {
            case UInt8(ascii: "\""): out.append(contentsOf: [0x5C, 0x22])
            case UInt8(ascii: "\\"): out.append(contentsOf: [0x5C, 0x5C])
            case 0x0A: out.append(contentsOf: [0x5C, UInt8(ascii: "n")])
            case 0x0D: out.append(contentsOf: [0x5C, UInt8(ascii: "r")])
            case 0x09: out.append(contentsOf: [0x5C, UInt8(ascii: "t")])
            case 0x08: out.append(contentsOf: [0x5C, UInt8(ascii: "b")])
            case 0x0C: out.append(contentsOf: [0x5C, UInt8(ascii: "f")])
            case 0x00..<0x20:
                out.append(contentsOf: Array("\\u00".utf8))
                out.append(hexDigits[Int(byte >> 4)])
                out.append(hexDigits[Int(byte & 0x0F)])
            default: out.append(byte)
            }
        }
        out.append(UInt8(ascii: "\""))
    }

    private struct Parser {
        let bytes: [UInt8]
        var index = 0

        init(bytes: [UInt8]) {
            self.bytes = bytes
            // A UTF-8 byte order mark, as .NET may write one.
            if bytes.starts(with: [0xEF, 0xBB, 0xBF]) { index = 3 }
        }

        mutating func skipWhitespace() {
            while index < bytes.count, [0x20, 0x09, 0x0A, 0x0D].contains(bytes[index]) { index += 1 }
        }

        mutating func value(depth: Int) throws -> JSON {
            guard depth < 256 else { throw JSONError("JSON nested too deeply.") }
            guard index < bytes.count else { throw JSONError("Unexpected end of JSON.") }
            switch bytes[index] {
            case UInt8(ascii: "{"): return try object(depth: depth)
            case UInt8(ascii: "["): return try array(depth: depth)
            case UInt8(ascii: "\""): return .string(try string())
            case UInt8(ascii: "t"): try literal("true"); return .bool(true)
            case UInt8(ascii: "f"): try literal("false"); return .bool(false)
            case UInt8(ascii: "n"): try literal("null"); return .null
            default: return try number()
            }
        }

        mutating func literal(_ word: String) throws {
            let w = Array(word.utf8)
            guard index + w.count <= bytes.count, Array(bytes[index..<index + w.count]) == w else {
                throw JSONError("Invalid JSON literal.")
            }
            index += w.count
        }

        mutating func number() throws -> JSON {
            let start = index
            if index < bytes.count, bytes[index] == UInt8(ascii: "-") { index += 1 }
            var digits = 0
            while index < bytes.count, let byte = Optional(bytes[index]),
                  (0x30...0x39).contains(byte) || [UInt8(ascii: "."), UInt8(ascii: "e"), UInt8(ascii: "E"),
                                                   UInt8(ascii: "+"), UInt8(ascii: "-")].contains(byte) {
                if (0x30...0x39).contains(byte) { digits += 1 }
                index += 1
            }
            guard digits > 0 else { throw JSONError("Invalid JSON value.") }
            let text = String(decoding: bytes[start..<index], as: UTF8.self)
            guard Double(text) != nil else { throw JSONError("Invalid JSON number.") }
            return .number(text)
        }

        mutating func string() throws -> String {
            index += 1 // opening quote
            var out = [UInt8]()
            while true {
                guard index < bytes.count else { throw JSONError("Unterminated JSON string.") }
                let byte = bytes[index]
                index += 1
                switch byte {
                case UInt8(ascii: "\""):
                    return String(decoding: out, as: UTF8.self)
                case UInt8(ascii: "\\"):
                    guard index < bytes.count else { throw JSONError("Unterminated JSON escape.") }
                    let escape = bytes[index]
                    index += 1
                    switch escape {
                    case UInt8(ascii: "\""): out.append(0x22)
                    case UInt8(ascii: "\\"): out.append(0x5C)
                    case UInt8(ascii: "/"): out.append(0x2F)
                    case UInt8(ascii: "b"): out.append(0x08)
                    case UInt8(ascii: "f"): out.append(0x0C)
                    case UInt8(ascii: "n"): out.append(0x0A)
                    case UInt8(ascii: "r"): out.append(0x0D)
                    case UInt8(ascii: "t"): out.append(0x09)
                    case UInt8(ascii: "u"):
                        var scalar = try hex4()
                        if (0xD800..<0xDC00).contains(scalar) {
                            // Surrogate pair, as .NET writes characters outside the BMP when it escapes them.
                            guard index + 1 < bytes.count, bytes[index] == UInt8(ascii: "\\"),
                                  bytes[index + 1] == UInt8(ascii: "u") else { throw JSONError("Invalid surrogate.") }
                            index += 2
                            let low = try hex4()
                            guard (0xDC00..<0xE000).contains(low) else { throw JSONError("Invalid surrogate.") }
                            scalar = 0x10000 + ((scalar - 0xD800) << 10) + (low - 0xDC00)
                        }
                        guard let unicode = Unicode.Scalar(scalar) else { throw JSONError("Invalid escape.") }
                        out.append(contentsOf: Array(String(Character(unicode)).utf8))
                    default: throw JSONError("Invalid JSON escape.")
                    }
                case 0x00..<0x20:
                    throw JSONError("Control character in JSON string.")
                default:
                    out.append(byte)
                }
            }
        }

        mutating func hex4() throws -> UInt32 {
            guard index + 4 <= bytes.count else { throw JSONError("Invalid escape.") }
            var value: UInt32 = 0
            for _ in 0..<4 {
                let c = bytes[index]
                index += 1
                let digit: UInt32
                switch c {
                case 0x30...0x39: digit = UInt32(c - 0x30)
                case 0x41...0x46: digit = UInt32(c - 0x41 + 10)
                case 0x61...0x66: digit = UInt32(c - 0x61 + 10)
                default: throw JSONError("Invalid escape.")
                }
                value = value << 4 | digit
            }
            return value
        }

        mutating func array(depth: Int) throws -> JSON {
            index += 1
            var items = [JSON]()
            skipWhitespace()
            if index < bytes.count, bytes[index] == UInt8(ascii: "]") { index += 1; return .array(items) }
            while true {
                skipWhitespace()
                items.append(try value(depth: depth + 1))
                skipWhitespace()
                guard index < bytes.count else { throw JSONError("Unterminated JSON array.") }
                if bytes[index] == UInt8(ascii: ",") { index += 1; continue }
                if bytes[index] == UInt8(ascii: "]") { index += 1; return .array(items) }
                throw JSONError("Invalid JSON array.")
            }
        }

        mutating func object(depth: Int) throws -> JSON {
            index += 1
            var object = JSONObject()
            skipWhitespace()
            if index < bytes.count, bytes[index] == UInt8(ascii: "}") { index += 1; return .object(object) }
            while true {
                skipWhitespace()
                guard index < bytes.count, bytes[index] == UInt8(ascii: "\"") else {
                    throw JSONError("Invalid JSON object key.")
                }
                let key = try string()
                skipWhitespace()
                guard index < bytes.count, bytes[index] == UInt8(ascii: ":") else { throw JSONError("Missing ':'.") }
                index += 1
                skipWhitespace()
                object[key] = try value(depth: depth + 1)
                skipWhitespace()
                guard index < bytes.count else { throw JSONError("Unterminated JSON object.") }
                if bytes[index] == UInt8(ascii: ",") { index += 1; continue }
                if bytes[index] == UInt8(ascii: "}") { index += 1; return .object(object) }
                throw JSONError("Invalid JSON object.")
            }
        }
    }
}

/// JSON object with members in insertion order. Lookup is case-insensitive as a fallback, like System.Text.Json
/// with `PropertyNameCaseInsensitive` (the web defaults of ASP.NET Core).
public struct JSONObject: Sendable, Equatable {
    public private(set) var members: [(key: String, value: JSON)] = []

    public init() {}

    public init(_ members: [(String, JSON?)]) {
        for (key, value) in members { if let value { self[key] = value } }
    }

    public static func == (a: JSONObject, b: JSONObject) -> Bool {
        a.members.count == b.members.count && zip(a.members, b.members).allSatisfy { $0.key == $1.key && $0.value == $1.value }
    }

    public var keys: [String] { members.map(\.key) }

    public subscript(key: String) -> JSON? {
        get {
            if let exact = members.first(where: { $0.key == key }) { return exact.value }
            return members.first(where: { $0.key.caseInsensitiveCompare(key) == .orderedSame })?.value
        }
        set {
            if let index = members.firstIndex(where: { $0.key == key }) {
                if let newValue { members[index].value = newValue } else { members.remove(at: index) }
            } else if let newValue {
                members.append((key, newValue))
            }
        }
    }

    // MARK: Lenient readers: a missing or null member, or one of another type, gives the default (as
    // `coerceInputValues` on Android and the defaults of the .NET DTOs).

    public func string(_ key: String) -> String? { self[key]?.stringValue }
    public func string(_ key: String, default value: String) -> String { string(key) ?? value }
    public func int(_ key: String) -> Int? { self[key]?.intValue }
    public func int(_ key: String, default value: Int) -> Int { int(key) ?? value }
    public func int64(_ key: String) -> Int64? { self[key]?.int64Value }
    public func bool(_ key: String, default value: Bool = false) -> Bool { self[key]?.boolValue ?? value }
    public func object(_ key: String) -> JSONObject? { self[key]?.objectValue }
    public func array(_ key: String) -> [JSON] { self[key]?.arrayValue ?? [] }

    /// Base64 member; a malformed value is an error (a corrupted key must never pass as an empty one).
    public func data(_ key: String) throws -> Data? {
        guard let text = string(key) else { return nil }
        guard let data = Data(base64Encoded: text, options: .ignoreUnknownCharacters) else {
            throw JSONError("Invalid Base64 in \(key).")
        }
        return data
    }

    public func data(_ key: String, default value: Data) throws -> Data { try data(key) ?? value }

    public func uuid(_ key: String) -> UUID? { string(key).flatMap(Guid.parse) }

    public func date(_ key: String) -> Date? { string(key).flatMap(NoxDate.parse) }
}

extension JSON {
    /// The same value with null members removed from every object (kotlinx `explicitNulls = false`).
    public func droppingNulls() -> JSON {
        switch self {
        case .object(let object):
            var result = JSONObject()
            for (key, value) in object.members where !value.isNull { result[key] = value.droppingNulls() }
            return .object(result)
        case .array(let items): return .array(items.map { $0.droppingNulls() })
        default: return self
        }
    }
}
