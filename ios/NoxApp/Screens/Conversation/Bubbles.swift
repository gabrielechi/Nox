import NoxCore
import SwiftUI
import UIKit

/// What a bubble can ask (the screen decides how).
struct BubbleActions {
    var retry: (ChatItem.Bubble) -> Void = { _ in }
    var download: (ChatItem.Bubble) -> Void = { _ in }
    var open: (ChatItem.Bubble) -> Void = { _ in }
    var copy: (ChatItem.Bubble) -> Void = { _ in }
    var delete: (ChatItem.Bubble) -> Void = { _ in }
}

/// A message: gradient bubble on the right for the user, surface bubble on the left for the other person.
struct MessageBubble: View {
    let item: ChatItem.Bubble
    var progress: Double?
    var actions = BubbleActions()
    @Environment(\.noxPalette) private var palette

    var body: some View {
        let outgoing = item.outgoing
        let message = item.message
        let shape = outgoing ? BubbleShapes.outgoing(first: item.first, last: item.last)
            : BubbleShapes.incoming(first: item.first, last: item.last)
        let content = outgoing ? palette.onOutgoing : palette.onIncoming
        let meta = outgoing ? palette.outgoingMeta : palette.onSurfaceFaint
        VStack(alignment: outgoing ? .trailing : .leading, spacing: 6) {
            Group {
                if message.kind == .file {
                    AttachmentContent(item: item, progress: progress, content: content, meta: meta, actions: actions)
                } else {
                    TextContent(text: message.text ?? "", item: item, content: content, meta: meta)
                }
            }
            .background {
                if outgoing {
                    shape.fill(LinearGradient(colors: [palette.outgoingStart, palette.outgoingEnd],
                                              startPoint: .topLeading, endPoint: .bottomTrailing))
                } else {
                    shape.fill(palette.incoming).overlay(shape.strokeBorder(palette.incomingBorder, lineWidth: 1))
                }
            }
            .clipShape(shape)
            .contentShape(.contextMenuPreview, shape)
            .onTapGesture { if message.kind == .file { actions.open(item) } }
            .contextMenu {
                if message.kind == .text {
                    Button(tr("AndroidCopyText"), systemImage: "doc.on.doc") { actions.copy(item) }
                }
                Button(tr("AndroidDeleteMessage"), systemImage: "trash", role: .destructive) { actions.delete(item) }
            }
            if message.status == .failed {
                HStack(spacing: 6) {
                    NoxIcon.alert.view(14).foregroundStyle(palette.error)
                    Text(failure(message)).noxText(.labelMedium).foregroundStyle(palette.error)
                    Button { actions.retry(item) } label: { Chip(text: tr("ChatRetry"), icon: .retry, color: palette.error) }
                        .buttonStyle(PressScaleStyle())
                }
                .padding(.trailing, 2)
                .transition(.opacity.combined(with: .move(edge: .top)))
            }
        }
        .frame(maxWidth: .infinity, alignment: outgoing ? .trailing : .leading)
        .padding(.leading, outgoing ? 56 : 12)
        .padding(.trailing, outgoing ? 12 : 56)
        .padding(.top, item.first ? 6 : 2)
        .animation(NoxMotion.smooth, value: message.status)
    }

    private func failure(_ message: ChatMessage) -> String {
        guard let key = message.noticeKey else { return tr("ChatSendFailed") }
        return message.noticeArgument.map { Texts.t(key, $0) } ?? Texts.t(key)
    }
}

/// Time and send state, inside the bubble at the bottom right.
private struct Meta: View {
    let item: ChatItem.Bubble
    let color: Color
    @Environment(\.noxPalette) private var palette

    var body: some View {
        HStack(spacing: 4) {
            Text(item.time).noxText(.labelSmall)
            if item.outgoing {
                let status = item.message.status
                Group {
                    switch status {
                    case .sending: NoxIcon.clock.view(13)
                    case .failed: NoxIcon.alert.view(13).foregroundStyle(palette.error)
                    default: NoxIcon.check.view(13)
                    }
                }
                .transition(.scale(scale: 0.4).combined(with: .opacity))
                .id(status)
            }
        }
        .foregroundStyle(color)
        .animation(NoxMotion.bouncy, value: item.message.status)
    }
}

/// Text with the time on its last line when there is room, otherwise on a line of its own: the text ends with an
/// invisible copy of the time, so the layout reserves its place, and the real time is drawn over that place.
private struct TextContent: View {
    let text: String
    let item: ChatItem.Bubble
    let content: Color
    let meta: Color

    var body: some View {
        var shown = AttributedString(text)
        // The reserve must end with glyphs, not spaces: spaces at the end of a line hang outside it and would reserve
        // nothing for the status icon (the time was drawn over the last letter). Two clear "M" hold its 17 pt.
        var reserve = AttributedString("\u{2003}" + item.time + (item.outgoing ? "\u{2004}MM" : ""))
        reserve.foregroundColor = .clear
        reserve.font = Font(NoxFonts.ctFont(.manrope, size: 11, weight: 700))
        shown.append(reserve)
        return Text(shown)
            .noxText(.bodyLarge)
            .foregroundStyle(content)
            .overlay(alignment: .bottomTrailing) { Meta(item: item, color: meta).padding(.bottom, 1) }
            .padding(.leading, 14).padding(.trailing, 12).padding(.top, 9).padding(.bottom, 7)
            .textSelection(.enabled)
    }
}

func fileIcon(_ fileName: String) -> NoxIcon {
    switch ChatFormat.fileIconKey(fileName) {
    case "pdf": .pdf
    case "image": .image
    case "video": .video
    case "music": .music
    case "archive": .archive
    case "table": .table
    case "code": .code
    case "text": .fileText
    default: .file
    }
}

private struct AttachmentContent: View {
    let item: ChatItem.Bubble
    let progress: Double?
    let content: Color
    let meta: Color
    let actions: BubbleActions

    var body: some View {
        let attachment = item.message.attachment ?? ChatAttachment()
        let preview = attachment.thumbnail.flatMap(UIImage.init(data:))
        VStack(spacing: 0) {
            if let preview {
                MediaPreview(image: preview, video: attachment.mediaKind == "video", progress: progress)
            }
            FileRow(item: item, attachment: attachment, progress: progress, content: content, meta: meta,
                    actions: actions, compact: preview != nil)
        }
        .frame(width: 264)
    }
}

private struct MediaPreview: View {
    let image: UIImage
    let video: Bool
    let progress: Double?

    var body: some View {
        let ratio = min(max(image.size.width / max(image.size.height, 1), 0.6), 1.8)
        Image(uiImage: image)
            .resizable()
            .scaledToFill()
            .frame(width: 256, height: min(256 / ratio, 300))
            .clipShape(RoundedRectangle(cornerRadius: 18, style: .continuous))
            .overlay {
                if video || progress != nil {
                    Circle().fill(.black.opacity(0.45)).frame(width: 52, height: 52)
                        .overlay {
                            if let progress {
                                ProgressRing(progress: progress, color: .white, size: 44, width: 3)
                            } else {
                                NoxIcon.video.view(24).foregroundStyle(.white)
                            }
                        }
                }
            }
            .padding(4)
            .accessibilityHidden(true)
    }
}

struct ProgressRing: View {
    let progress: Double
    let color: Color
    var size: CGFloat = 54
    var width: CGFloat = 2.5

    var body: some View {
        ZStack {
            Circle().stroke(color.opacity(0.15), lineWidth: width)
            Circle().trim(from: 0, to: progress).stroke(color, style: StrokeStyle(lineWidth: width, lineCap: .round))
                .rotationEffect(.degrees(-90))
        }
        .frame(width: size, height: size)
        .animation(NoxMotion.gentle, value: progress)
    }
}

private struct FileRow: View {
    let item: ChatItem.Bubble
    let attachment: ChatAttachment
    let progress: Double?
    let content: Color
    let meta: Color
    let actions: BubbleActions
    let compact: Bool
    @Environment(\.noxPalette) private var palette

    var body: some View {
        let status = item.message.status
        HStack(spacing: 0) {
            if !compact {
                ZStack {
                    RoundedRectangle(cornerRadius: 14, style: .continuous)
                        .fill(content.opacity(item.outgoing ? 0.16 : 0.08))
                        .frame(width: 46, height: 46)
                        .overlay { fileIcon(attachment.fileName).view(22).foregroundStyle(content) }
                    if let progress { ProgressRing(progress: progress, color: content) }
                }
                .frame(width: 46, height: 46)
                .padding(.trailing, 12)
            }
            VStack(alignment: .leading, spacing: 2) {
                Text(ChatFormat.attachmentTitle(attachment)).noxText(.titleSmall).foregroundStyle(content)
                    .lineLimit(2).truncationMode(.middle)
                HStack(spacing: 8) {
                    Text(detail(status)).noxText(.labelSmall).foregroundStyle(meta)
                    Meta(item: item, color: meta)
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            if !item.outgoing && status == .received && progress == nil {
                Button { actions.download(item) } label: {
                    NoxIcon.download.view(20).foregroundStyle(palette.onPrimary)
                        .frame(width: 40, height: 40).background(Circle().fill(palette.primary))
                }
                .buttonStyle(PressScaleStyle(scale: 0.9))
                .accessibilityLabel(tr("Download"))
                .padding(.leading, 10)
            }
        }
        .padding(.leading, 10).padding(.trailing, 12).padding(.top, compact ? 2 : 10).padding(.bottom, 8)
    }

    private func detail(_ status: ChatMessageStatus) -> String {
        if let progress {
            return tr(item.outgoing ? "AndroidSendingProgress" : "AndroidDownloadingProgress", Int((progress * 100).rounded()))
        }
        if status == .expired { return tr("ChatFileExpired") }
        return ChatFormat.fileSize(attachment.size)
    }
}

/// A message of NOX itself, centered.
struct NoticeRow: View {
    let text: String
    @Environment(\.noxPalette) private var palette

    var body: some View {
        HStack(spacing: 8) {
            NoxIcon.info.view(15).foregroundStyle(palette.tertiary)
            Text(text).noxText(.bodySmall).foregroundStyle(palette.onSurfaceVariant)
        }
        .padding(.horizontal, 14).padding(.vertical, 8)
        .background(RoundedRectangle(cornerRadius: 16, style: .continuous).fill(palette.tertiary.opacity(0.10)))
        .frame(maxWidth: .infinity)
        .padding(.horizontal, 32).padding(.vertical, 8)
    }
}

struct DayRow: View {
    let label: String
    @Environment(\.noxPalette) private var palette

    var body: some View {
        Text(label).noxText(.labelMedium).foregroundStyle(palette.onSurfaceVariant)
            .padding(.horizontal, 14).padding(.vertical, 6)
            .background(Capsule().fill(palette.surfaceContainerHigh.opacity(0.85)))
            .overlay(Capsule().strokeBorder(palette.outlineVariant))
            .frame(maxWidth: .infinity)
            .padding(.vertical, 12)
            .accessibilityAddTraits(.isHeader)
    }
}

struct UnreadRow: View {
    let count: Int
    @Environment(\.noxPalette) private var palette

    var body: some View {
        HStack(spacing: 12) {
            LinearGradient(colors: [.clear, palette.primary.opacity(0.6)], startPoint: .leading, endPoint: .trailing).frame(height: 1)
            Text(tr("ChatNewMessages") + " · \(count)").noxText(.labelMedium).foregroundStyle(palette.primary).fixedSize()
            LinearGradient(colors: [palette.primary.opacity(0.6), .clear], startPoint: .leading, endPoint: .trailing).frame(height: 1)
        }
        .padding(.horizontal, 20).padding(.vertical, 10)
    }
}
