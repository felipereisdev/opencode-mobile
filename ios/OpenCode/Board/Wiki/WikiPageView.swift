import ComposableArchitecture
import SwiftUI

struct WikiPageView: View {
  @State private var store: StoreOf<WikiPageFeature>
  @State private var isEditing = false
  @Environment(\.dismiss) private var dismiss

  init(server: OpenCodeServer, projectID: String, slug: String, title: String) {
    _store = State(initialValue: Store(initialState: WikiPageFeature.State(server: server, projectID: projectID, slug: slug, title: title)) { WikiPageFeature() })
  }

  var body: some View {
    ScrollView {
      VStack(alignment: .leading, spacing: 16) {
        if let error = store.error { WorkspaceErrorRow(message: error) { store.send(.errorDismissed) } }
        if let page = store.page {
          VStack(alignment: .leading, spacing: 6) {
            Text(page.title).font(.title.weight(.semibold))
            Text(page.summary).foregroundStyle(.secondary)
            Text("Version \(page.version) · Updated \(page.time.updatedAt.formatted(.relative(presentation: .named)))")
              .font(.footnote).foregroundStyle(.secondary)
          }
          if page.content.isEmpty {
            Text("No content yet.").foregroundStyle(.secondary)
          } else {
            WorkspaceMarkdown(source: page.content, server: store.server)
          }
        }
      }
      .frame(maxWidth: 720, alignment: .leading)
      .frame(maxWidth: .infinity)
      .padding(20)
    }
    .overlay {
      if store.isGone {
        ContentUnavailableView("This Page Is Gone", systemImage: "book.closed").background(Color(.systemBackground))
      } else if let error = store.loadError {
        ContentUnavailableView("Couldn’t Load the Page", systemImage: "wifi.exclamationmark", description: Text(error))
      } else if store.page == nil {
        ProgressView()
      }
    }
    .navigationTitle(store.title)
    .navigationBarTitleDisplayMode(.inline)
    .screenName("Wiki › Page")
    .toolbar {
      ToolbarItem(placement: .primaryAction) {
        Button("Edit") { isEditing = true }.disabled(store.page == nil || store.isGone)
      }
      if (store.page?.version ?? 1) > 1 {
        ToolbarItem(placement: .secondaryAction) {
          Button("Earlier Versions", systemImage: "clock.arrow.circlepath") { store.send(.historyTapped) }
        }
      }
      ToolbarItem(placement: .secondaryAction) {
        Button("Delete Page", systemImage: "trash", role: .destructive) { store.send(.deleteTapped) }
          .disabled(store.page == nil || store.isBusy || store.isGone)
      }
    }
    .task { store.send(.appeared) }
    .onDisappear { store.send(.disappeared) }
    .onChange(of: store.isGone) { _, isGone in if isGone { dismiss() } }
    .sheet(isPresented: $isEditing) {
      WikiEditorView(server: store.server, projectID: store.projectID, page: store.page) { store.send(.pageSaved($0)) }
    }
    .sheet(isPresented: Binding(get: { store.versions != nil }, set: { if !$0 { store.send(.historyClosed) } })) {
      WikiVersionsView(
        title: "Earlier Versions", emptyText: "No Earlier Versions", verb: "Replaced", versions: store.versions ?? .loading,
        server: store.server, isBusy: store.isBusy, error: store.error
      ) { store.send(.restoreTapped($0)) }
    }
    .alert("Delete Page?", isPresented: Binding(get: { store.isConfirmingDelete }, set: { if !$0 { store.send(.deleteCancelled) } })) {
      Button("Cancel", role: .cancel) { store.send(.deleteCancelled) }
      Button("Delete", role: .destructive) { store.send(.deleteConfirmed) }
    } message: {
      Text("Agents will no longer find “\(store.title)”. You can restore it later.")
    }
  }
}

struct WikiDeletedView: View {
  @State private var store: StoreOf<WikiDeletedFeature>

  init(server: OpenCodeServer, projectID: String) {
    _store = State(initialValue: Store(initialState: WikiDeletedFeature.State(server: server, projectID: projectID)) { WikiDeletedFeature() })
  }

  var body: some View {
    WikiVersionsView(
      title: "Deleted Pages", emptyText: "No Deleted Pages", verb: "Deleted", versions: store.pages,
      server: store.server, isBusy: store.busyID != nil, error: store.error
    ) { store.send(.restoreTapped($0)) }
      .task { store.send(.appeared) }
  }
}

/// Versions of a page, or deleted pages: what each said, and Restore.
private struct WikiVersionsView: View {
  let title: String
  let emptyText: String
  let verb: String
  let versions: WikiPageFeature.Versions
  let server: OpenCodeServer
  let isBusy: Bool
  let error: String?
  let restore: (String) -> Void
  @Environment(\.dismiss) private var dismiss

  var body: some View {
    NavigationStack {
      List {
        if let error { Text(error).foregroundStyle(.red) }
        if case let .loaded(versions) = versions {
          ForEach(versions) { version in
            Section {
              VStack(alignment: .leading, spacing: 4) {
                Text(version.title).font(.headline)
                Text("Version \(version.version) · \(verb) \(version.replacedAt.formatted(.relative(presentation: .named)))")
                  .font(.footnote).foregroundStyle(.secondary)
              }
              DisclosureGroup("Show Content") { WorkspaceMarkdown(source: version.content, server: server) }
              Button("Restore") { restore(version.id) }.disabled(isBusy)
            }
          }
        }
      }
      .overlay {
        switch versions {
        case .loading: ProgressView()
        case let .loaded(versions) where versions.isEmpty: ContentUnavailableView(emptyText, systemImage: "clock")
        case let .failed(message): ContentUnavailableView("Couldn’t Load the Versions", systemImage: "wifi.exclamationmark", description: Text(message))
        case .loaded: EmptyView()
        }
      }
      .navigationTitle(title)
      .navigationBarTitleDisplayMode(.inline)
      .screenName("Wiki › \(title)")
      .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Done") { dismiss() } } }
    }
  }
}

struct WikiEditorView: View {
  let saved: (WikiPage) -> Void
  @State private var store: StoreOf<WikiEditorFeature>
  @State private var isDiscarding = false
  @Environment(\.dismiss) private var dismiss

  init(server: OpenCodeServer, projectID: String, page: WikiPage?, saved: @escaping (WikiPage) -> Void) {
    self.saved = saved
    _store = State(initialValue: Store(initialState: WikiEditorFeature.State(server: server, projectID: projectID, page: page)) { WikiEditorFeature() })
  }

  var body: some View {
    NavigationStack {
      Form {
        if let error = store.error {
          Section {
            Text(error).foregroundStyle(.red)
            if store.offersReload { Button("Reload Page") { store.send(.reloadTapped) } }
          } footer: {
            if store.offersReload { Text("Puts the latest version in the editor. Your changes here are lost.") }
          }
        }
        Section {
          TextField("Title", text: $store.title, prompt: Text("What the page is about"))
          if store.page == nil {
            TextField("Slug", text: $store.slug, prompt: Text("build-and-test (optional)"))
              .textInputAutocapitalization(.never)
              .autocorrectionDisabled()
          }
        }
        Section {
          TextField("Summary", text: $store.summary, prompt: Text("One sentence agents read in search results"), axis: .vertical)
        } footer: {
          let left = WikiEditorFeature.summaryLimit - store.summary.count
          if left < 40 { Text("\(left) characters left").foregroundStyle(left < 0 ? .red : .secondary).monospacedDigit() }
        }
        Section("Content") {
          MarkdownEditor(
            title: "Content", prompt: "Durable knowledge only: no secrets, no task notes.", text: $store.content,
            server: store.server, minHeight: 320
          )
        }
      }
      .disabled(store.isSaving)
      .navigationTitle(store.page == nil ? "New Page" : "Edit Page")
      .navigationBarTitleDisplayMode(.inline)
      .screenName("Wiki › Editor")
      .toolbar {
        ToolbarItem(placement: .cancellationAction) {
          Button("Cancel") { if store.hasChanges { isDiscarding = true } else { dismiss() } }
            .confirmationDialog("Discard your changes?", isPresented: $isDiscarding, titleVisibility: .visible) {
              Button("Discard", role: .destructive) { dismiss() }
            }
        }
        ToolbarItem(placement: .confirmationAction) {
          if store.isSaving { ProgressView() } else {
            Button(store.page == nil ? "Create" : "Save") { store.send(.saveTapped) }.disabled(!store.canSave)
          }
        }
      }
    }
    .interactiveDismissDisabled(store.hasChanges || store.isSaving)
    .onChange(of: store.saved) { _, page in
      guard let page else { return }
      saved(page)
      dismiss()
    }
  }
}
