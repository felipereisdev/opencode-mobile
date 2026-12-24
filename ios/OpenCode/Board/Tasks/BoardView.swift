import ComposableArchitecture
import SwiftUI

/// The Board tab: a column at a time, the tasks as cards.
struct BoardView: View {
  let openSession: (String) -> Void
  let openProjects: () -> Void
  @State private var store: StoreOf<BoardFeature>
  @State private var sheet: Sheet?
  @State private var openTask: BoardTask?

  private enum Sheet: Identifiable {
    case newTask, importIssues, settings
    var id: Self { self }
  }

  init(server: OpenCodeServer, projects: [OpenCodeProject], openSession: @escaping (String) -> Void, openProjects: @escaping () -> Void) {
    self.openSession = openSession
    self.openProjects = openProjects
    _store = State(initialValue: Store(initialState: BoardFeature.State(server: server, usedProjects: projects)) { BoardFeature() })
  }

  var body: some View {
    ScrollView {
      LazyVStack(alignment: .leading, spacing: 12) {
        if let error = store.actionError {
          WorkspaceErrorRow(message: error) { store.send(.errorDismissed) }
        }
        ForEach(store.state.tasks(in: store.shownColumn)) { task in
          BoardTaskCard(
            task: task, projectName: store.directory.name(of: task), trail: task.trail(in: store.tasks),
            isBusy: store.busyIDs.contains(task.id),
            open: { openTask = task },
            start: { store.send(.startTapped(taskID: task.id, $0)) },
            act: { store.send(.primaryTapped(taskID: task.id)) },
            delete: { store.send(.deleteTapped(taskID: task.id)) }
          )
        }
      }
      .frame(maxWidth: 720)
      .frame(maxWidth: .infinity)
      .padding(16)
    }
    .background(Color(.systemGroupedBackground))
    .overlay { placeholder }
    .safeAreaInset(edge: .top, spacing: 0) { if store.hasLoaded, !store.isUnsupported { columns } }
    .navigationTitle(title)
    .navigationBarTitleDisplayMode(.inline)
    .screenName("Board")
    .toolbar { toolbar }
    .refreshable { await store.send(.refreshRequested).finish() }
    .task { store.send(.appeared) }
    .onDisappear { store.send(.disappeared) }
    .navigationDestination(item: $openTask) { task in
      TaskView(
        server: store.server, task: task, projectName: store.directory.name(of: task), tasks: store.tasks, openSession: openSession
      )
    }
    .sheet(item: $sheet) { sheet in
      switch sheet {
      case .newTask:
        NewTaskView(server: store.server, choices: store.directory.choices, projectID: store.projectID ?? store.directory.preferred?.id) { _ in
          store.send(.columnPicked(.todo))
          store.send(.tasksAdded)
        }
      case .importIssues:
        if let project = store.directory.choices.first(where: { $0.id == store.projectID }) ?? store.directory.preferred {
          IssueImportView(server: store.server, choices: store.directory.choices, project: project, openProjects: openProjects) {
            store.send(.columnPicked(.todo))
            store.send(.tasksAdded)
          }
        }
      case .settings:
        BoardSettingsView(server: store.server, projects: store.directory.registered, flags: store.flags)
      }
    }
    .alert(
      "Delete Task?",
      isPresented: Binding(get: { store.pendingDeletion != nil }, set: { if !$0 { store.send(.deleteCancelled) } }),
      presenting: store.pendingDeletion
    ) { _ in
      Button("Cancel", role: .cancel) { store.send(.deleteCancelled) }
      Button("Delete", role: .destructive) { store.send(.deleteConfirmed) }
    } message: { task in
      Text("“\(task.title)” leaves the board, with its comments and files.")
    }
  }

  private var title: String {
    store.projectID.flatMap { id in store.directory.choices.first { $0.id == id }?.name } ?? "Board"
  }

  private var columns: some View {
    Picker("Column", selection: Binding(get: { store.shownColumn }, set: { store.send(.columnPicked($0)) })) {
      ForEach(BoardColumn.allCases) { column in
        let count = store.state.tasks(in: column).count
        let need = BoardTask.need(in: column, of: store.shownTasks)
        // A dot where a task waits for the person; VoiceOver hears why.
        Text(verbatim: column.title + (count > 0 ? " \(count)" : "") + (need == nil ? "" : " •"))
          .accessibilityLabel(column.title)
          .accessibilityValue([count.formatted(), need?.title].compactMap { $0 }.joined(separator: ", "))
          .tag(column)
      }
    }
    .pickerStyle(.segmented)
    .accessibilityIdentifier("board-columns")
    .frame(maxWidth: 720)
    .padding(.horizontal, 16)
    .padding(.top, 4)
    .padding(.bottom, 8)
  }

  @ViewBuilder private var placeholder: some View {
    if store.isUnsupported {
      ContentUnavailableView("No Board", systemImage: "rectangle.split.3x1", description: Text("This server has no board. Update it to a version with tasks."))
    } else if let error = store.loadError {
      ContentUnavailableView {
        Label("Couldn’t Load Tasks", systemImage: "wifi.exclamationmark")
      } description: {
        Text(error)
      } actions: {
        Button("Try Again") { store.send(.refreshRequested) }.openCodeSecondaryButton()
      }
    } else if !store.hasLoaded {
      ProgressView("Loading tasks…")
    } else if store.tasks.isEmpty {
      if store.directory.registry != .unread, store.directory.choices.isEmpty {
        ContentUnavailableView {
          Label("No Projects Yet", systemImage: "folder")
        } description: {
          Text("Add a project first to create tasks.")
        } actions: {
          Button("Open Projects", action: openProjects).openCodeSecondaryButton()
        }
      } else {
        ContentUnavailableView {
          Label("No Tasks Yet", systemImage: "rectangle.split.3x1")
        } description: {
          Text("Each task gets its own worktree and branch, then runs plan, implement, review and QA.")
        } actions: {
          if store.canCreate { Button("New Task") { sheet = .newTask }.openCodePrimaryButton() }
        }
      }
    } else if store.state.tasks(in: store.shownColumn).isEmpty {
      ContentUnavailableView(store.shownColumn.emptyText, systemImage: "tray")
    }
  }

  @ToolbarContentBuilder private var toolbar: some ToolbarContent {
    ToolbarItem(placement: .primaryAction) {
      Button("New Task", systemImage: "plus") { sheet = .newTask }
        .disabled(!store.canCreate)
        .accessibilityIdentifier("board-new-task")
    }
    ToolbarItem(placement: .secondaryAction) {
      Picker("Project", selection: Binding(get: { store.projectID }, set: { store.send(.projectPicked($0)) })) {
        Text("All Projects").tag(String?.none)
        ForEach(store.directory.choices) { Text($0.name).tag(Optional($0.id)) }
      }
    }
    if store.canImport {
      ToolbarItem(placement: .secondaryAction) {
        Button("Import Issues", systemImage: "square.and.arrow.down") { sheet = .importIssues }
      }
    }
    ToolbarItem(placement: .secondaryAction) {
      Button("Board Settings", systemImage: "gearshape") { sheet = .settings }.disabled(store.isUnsupported)
    }
  }
}
