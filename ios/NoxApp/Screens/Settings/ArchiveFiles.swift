import SwiftUI
import UniformTypeIdentifiers

extension UTType {
    /// The encrypted chat archive of NOX (`.noxchat`), the same file as the desktop and Android clients.
    static let noxChat = UTType(exportedAs: "com.gabrielechi.nox.noxchat", conformingTo: .data)
}

/// An exported archive for the system's "Save to Files" sheet: the file is already written and encrypted.
struct ArchiveDocument: FileDocument {
    static let readableContentTypes: [UTType] = [.noxChat]
    let file: URL

    init(file: URL) { self.file = file }

    init(configuration: ReadConfiguration) throws {
        throw CocoaError(.featureUnsupported)
    }

    func fileWrapper(configuration: WriteConfiguration) throws -> FileWrapper {
        try FileWrapper(url: file, options: .immediate)
    }
}

/// Licenses of the software NOX includes.
struct LicensesSheet: View {
    @Environment(\.noxPalette) private var palette

    private static let entries: [(name: String, license: String, resource: String?)] = [
        ("Manrope", "SIL Open Font License 1.1", nil),
        ("JetBrains Mono", "SIL Open Font License 1.1", nil),
        ("Lucide", "ISC License", nil),
        ("swift-sodium / libsodium", "ISC License", nil),
        ("zxcvbn 4.4.2", "MIT License", "zxcvbn-LICENSE"),
    ]

    var body: some View {
        NavigationStack {
            List(Self.entries, id: \.name) { entry in
                VStack(alignment: .leading, spacing: 4) {
                    Text(entry.name).noxText(.titleSmall).foregroundStyle(palette.onSurface)
                    Text(entry.license).noxText(.bodySmall).foregroundStyle(palette.onSurfaceVariant)
                    if let resource = entry.resource,
                       let url = Bundle.main.url(forResource: resource, withExtension: "txt"),
                       let text = try? String(contentsOf: url, encoding: .utf8) {
                        Text(text).font(.caption2.monospaced()).foregroundStyle(palette.onSurfaceFaint).padding(.top, 6)
                    }
                }
                .listRowBackground(palette.surfaceContainer)
            }
            .scrollContentBackground(.hidden)
            .background(palette.surfaceContainerLow)
            .navigationTitle(tr("AndroidLicenses"))
            .navigationBarTitleDisplayMode(.inline)
        }
        .presentationDragIndicator(.visible)
    }
}
