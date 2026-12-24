import ComposableArchitecture
import SwiftUI

struct ProjectFormView: View {
  let saved: () -> Void
  @State private var store: StoreOf<ProjectFormFeature>
  @State private var isPickingFolder = false
  @Environment(\.dismiss) private var dismiss

  init(server: OpenCodeServer, project: RegisteredProject?, saved: @escaping () -> Void) {
    self.saved = saved
    _store = State(initialValue: Store(initialState: ProjectFormFeature.State(server: server, project: project)) { ProjectFormFeature() })
  }

  var body: some View {
    NavigationStack {
      Form {
        if let error = store.error { Text(error).foregroundStyle(.red).accessibilityIdentifier("project-form-error") }
        Section {
          TextField("Name", text: $store.name, prompt: Text(store.projectID == nil ? store.suggestedName ?? "Such as Billing" : "Name"))
          TextField("Description", text: $store.description, prompt: Text("What it is, for the agents. Optional."), axis: .vertical)
        }
        ForEach(store.entries) { entry in ProjectRepositorySection(entry: entry, store: store) }
        Section {
          Button("Add Repository", systemImage: "plus") { isPickingFolder = true }.accessibilityIdentifier("project-add-repository")
        } footer: {
          Text("Add the folder of each repository that makes up the project.")
        }
        taskProvider
      }
      .disabled(store.isSaving)
      .navigationTitle(store.projectID == nil ? "New Project" : "Edit Project")
      .navigationBarTitleDisplayMode(.inline)
      .screenName("Projects › Project")
      .toolbar {
        ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() }.disabled(store.isSaving) }
        ToolbarItem(placement: .confirmationAction) {
          if store.isSaving { ProgressView() } else {
            Button(store.projectID == nil ? "Create" : "Save") { store.send(.saveTapped) }
              .disabled(!store.canSave)
              .accessibilityIdentifier("project-form-save")
          }
        }
      }
    }
    .interactiveDismissDisabled()
    .task { store.send(.appeared) }
    .sheet(isPresented: $isPickingFolder) {
      WorkspaceFolderPicker(server: store.server) { store.send(.folderPicked($0)) }
    }
    .onChange(of: store.saved) { _, project in
      guard project != nil else { return }
      saved()
      dismiss()
    }
  }

  private var taskProvider: some View {
    let isEmpty = store.hasReadConnections && store.trackerProviders.isEmpty && store.tracker == nil
    return Section {
      if isEmpty {
        Text("No account saved. Add GitHub, GitLab or Jira in Board Settings › Connections to import issues.")
          .foregroundStyle(.secondary)
      } else {
        Picker("Provider", selection: Binding(
          get: { store.trackerChoice },
          set: { choice in
            switch choice {
            case .none: store.send(.trackerProviderPicked(nil))
            case let .provider(host): store.send(.trackerProviderPicked(host))
            case .removed, .unread: break
            }
          }
        )) {
          Text("None").tag(ProjectFormFeature.ProviderChoice.none)
          if store.trackerChoice == .unread {
            Text("Saved Account").tag(ProjectFormFeature.ProviderChoice.unread)
          } else if store.trackerChoice == .removed {
            Text("Removed Account").tag(ProjectFormFeature.ProviderChoice.removed)
          }
          ForEach(store.trackerProviders) { Text($0.title).tag(ProjectFormFeature.ProviderChoice.provider($0)) }
        }
        if let tracker = store.tracker {
          if store.trackerProvider != nil {
            Picker("Account", selection: Binding(get: { tracker.connectionID }, set: { store.send(.trackerAccountPicked($0)) })) {
              ForEach(store.trackerAccounts) { Text($0.name).tag($0.id) }
            }
          }
          let isJira = store.trackerProvider == .jira
          TextField(
            isJira ? "Project" : "Repository",
            text: Binding(get: { tracker.project }, set: { store.send(.trackerEdited($0)) }),
            prompt: Text(isJira ? "Its key, such as ABC, or its address" : "owner/repo, or its full address")
          )
          .autocorrectionDisabled()
          .textInputAutocapitalization(.never)
        }
      }
    } header: {
      Text("Task Provider")
    } footer: {
      if !isEmpty {
        Text("Where this project’s issues are, to import them as tasks besides those of its repositories.")
      }
    }
  }
}

private struct ProjectRepositorySection: View {
  let entry: ProjectFormFeature.Entry
  let store: StoreOf<ProjectFormFeature>

  var body: some View {
    Section {
      VStack(alignment: .leading, spacing: 2) {
        Text(entry.name)
        Text(entry.directory).font(.footnote).foregroundStyle(.secondary).lineLimit(2).truncationMode(.head)
      }
      switch entry.folder {
      case .reading:
        Label { Text("Reading the folder…") } icon: { ProgressView() }.foregroundStyle(.secondary)
      case let .failed(message):
        Text(message).foregroundStyle(.red)
        Button("Try Again") { store.send(.retryTapped(entry.id)) }
      case let .read(inspection) where !inspection.git:
        Text("This folder has no git repository. Sessions can use it, but board tasks cannot.").foregroundStyle(.secondary)
      case let .read(inspection):
        base(inspection)
        host(inspection)
      }
      Button("Remove Repository", role: .destructive) { store.send(.removeTapped(entry.id)) }
    }
  }

  private func base(_ inspection: RepositoryInspection) -> some View {
    // The saved branch may be gone from the folder.
    let branches = entry.base.map { inspection.branches.contains($0) ? inspection.branches : [$0] + inspection.branches } ?? inspection.branches
    return Picker("Base Branch", selection: Binding(get: { entry.base ?? "" }, set: { store.send(.basePicked(id: entry.id, $0)) })) {
      if entry.base == nil { Text("Choose a Branch").tag("") }
      ForEach(branches, id: \.self) { Text($0).tag($0) }
    }
    .pickerStyle(.navigationLink)
  }

  @ViewBuilder private func host(_ inspection: RepositoryInspection) -> some View {
    switch entry.source {
    case .origin:
      LabeledContent("Git Host") {
        Text(inspection.detected.map { "\($0.project) from origin" } ?? "Not on a saved host")
      }
      if let connection = store.gitHosts.first {
        Button("Use Another Repository") { store.send(.hostPicked(id: entry.id, connectionID: connection.id)) }
      } else {
        Text("No git host saved. Add one in Board Settings › Connections to import issues.").font(.footnote).foregroundStyle(.secondary)
      }
    case let .chosen(connection, project):
      Picker("Git Host", selection: Binding(get: { connection }, set: { store.send(.hostPicked(id: entry.id, connectionID: $0)) })) {
        if !store.gitHosts.contains(where: { $0.id == connection }) { Text("Removed Host").tag(connection) }
        ForEach(store.gitHosts) { Text($0.name).tag($0.id) }
      }
      TextField("Repository", text: Binding(get: { project }, set: { store.send(.sourceEdited(id: entry.id, $0)) }), prompt: Text("owner/repo, or its full address"))
        .autocorrectionDisabled()
        .textInputAutocapitalization(.never)
      Button("Use Origin") { store.send(.originTapped(entry.id)) }
    }
  }
}

/// The server's folders, with the browser the Project sheet uses.
private struct WorkspaceFolderPicker: View {
  let picked: (String) -> Void
  @State private var store: StoreOf<FolderPickerFeature>
  @Environment(\.dismiss) private var dismiss

  init(server: OpenCodeServer, picked: @escaping (String) -> Void) {
    self.picked = picked
    _store = State(initialValue: Store(initialState: FolderPickerFeature.State(browser: .init(server: server))) { FolderPickerFeature() })
  }

  var body: some View {
    let browser = store.scope(state: \.browser, action: \.browser)
    NavigationStack(path: Binding(get: { browser.routes }, set: { browser.send(.routesChanged($0)) })) {
      FolderBrowserView(store: browser, route: .init(path: nil))
        .toolbar { ToolbarItem(placement: .cancellationAction) { Button("Cancel") { dismiss() } } }
        .navigationDestination(for: FolderBrowserFeature.Route.self) { FolderBrowserView(store: browser, route: $0).id($0) }
    }
    .screenName("Projects › Folder")
    .onChange(of: store.picked) { _, directory in
      guard let directory else { return }
      picked(directory)
      dismiss()
    }
  }
}

@Reducer
struct FolderPickerFeature {
  @ObservableState
  struct State: Equatable {
    var browser: FolderBrowserFeature.State
    var picked: String?
  }

  enum Action: Equatable {
    case browser(FolderBrowserFeature.Action)
  }

  var body: some Reducer<State, Action> {
    Scope(state: \.browser, action: \.browser) { FolderBrowserFeature() }
    Reduce { state, action in
      if case let .browser(.delegate(.selected(directory))) = action { state.picked = directory }
      return .none
    }
  }
}
