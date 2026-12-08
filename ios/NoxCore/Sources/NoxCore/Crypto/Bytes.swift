import CryptoKit
import Foundation

/// Small byte helpers shared by the crypto code. Integers are little-endian, as `BitConverter` in .NET.
public enum Bytes {
    public static func random(_ count: Int) -> Data {
        var generator = SystemRandomNumberGenerator()
        var data = Data(count: count)
        for index in 0..<count { data[index] = UInt8.random(in: .min ... .max, using: &generator) }
        return data
    }

    public static func concat(_ parts: Data?...) -> Data { concat(parts) }

    public static func concat(_ parts: [Data?]) -> Data {
        var result = Data(capacity: parts.reduce(0) { $0 + ($1?.count ?? 0) })
        for part in parts { if let part { result.append(part) } }
        return result
    }

    public static func int32LE(_ value: Int32) -> Data { withUnsafeBytes(of: value.littleEndian) { Data($0) } }
    public static func int32LE(_ value: Int) -> Data { int32LE(Int32(truncatingIfNeeded: value)) }
    public static func int64LE(_ value: Int64) -> Data { withUnsafeBytes(of: value.littleEndian) { Data($0) } }

    /// Reads a little-endian Int32 at `offset`, counted from the start of `data` (not from its `startIndex`).
    public static func readInt32LE(_ data: Data, at offset: Int = 0) -> Int32 {
        let base = data.startIndex + offset
        var value: UInt32 = 0
        for index in 0..<4 { value |= UInt32(data[base + index]) << (8 * UInt32(index)) }
        return Int32(bitPattern: value)
    }

    public static func sha256(_ parts: Data...) -> Data {
        var hasher = SHA256()
        for part in parts { hasher.update(data: part) }
        return Data(hasher.finalize())
    }

    /// Constant-time comparison (for equal lengths).
    public static func equal(_ a: Data?, _ b: Data?) -> Bool {
        guard let a, let b, a.count == b.count else { return false }
        var difference: UInt8 = 0
        for (x, y) in zip(a, b) { difference |= x ^ y }
        return difference == 0
    }

    /// Overwrites the bytes with zeros. Best effort: copies made by value semantics are not reached.
    public static func wipe(_ data: inout Data) {
        data.resetBytes(in: data.startIndex..<data.endIndex)
    }

    public static func toHex(_ data: Data, uppercase: Bool = true) -> String {
        let digits = Array((uppercase ? "0123456789ABCDEF" : "0123456789abcdef").utf8)
        var out = [UInt8]()
        out.reserveCapacity(data.count * 2)
        for byte in data {
            out.append(digits[Int(byte >> 4)])
            out.append(digits[Int(byte & 0x0F)])
        }
        return String(decoding: out, as: UTF8.self)
    }

    public static func fromHex(_ hex: String) throws -> Data {
        let chars = Array(hex.utf8)
        guard chars.count % 2 == 0 else { throw NoxError.invalidArgument("Odd hex length") }
        var data = Data(capacity: chars.count / 2)
        var index = 0
        while index < chars.count {
            guard let high = hexValue(chars[index]), let low = hexValue(chars[index + 1]) else {
                throw NoxError.invalidArgument("Invalid hex digit")
            }
            data.append(high << 4 | low)
            index += 2
        }
        return data
    }

    public static func toBase64(_ data: Data) -> String { data.base64EncodedString() }

    /// Standard Base64 with padding, as `Convert.FromBase64String` in .NET (whitespace is ignored).
    public static func fromBase64(_ text: String) throws -> Data {
        guard let data = Data(base64Encoded: text, options: .ignoreUnknownCharacters) else {
            throw NoxError.invalidArgument("Invalid Base64")
        }
        return data
    }

    private static func hexValue(_ char: UInt8) -> UInt8? {
        switch char {
        case 0x30...0x39: char - 0x30
        case 0x41...0x46: char - 0x41 + 10
        case 0x61...0x66: char - 0x61 + 10
        default: nil
        }
    }
}

extension Data {
    /// Lowercase hex, handy in tests and logs of public values only.
    public var hex: String { Bytes.toHex(self, uppercase: false) }

    /// A copy whose indices start at 0 (a slice of `Data` keeps the indices of the original).
    @inlinable public var rebased: Data { Data(self) }
}
