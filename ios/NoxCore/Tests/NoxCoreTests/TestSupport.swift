import Foundation
@testable import NoxCore

enum Vectors {
    static func load(_ name: String) throws -> JSONObject {
        guard let url = Bundle.module.url(forResource: name, withExtension: "json", subdirectory: "vectors") else {
            throw JSONError("Missing vector file \(name)")
        }
        return try JSON.parse(Data(contentsOf: url)).objectValue!
    }
}

extension JSONObject {
    func hex(_ key: String) throws -> Data { try Bytes.fromHex(string(key)!) }
    func str(_ key: String) -> String { string(key)! }
    func obj(_ key: String) -> JSONObject { object(key)! }
}
