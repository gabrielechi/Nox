import NoxCore
import PhotosUI
import QuickLook
import SwiftUI
import UniformTypeIdentifiers

/// The conversation with its data: archive, sending, downloads, pickers, verification.
struct ConversationRoute: View {
    let sessions: SessionManager
    @State private var model: ConversationModel
    @State private var verifyOpen = false
    @State private var confirm: Confirm?
    @State private var photosOpen = false
    @State private var photos: [PhotosPickerItem] = []
    @State private var filesOpen = false
    @State private var preview: URL?
    @Environment(\.dismiss) private var dismiss
    @Environment(\.scenePhase) private var scenePhase

    private enum Confirm: Identifiable { case clear, delete; var id: Self { self } }
    static let maximumFiles = 20

    init(sessions: SessionManager, session: ActiveSession, username: String, drafts: Drafts) {
        self.sessions = sessions
        _model = State(initialValue: ConversationModel(session: session, username: username, drafts: drafts))
    }

    var body: some View {
        let notify: @MainActor (String) -> Void = { [sessions] in sessions.show($0) }
        ConversationScreen(
            state: model.state,
            actions: ConversationActions(
                verify: {
                    model.verify.reset()
                    model.verify.load(model.username)
                    verifyOpen = true
                },
                ignoreIdentity: { model.ignoreIdentity() },
                send: { _ in model.send(notify: notify) },
                pickMedia: { photosOpen = true },
                pickFiles: { filesOpen = true },
                removeStaged: { model.removeStaged($0.id) },
                clear: { confirm = .clear },
                delete: { confirm = .delete },
                bubbles: BubbleActions(
                    retry: { model.retry($0.message.localId, notify: notify) },
                    download: { model.download($0.message.localId, notify: notify) },
                    open: { open($0, notify: notify) },
                    copy: { bubble in
                        UIPasteboard.general.string = bubble.message.text ?? ""
                        notify(tr("AndroidCopied"))
                    },
                    delete: { model.deleteMessage($0.message.localId) })),
            text: Binding(get: { model.text }, set: { model.text = $0 }))
        .task { model.start() }
        .onDisappear { model.stop() }
        .onAppear { sessions.visibleConversation = model.username }
        .onDisappear { if sessions.visibleConversation == model.username { sessions.visibleConversation = nil } }
        .sheet(isPresented: $verifyOpen, onDismiss: { model.verify.reset() }) {
            VerifySheet(state: model.verify.state,
                        codeChanged: { model.verify.codeChanged($0) { _ in verifyOpen = false } },
                        ignore: { model.verify.ignore { verifyOpen = false } })
        }
        .photosPicker(isPresented: $photosOpen, selection: $photos, maxSelectionCount: Self.maximumFiles,
                      matching: .any(of: [.images, .videos]), preferredItemEncoding: .current)
        .onChange(of: photos) { _, items in
            guard !items.isEmpty else { return }
            photos = []
            Task { await stagePhotos(items, notify: notify) }
        }
        .fileImporter(isPresented: $filesOpen, allowedContentTypes: [.item], allowsMultipleSelection: true) { result in
            switch result {
            case .success(let urls): stageFiles(urls, notify: notify)
            case .failure(let error): notify(userFacingError(error))
            }
        }
        .quickLookPreview($preview)
        .alert(confirm == .clear ? tr("ChatClear") : tr("ChatDelete"), isPresented: Binding(
            get: { confirm != nil }, set: { if !$0 { confirm = nil } }), presenting: confirm) { what in
            Button(what == .clear ? tr("ChatClear") : tr("ChatDelete"), role: .destructive) {
                if what == .clear { model.clear() } else { model.delete(); dismiss() }
            }
            Button(tr("Cancel"), role: .cancel) {}
        } message: { what in
            Text(what == .clear ? tr("ChatClearConfirm", model.state.title) : tr("ChatDeleteConfirm", model.state.title))
        }
    }

    private func open(_ bubble: ChatItem.Bubble, notify: @escaping @MainActor (String) -> Void) {
        let message = bubble.message
        guard let attachment = message.attachment else { return }
        if let path = attachment.localPath, FileManager.default.fileExists(atPath: path) {
            preview = URL(fileURLWithPath: path)
        } else if message.direction == .incoming && message.status == .received {
            model.download(message.localId, notify: notify)
        } else if message.status == .expired {
            notify(tr("ChatFileExpired"))
        }
    }

    /// Copies the chosen documents into the app's temporary folder (the picker's access ends with the callback).
    private func stageFiles(_ urls: [URL], notify: @MainActor (String) -> Void) {
        var staged: [DraftFile] = []
        for url in urls.prefix(Self.maximumFiles) {
            let scoped = url.startAccessingSecurityScopedResource()
            defer { if scoped { url.stopAccessingSecurityScopedResource() } }
            do { staged.append(try DraftFiles.copy(url, name: url.lastPathComponent)) } catch { notify(userFacingError(error)) }
        }
        model.stage(staged)
    }

    private func stagePhotos(_ items: [PhotosPickerItem], notify: @MainActor (String) -> Void) async {
        var staged: [DraftFile] = []
        for item in items {
            do {
                guard let picked = try await item.loadTransferable(type: PickedMedia.self) else { continue }
                staged.append(picked.file)
            } catch {
                notify(userFacingError(error))
            }
        }
        model.stage(staged)
    }
}

/// Files of the composer, in Caches/outgoing until they are sent.
enum DraftFiles {
    static var directory: URL { URL.cachesDirectory.appending(path: "outgoing", directoryHint: .isDirectory) }

    static func copy(_ source: URL, name: String) throws -> DraftFile {
        let id = UUID().uuidString
        let folder = directory.appending(path: id, directoryHint: .isDirectory)
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        let target = folder.appending(path: safeName(name))
        try FileManager.default.copyItem(at: source, to: target)
        let length = (try? target.resourceValues(forKeys: [.fileSizeKey]).fileSize).map(Int64.init) ?? 0
        return DraftFile(id: id, name: target.lastPathComponent, url: target, length: length)
    }

    static func safeName(_ name: String) -> String {
        let clean = name.replacingOccurrences(of: "/", with: "_").replacingOccurrences(of: ":", with: "_")
        return clean.isEmpty ? "file" : clean
    }
}

/// A photo or video from the library, received as a file (original format, with its name when the system gives one).
struct PickedMedia: Transferable, Sendable {
    let file: DraftFile

    static var transferRepresentation: some TransferRepresentation {
        FileRepresentation(importedContentType: .item) { received in
            PickedMedia(file: try DraftFiles.copy(received.file, name: received.file.lastPathComponent))
        }
    }
}
