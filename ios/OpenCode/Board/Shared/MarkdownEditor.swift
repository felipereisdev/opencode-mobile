import SwiftUI

/// A Markdown field with Write and Preview, and the formatting buttons in a
/// row under the words. `attach` nil leaves files out (the wiki has none).
struct MarkdownEditor: View {
  let title: String
  let prompt: String
  @Binding var text: String
  let server: OpenCodeServer
  var minHeight: CGFloat = 180
  var isUploading = false
  var attach: ((BoardFile) -> Void)? = nil
  /// Markdown for a file that finished uploading, put at the cursor.
  var insertion: MarkdownInsertion? = nil

  private enum Mode: Hashable { case write, preview }

  @State private var mode = Mode.write
  @State private var selection: TextSelection?
  @State private var inserted: Int?
  @FocusState private var isFocused: Bool

  var body: some View {
    VStack(alignment: .leading, spacing: 8) {
      Picker("Editor mode", selection: $mode) {
        Text("Write").tag(Mode.write)
        Text("Preview").tag(Mode.preview)
      }
      .pickerStyle(.segmented)
      switch mode {
      case .write: editor
      case .preview: preview
      }
    }
    .padding(.vertical, 4)
    .onChange(of: insertion) { _, next in insert(next) }
  }

  private var editor: some View {
    VStack(alignment: .leading, spacing: 0) {
      TextEditor(text: $text, selection: $selection)
        .focused($isFocused)
        .frame(minHeight: minHeight)
        .scrollContentBackground(.hidden)
        .overlay(alignment: .topLeading) {
          if text.isEmpty {
            Text(prompt)
              .foregroundStyle(.tertiary)
              .padding(.top, 8)
              .padding(.leading, 5)
              .allowsHitTesting(false)
              .accessibilityHidden(true)
          }
        }
        .accessibilityLabel(title)
        .accessibilityIdentifier("markdown-editor")
      Divider()
      ScrollView(.horizontal) {
        HStack(spacing: 0) {
          if let attach {
            BoardFileButton(isUploading: isUploading, pick: attach)
          }
          ForEach(MarkdownFormat.allCases) { format in
            Button { apply(format) } label: {
              Image(systemName: format.systemImage)
                .font(.subheadline)
                .openCodeTapTarget()
            }
            .buttonStyle(.plain)
            .foregroundStyle(.secondary)
            .accessibilityLabel(format.title)
          }
        }
      }
      .scrollIndicators(.hidden)
    }
  }

  @ViewBuilder private var preview: some View {
    if text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
      Text("Nothing to preview yet")
        .foregroundStyle(.secondary)
        .frame(maxWidth: .infinity, minHeight: minHeight)
    } else {
      WorkspaceMarkdown(source: text, server: server)
        .frame(maxWidth: .infinity, minHeight: minHeight, alignment: .topLeading)
    }
  }

  /// The selection as character offsets; the end of the text without one.
  private var offsets: Range<Int> {
    guard case let .selection(range)? = selection?.indices, range.upperBound <= text.endIndex else {
      return text.count..<text.count
    }
    return text.distance(from: text.startIndex, to: range.lowerBound)..<text.distance(from: text.startIndex, to: range.upperBound)
  }

  private func apply(_ format: MarkdownFormat) {
    commit(format.apply(to: text, selection: offsets))
    isFocused = true
  }

  private func insert(_ next: MarkdownInsertion?) {
    guard let next, inserted != next.id else { return }
    inserted = next.id
    commit(MarkdownFormat.insert(next.markdown, into: text, at: offsets.upperBound))
  }

  private func commit(_ edit: MarkdownFormat.Edit) {
    text = edit.text
    let lower = text.index(text.startIndex, offsetBy: edit.selection.lowerBound)
    let upper = text.index(text.startIndex, offsetBy: edit.selection.upperBound)
    selection = TextSelection(range: lower..<upper)
  }
}

/// Markdown for the editor to put at its cursor; a new `id` is a new one.
nonisolated struct MarkdownInsertion: Equatable, Sendable {
  var id: Int
  var markdown: String
}
