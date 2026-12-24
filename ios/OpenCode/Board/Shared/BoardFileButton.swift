import PhotosUI
import SwiftUI
import UniformTypeIdentifiers

/// A file chosen on the phone for a task, read whole.
nonisolated struct BoardFile: Equatable, Sendable {
  /// What the phone reads into memory for one upload.
  static let maximumBytes = 100 * 1024 * 1024

  var name: String
  var mime: String
  var data: Data

  static func read(_ url: URL) -> Self? {
    let scoped = url.startAccessingSecurityScopedResource()
    defer { if scoped { url.stopAccessingSecurityScopedResource() } }
    let size = (try? url.resourceValues(forKeys: [.fileSizeKey]))?.fileSize ?? 0
    guard size <= maximumBytes, let data = try? Data(contentsOf: url) else { return nil }
    return Self(name: url.lastPathComponent, mime: AttachmentFileType.mime(of: url), data: data)
  }
}

/// Attach: a photo from the library, or a file.
struct BoardFileButton: View {
  var isUploading = false
  let pick: (BoardFile) -> Void
  @State private var showsPhotos = false
  @State private var showsFiles = false
  @State private var photo: PhotosPickerItem?
  @State private var failed = false

  var body: some View {
    Menu {
      Button("Photo Library", systemImage: "photo") { showsPhotos = true }
      Button("Files", systemImage: "folder") { showsFiles = true }
    } label: {
      Group {
        if isUploading {
          ProgressView()
        } else {
          Image(systemName: "paperclip").font(.subheadline)
        }
      }
      .openCodeTapTarget()
    }
    .buttonStyle(.plain)
    .foregroundStyle(.secondary)
    .disabled(isUploading)
    .accessibilityLabel(isUploading ? "Uploading" : "Attach File or Image")
    .accessibilityIdentifier("board-attach")
    .photosPicker(isPresented: $showsPhotos, selection: $photo, matching: .images)
    .fileImporter(isPresented: $showsFiles, allowedContentTypes: [.item]) { result in
      guard case let .success(url) = result else { return }
      deliver { BoardFile.read(url) }
    }
    .onChange(of: photo) { _, item in
      guard let item else { return }
      photo = nil
      deliver { await Self.photo(item) }
    }
    .alert("Couldn’t Attach the File", isPresented: $failed) {
      Button("OK", role: .cancel) {}
    } message: {
      Text("It couldn’t be read, or it’s over 100 MB.")
    }
  }

  private func deliver(_ read: @escaping @concurrent @Sendable () async -> BoardFile?) {
    Task {
      if let file = await read() { pick(file) } else { failed = true }
    }
  }

  nonisolated private static func photo(_ item: PhotosPickerItem) async -> BoardFile? {
    guard let data = try? await item.loadTransferable(type: Data.self), data.count <= BoardFile.maximumBytes else { return nil }
    let type = item.supportedContentTypes.first ?? .jpeg
    return BoardFile(
      name: "image.\(type.preferredFilenameExtension ?? "jpg")",
      mime: type.preferredMIMEType ?? "image/jpeg", data: data
    )
  }
}
