import Foundation
import Testing
@testable import NoxCore

@Suite struct JsonTests {
    @Test func roundTripKeepsOrderNumbersAndUnicode() throws {
        let text = #"{"b":1,"a":[true,false,null],"big":9007199254740993,"s":"Ciao 🌙 / \"x\"\n"}"#
        let json = try JSON.parse(text)
        #expect(json.serializedString() == text)
        #expect(json.objectValue?.int64("big") == 9_007_199_254_740_993)
    }

    @Test func escapesLikeKotlinx() throws {
        #expect(JSON.string("a/b\u{01}").serializedString() == #""a/b\u0001""#)
    }

    @Test func readsEscapedSurrogates() throws {
        #expect(try JSON.parse(#""🌙""#).stringValue == "🌙")
    }

    @Test func rejectsMalformed() {
        for bad in ["{", "[1,]", "{\"a\" 1}", "tru", "\"abc", "1 2"] {
            #expect(throws: (any Error).self) { try JSON.parse(bad) }
        }
    }

    @Test func guidForms() {
        let d = "6f1c2b9e-4d0a-4c55-9a51-0b7c2f6f1e3a"
        let id = Guid.parse(d)!
        #expect(Guid.parse("6F1C2B9E4D0A4C559A510B7C2F6F1E3A") == id)
        #expect(Guid.parse("{6F1C2B9E-4D0A-4C55-9A51-0B7C2F6F1E3A}") == id)
        #expect(Guid.d(id) == d)
        #expect(Guid.n(id) == "6f1c2b9e4d0a4c559a510b7c2f6f1e3a")
    }

    @Test func datesLikeDotNetAndAndroid() {
        let date = NoxDate.parse("2026-12-08T15:30:05.123Z")!
        #expect(NoxDate.format(date) == "2026-12-08T15:30:05.123Z")
        #expect(NoxDate.parse("2026-12-08T15:30:05.1234567Z") == date.addingTimeInterval(0))
        #expect(NoxDate.parse("2026-12-08T15:30:05.123") == date)
        #expect(NoxDate.parse("2026-12-08T16:30:05.123+01:00") == date)
        #expect(NoxDate.format(NoxDate.parse("2026-12-08T15:30:05Z")!) == "2026-12-08T15:30:05Z")
        #expect(NoxDate.format(NoxDate.parse("2026-12-08T15:30:05.0000000Z")!) == "2026-12-08T15:30:05Z")
        #expect(NoxDate.parse("2026-12-08T15:30:05.120Z").map(NoxDate.format) == "2026-12-08T15:30:05.120Z")
        #expect(NoxDate.parse("not a date") == nil)
    }

    @Test func textsFormatLikeDotNet() {
        #expect(Texts.format("{0} di {1} {{x}}", ["a", 2]) == "a di 2 {x}")
        #expect(Texts.format("{0:N0}", [5]) == "5")
    }

    @Test func everyTextExistsInBothLanguages() {
        for key in Texts.allKeys { #expect(Texts.hasEnglish(key), "\(key)") }
    }
}
