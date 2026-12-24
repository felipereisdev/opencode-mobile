import ComposableArchitecture
import SwiftUI

/// Markdown a person or an agent wrote for the board or the wiki, drawn with
/// the transcript's blocks. `attachments/<blob>/<name>` is a task's file on
/// the server.
struct WorkspaceMarkdown: View {
  let source: String
  let server: OpenCodeServer
  @State private var parsed: Parsed?
  @Environment(\.colorSchemeContrast) private var contrast
  @Environment(\.dynamicTypeSize) private var dynamicTypeSize

  private struct Parsed: Equatable {
    var source: String
    var blocks: [OpenCodeMarkdownBlock]
  }

  var body: some View {
    let style = MarkdownStyle(contrast: contrast, dynamicTypeSize: dynamicTypeSize)
    let blocks = parsed?.blocks ?? []
    VStack(alignment: .leading, spacing: 0) {
      ForEach(Array(blocks.enumerated()), id: \.offset) { index, block in
        Group {
          if case let .image(alt, source) = block.kind, let blob = BlobReference(source) {
            BlobImage(blobID: blob.id, alt: alt, server: server)
          } else {
            MarkdownBlockView(block: block, server: server, directory: nil)
          }
        }
        .padding(.top, style.gap(after: index > 0 ? blocks[index - 1].kind : nil, before: block.kind))
      }
    }
    .frame(maxWidth: 720, alignment: .leading)
    .environment(\.openURL, OpenURLAction { url in
      // Only the web and mail leave the page: files are under Attachments.
      AgentMarkdownDocument.Link(url) == .external ? .systemAction : .discarded
    })
    .onChange(of: source, initial: true) { _, next in
      guard parsed?.source != next else { return }
      parsed = Parsed(source: next, blocks: OpenCodeMarkdownBlock.blocks(from: next, reusing: parsed?.blocks ?? []))
    }
  }
}

/// `attachments/<blob>/<name>`, a task's file as its Markdown names it.
nonisolated struct BlobReference: Equatable, Sendable {
  var id: String

  init?(_ source: String) {
    let parts = source.split(separator: "/", omittingEmptySubsequences: false)
    guard parts.count >= 2, parts[0] == "attachments", !parts[1].isEmpty else { return nil }
    id = String(parts[1])
  }
}

extension EnvironmentValues {
  /// Reads a task's images for its Markdown.
  @Entry var boardClient: BoardClient = .liveValue
}

/// An image kept with a task.
private struct BlobImage: View {
  let blobID: String
  let alt: String
  let server: OpenCodeServer
  @State private var image: UIImage?
  @State private var failed = false
  @Environment(\.boardClient) private var board

  var body: some View {
    Group {
      if let image {
        Image(uiImage: image)
          .resizable()
          .scaledToFit()
          .frame(maxWidth: min(image.size.width, 720), alignment: .leading)
          .clipShape(.rect(cornerRadius: 10))
      } else if failed {
        Label(alt.isEmpty ? "Couldn’t load the image" : alt, systemImage: "photo")
          .foregroundStyle(.secondary)
      } else {
        RoundedRectangle(cornerRadius: 10)
          .fill(.quaternary)
          .frame(height: 160)
          .overlay { ProgressView() }
      }
    }
    .accessibilityLabel(alt.isEmpty ? "Image" : alt)
    .task(id: blobID) {
      guard image == nil else { return }
      let data = try? await board.blob(server, blobID)
      image = data.flatMap { UIImage(data: $0) }
      failed = image == nil && !Task.isCancelled
    }
  }
}
