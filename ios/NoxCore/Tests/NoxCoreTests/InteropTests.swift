#if os(macOS)
import CryptoKit
import Foundation
import Testing
@testable import NoxCore

/// Settings of the interop runs: `NOX_SERVER=http://127.0.0.1:5080` (android/interop/start-server.sh) and, for the
/// desktop client, `NOX_DESKTOP_PEER="dotnet /path/DesktopPeer.dll"`. Without them these tests are skipped.
enum Interop {
    static let server = ProcessInfo.processInfo.environment["NOX_SERVER"] ?? ""
    static let desktopPeer = ProcessInfo.processInfo.environment["NOX_DESKTOP_PEER"] ?? ""
    static var hasServer: Bool { !server.isEmpty }
    static var hasDesktop: Bool { hasServer && !desktopPeer.isEmpty }
    static let password = "Interop-Pass-42!"

    static func sha256(_ url: URL) throws -> String {
        SHA256.hash(data: try Data(contentsOf: url)).map { String(format: "%02X", $0) }.joined()
    }
}

/// The iOS protocol layer against the real NOX server (ASP.NET Core of src/Server), not the fake one. Every run uses
/// new usernames, so the same server can be used again.
@Suite(.enabled(if: Interop.hasServer, "NOX_SERVER not set: interop with the real server skipped"), .serialized)
final class RealServerInteropTests {
    let run = Bytes.random(4).hex
    let root: URL
    var clients: [TestClient] = []

    init() throws { root = try temporaryDirectory() }

    deinit {
        clients.forEach { $0.close() }
        try? FileManager.default.removeItem(at: root)
    }

    func join(_ role: String) async throws -> TestClient {
        let client = try TestClient("ios-\(role)-\(run)", serverUrl: Interop.server, root: root, password: Interop.password)
        clients.append(client)
        try await client.register()
        try await client.signIn()
        return client
    }

    @Test func messagesTravelBothWaysThroughTheRealServer() async throws {
        let alice = try await join("alice")
        let bob = try await join("bob")
        #expect(try await alice.startVerifiedChat(bob.name).verified)

        let text = "Ciao dall'iPhone 👋 — “ML-KEM-768” \\ e\nuna nuova riga"
        #expect(try await alice.chat.sendText(bob.name, text).status == .sent)
        #expect(try await bob.chat.receivePending() == 1)
        #expect(bob.chat.store.messages(alice.name).map(\.text) == [text])

        try await bob.chat.acceptUnverifiedIdentity(alice.name)
        #expect(try await bob.chat.sendText(alice.name, "Ricevuto").status == .sent)
        #expect(try await alice.chat.receivePending() == 1)
        #expect(alice.chat.store.messages(bob.name).last?.text == "Ricevuto")
        #expect(try await bob.chat.receivePending() == 0, "nothing is delivered twice")
    }

    @Test func attachmentsAreUploadedDownloadedAndVerified() async throws {
        let alice = try await join("alice")
        let bob = try await join("bob")
        try await alice.startVerifiedChat(bob.name)
        let photo = root.appendingPathComponent("foto.jpg")
        let photoBytes = Bytes.random(3 * 1024 * 1024 + 777)
        try photoBytes.write(to: photo)
        let note = root.appendingPathComponent("nota.txt")
        try Data("seconda".utf8).write(to: note)
        #expect(try await alice.chat.sendFiles(bob.name, [OutgoingFile(url: photo), OutgoingFile(url: note)]).status == .sent)

        #expect(try await bob.chat.receivePending() == 1)
        let message = try #require(bob.chat.store.messages(alice.name).first)
        #expect(message.kind == .file)
        let saved = try await bob.chat.downloadAttachment(message.localId)
        #expect(try Data(contentsOf: URL(fileURLWithPath: saved[0])) == photoBytes)
        #expect(try String(contentsOf: URL(fileURLWithPath: saved[1]), encoding: .utf8) == "seconda")
    }

    @Test func theHubSignalsANewMessage() async throws {
        let alice = try await join("alice")
        let bob = try await join("bob")
        let realtime = RealtimeClient(api: bob.api)
        defer { realtime.stop() }
        let signals = realtime.signals.events()
        let states = realtime.connected.values()
        realtime.start()
        #expect(await first(states, within: .seconds(20), where: { $0 }) == true)

        try await alice.startVerifiedChat(bob.name)
        _ = try await alice.chat.sendText(bob.name, "in tempo reale")
        let signal = await first(signals, within: .seconds(20), where: {
            if case .messageReceived = $0 { true } else { false }
        })
        #expect(signal != nil)
        #expect(try await bob.chat.receivePending() == 1)
    }
}

/// iOS and the desktop client (Windows/macOS share src/Client.Core) chatting through the real NOX server: the desktop
/// side is android/interop/DesktopPeer, a command line around Client.Core.
@Suite(.enabled(if: Interop.hasDesktop, "NOX_SERVER / NOX_DESKTOP_PEER not set: desktop interop skipped"), .serialized)
final class DesktopInteropTests {
    let run = Bytes.random(4).hex
    let root: URL
    var clients: [TestClient] = []

    init() throws { root = try temporaryDirectory() }

    deinit {
        clients.forEach { $0.close() }
        try? FileManager.default.removeItem(at: root)
    }

    /// The desktop user: each call is one run of DesktopPeer, which prints one JSON line.
    struct Desktop {
        let name: String
        let directory: URL

        init(_ role: String, run: String, root: URL) throws {
            name = "desktop-\(role)-\(run)"
            directory = root.appendingPathComponent(name, isDirectory: true)
            try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        }

        func call(_ command: String, _ arguments: String...) throws -> JSONObject {
            let parts = Interop.desktopPeer.split(separator: " ").map(String.init)
            let process = Process()
            process.executableURL = URL(fileURLWithPath: "/usr/bin/env")
            process.arguments = parts + [command, Interop.server, name, directory.path] + arguments
            let output = Pipe()
            process.standardOutput = output
            try process.run()
            let data = output.fileHandleForReading.readDataToEndOfFile()
            process.waitUntilExit()
            let text = String(decoding: data, as: UTF8.self)
            guard process.terminationStatus == 0 else {
                throw NoxError.invalidState("DesktopPeer \(command) failed: \(text)")
            }
            let last = text.split(whereSeparator: \.isNewline).last.map(String.init) ?? ""
            guard let json = try JSON.parse(last).objectValue else {
                throw NoxError.invalidState("DesktopPeer \(command) printed no JSON: \(text)")
            }
            return json
        }
    }

    func phone(_ role: String) async throws -> TestClient {
        let client = try TestClient("ios-\(role)-\(run)", serverUrl: Interop.server, root: root, password: Interop.password)
        clients.append(client)
        try await client.register()
        try await client.signIn()
        return client
    }

    /// Command line arguments go through the platform encoding: text travels as Base64 of its UTF-8 bytes.
    func b64(_ text: String) -> String { "b64:" + Data(text.utf8).base64EncodedString() }

    @Test func phoneWritesFirstAndTheDesktopAnswers() async throws {
        let desktop = try Desktop("pc", run: run, root: root)
        let desktopFingerprint = try desktop.call("register").string("fingerprint")
        let phone = try await phone("phone")

        // The same fingerprint on both platforms: this is what two people compare aloud.
        let check = try await phone.chat.checkRecipient(desktop.name)
        #expect(check.fingerprint == desktopFingerprint)
        _ = try await phone.chat.startChat(check)

        let text = "Ciao dall'iPhone 👋 — “virgolette” \\ e\nuna seconda riga"
        #expect(try await phone.chat.sendText(desktop.name, text).status == .sent)

        let inbox = try desktop.call("receive", phone.name)
        #expect(inbox.int("received") == 1)
        #expect(inbox.bool("awaitsVerification"), "a first contact waits for the fingerprint check")
        #expect(inbox.array("messages").compactMap { $0.objectValue?.string("text") } == [text])

        _ = try desktop.call("accept", phone.name)
        #expect(try desktop.call("send-text", phone.name, b64("Risposta dal PC ✓")).string("status") == "Sent")
        #expect(try await phone.chat.receivePending() == 1)
        #expect(phone.chat.store.messages(desktop.name).last?.text == "Risposta dal PC ✓")
    }

    @Test func desktopWritesFirstAndThePhoneAnswers() async throws {
        let desktop = try Desktop("pc", run: run, root: root)
        _ = try desktop.call("register")
        let phone = try await phone("phone")

        let phoneFingerprint = try desktop.call("trust", phone.name).string("fingerprint")
        _ = try desktop.call("send-text", phone.name, b64("Prima il PC 🖥️"))

        #expect(try await phone.chat.receivePending() == 1)
        #expect(phone.chat.store.messages(desktop.name).map(\.text) == ["Prima il PC 🖥️"])
        #expect(phone.chat.store.find(desktop.name)?.awaitsVerification == true)
        guard case .firstContact = try await phone.chat.verification(desktop.name) else {
            Issue.record("Expected a first contact")
            return
        }
        try await phone.chat.acceptUnverifiedIdentity(desktop.name)
        #expect(try await phone.chat.sendText(desktop.name, "Ricevuto dall'iPhone").status == .sent)

        let inbox = try desktop.call("receive", phone.name)
        #expect(inbox.array("messages").last?.objectValue?.string("text") == "Ricevuto dall'iPhone")
        // The desktop's fingerprint of the phone is the one the phone shows in its own settings.
        #expect(try IdentityKeys.fingerprint(username: phone.name, vault: phone.vault.vault) == phoneFingerprint)
    }

    @Test func attachmentsTravelBetweenPhoneAndDesktop() async throws {
        let desktop = try Desktop("pc", run: run, root: root)
        _ = try desktop.call("register")
        let phone = try await phone("phone")
        _ = try await phone.chat.startChat(try await phone.chat.checkRecipient(desktop.name))

        // Phone → desktop: two files in one message.
        let photo = root.appendingPathComponent("foto vacanze.jpg")
        try Bytes.random(2 * 1024 * 1024 + 4321).write(to: photo)
        let note = root.appendingPathComponent("nota.txt")
        try Data("seconda".utf8).write(to: note)
        #expect(try await phone.chat.sendFiles(desktop.name, [OutgoingFile(url: photo), OutgoingFile(url: note)]).status == .sent)
        let message = try #require(try desktop.call("receive", phone.name).array("messages").first?.objectValue)
        #expect(message.string("kind") == "File")
        #expect(message.string("fileName") == "foto vacanze.jpg")
        #expect(message.int("fileCount") == 2)
        let output = root.appendingPathComponent("pc-downloads", isDirectory: true)
        try FileManager.default.createDirectory(at: output, withIntermediateDirectories: true)
        let saved = try desktop.call("download", message.string("localId") ?? "", output.path).array("files")
        #expect(saved.compactMap { $0.objectValue?.string("sha256") } == [try Interop.sha256(photo), try Interop.sha256(note)])

        // Desktop → phone.
        _ = try desktop.call("accept", phone.name)
        let report = root.appendingPathComponent("report.pdf")
        try Bytes.random(700_000).write(to: report)
        _ = try desktop.call("send-file", phone.name, report.path)
        #expect(try await phone.chat.receivePending() == 1)
        let incoming = try #require(phone.chat.store.messages(desktop.name).last)
        #expect(incoming.kind == .file)
        let files = try await phone.chat.downloadAttachment(incoming.localId)
        #expect(files.count == 1)
        #expect(try Interop.sha256(URL(fileURLWithPath: files[0])) == (try Interop.sha256(report)))
    }
}
#endif
