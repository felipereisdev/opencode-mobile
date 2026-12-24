import ComposableArchitecture
import SwiftUI

/// The Projects tab: the projects registered on the server.
struct ProjectsView: View {
  /// Starts a session in a folder.
  let newSession: (String) -> Void
  @State private var store: StoreOf<ProjectsFeature>
  @State private var form: Form?

  private struct Form: Identifiable {
    var project: RegisteredProject?
    var id: String { project?.id ?? "" }
  }

  init(server: OpenCodeServer, newSession: @escaping (String) -> Void) {
    self.newSession = newSession
    _store = State(initialValue: Store(initialState: ProjectsFeature.State(server: server)) { ProjectsFeature() })
  }

  var body: some View {
    List {
      if let error = store.error { WorkspaceErrorRow(message: error) { store.send(.errorDismissed) } }
      if let projects = store.projects, !projects.isEmpty {
        Section {
          ForEach(projects) { project in row(project) }
        } footer: {
          Text("A board task gets all the repositories of its project, and the agents choose which ones to change.")
        }
      }
    }
    .overlay { placeholder }
    .navigationTitle("Projects")
    .navigationBarTitleDisplayMode(.inline)
    .screenName("Projects")
    .toolbar {
      ToolbarItem(placement: .primaryAction) {
        Button("New Project", systemImage: "plus") { form = Form() }
          .disabled(store.projects == nil || store.isUnsupported)
          .accessibilityIdentifier("projects-new")
      }
    }
    .refreshable { await store.send(.polled).finish() }
    .task { store.send(.appeared) }
    .onDisappear { store.send(.disappeared) }
    .onChange(of: store.openedFolder) { _, directory in
      if let directory { newSession(directory) }
    }
    .sheet(item: $form) { form in
      ProjectFormView(server: store.server, project: form.project) { store.send(.polled) }
    }
    .alert(
      "Remove Project?",
      isPresented: Binding(get: { store.pendingRemoval != nil }, set: { if !$0 { store.send(.removeCancelled) } }),
      presenting: store.pendingRemoval
    ) { _ in
      Button("Cancel", role: .cancel) { store.send(.removeCancelled) }
      Button("Remove", role: .destructive) { store.send(.removeConfirmed) }
    } message: { project in
      Text("“\(project.name)” leaves the project menus. Its folders, sessions and tasks stay as they are.")
    }
  }

  private func row(_ project: RegisteredProject) -> some View {
    Button { form = Form(project: project) } label: {
      HStack(spacing: 12) {
        VStack(alignment: .leading, spacing: 3) {
          Text(project.name).foregroundStyle(.primary)
          if let description = project.description, !description.isEmpty {
            Text(description).font(.footnote).foregroundStyle(.secondary).lineLimit(2)
          }
          Text(project.repositories.map(\.name).formatted(.list(type: .and))).font(.footnote).foregroundStyle(.secondary).lineLimit(2)
        }
        Spacer(minLength: 0)
        if store.busyIDs.contains(project.id) || store.openingID == project.id { ProgressView() }
      }
      .frame(minHeight: 44)
      .contentShape(.rect)
    }
    .buttonStyle(.plain)
    .accessibilityIdentifier("project-row-\(project.id)")
    .swipeActions {
      Button("Remove", systemImage: "trash") { store.send(.removeTapped(project)) }.tint(.red)
    }
    .contextMenu {
      Button("New Session", systemImage: "square.and.pencil") { store.send(.newSessionTapped(project)) }
      Button("Edit Project", systemImage: "pencil") { form = Form(project: project) }
      Button("Remove Project", systemImage: "trash", role: .destructive) { store.send(.removeTapped(project)) }
    }
  }

  @ViewBuilder private var placeholder: some View {
    if store.isUnsupported {
      ContentUnavailableView("No Projects", systemImage: "folder", description: Text("This server does not support projects yet."))
    } else if let error = store.loadError {
      ContentUnavailableView {
        Label("Couldn’t Load the Projects", systemImage: "wifi.exclamationmark")
      } description: {
        Text(error)
      } actions: {
        Button("Try Again") { store.send(.polled) }.openCodeSecondaryButton()
      }
    } else if let projects = store.projects {
      if projects.isEmpty {
        ContentUnavailableView {
          Label("No Projects Yet", systemImage: "folder")
        } description: {
          Text("Add a project with its repositories to use it in sessions, on the board and in the wiki.")
        } actions: {
          Button("New Project") { form = Form() }.openCodePrimaryButton()
        }
      }
    } else {
      ProgressView("Loading projects…")
    }
  }
}
