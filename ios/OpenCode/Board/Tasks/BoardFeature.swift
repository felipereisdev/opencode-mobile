import ComposableArchitecture
import Foundation

/// The board: every project's tasks in four columns, read again while the
/// page is on screen.
@Reducer
struct BoardFeature {
  @ObservableState
  struct State: Equatable {
    var server: OpenCodeServer
    var directory = ProjectDirectory()
    var tasks: [BoardTask] = []
    var hasLoaded = false
    var isUnsupported = false
    /// Nothing could be read yet.
    var loadError: String?
    /// The first tasks choose it (`BoardColumn.start`); then only the person
    /// moves it, never a poll.
    var column: BoardColumn?
    /// The one project shown, or every one.
    var projectID: String?
    /// Tasks with an action in flight, so nothing fires twice.
    var busyIDs: Set<String> = []
    var actionError: String?
    var flags: Set<ServerFlag> = []
    var pendingDeletion: BoardTask?

    init(server: OpenCodeServer, usedProjects: [OpenCodeProject] = []) {
      self.server = server
      directory.used = usedProjects
    }

    var shownColumn: BoardColumn { column ?? .todo }

    var shownTasks: [BoardTask] {
      guard let projectID, let choice = directory.choices.first(where: { $0.id == projectID }) else { return tasks }
      let checkouts = Set(choice.repositories.map(\.projectID))
      return tasks.filter { $0.project.map { $0 == choice.registeredID } ?? checkouts.contains($0.projectID) }
    }

    func tasks(in column: BoardColumn) -> [BoardTask] {
      shownTasks.filter { $0.column == column }.sorted { a, b in
        a.position == b.position ? a.time.created > b.time.created : a.position < b.position
      }
    }

    var canCreate: Bool { hasLoaded && !isUnsupported && !directory.choices.isEmpty }
    var canImport: Bool { canCreate && flags.contains(.importsIssues) }

    var pollInterval: Duration {
      tasks.contains { $0.status.isActive || $0.describe?.state == .running }
        ? WorkspacePolling.boardActive : WorkspacePolling.boardIdle
    }
  }

  enum Action: Equatable, Sendable {
    case appeared
    case disappeared
    case refreshRequested
    case polled
    case tasksLoaded(Result<[BoardTask], OpenCodeClientError>)
    case projectsLoaded(Result<[RegisteredProject], OpenCodeClientError>)
    case flagsLoaded(Result<Set<ServerFlag>, OpenCodeClientError>)
    case columnPicked(BoardColumn)
    case projectPicked(String?)
    case startTapped(taskID: String, BoardTask.Run)
    case primaryTapped(taskID: String)
    case deleteTapped(taskID: String)
    case deleteConfirmed
    case deleteCancelled
    case actionFinished(taskID: String, failure: String, OpenCodeClientError?)
    case errorDismissed
    /// A task was made or imported.
    case tasksAdded
  }

  @Dependency(\.boardClient) var board
  @Dependency(\.registeredProjects) var registry
  @Dependency(\.continuousClock) var clock
  @Dependency(\.haptics) var haptics

  nonisolated private enum CancelID { case tasks, projects, flags, poll }

  var body: some Reducer<State, Action> {
    Reduce { state, action in
      switch action {
      case .appeared:
        let server = state.server
        return .merge(
          readTasks(state), readProjects(state),
          .request({ [board] () throws(OpenCodeClientError) in try await board.flags(server) }, Action.flagsLoaded)
            .cancellable(id: CancelID.flags, cancelInFlight: true)
        )

      case .disappeared:
        return .merge(
          .cancel(id: CancelID.tasks), .cancel(id: CancelID.projects),
          .cancel(id: CancelID.flags), .cancel(id: CancelID.poll)
        )

      case .refreshRequested:
        return .merge(readTasks(state), readProjects(state))

      case .polled, .tasksAdded:
        return readTasks(state)

      case let .tasksLoaded(.success(tasks)):
        state.hasLoaded = true
        state.isUnsupported = false
        state.loadError = nil
        if state.tasks != tasks { state.tasks = tasks }
        if state.column == nil { state.column = BoardColumn.start(tasks) }
        return poll(state)

      case let .tasksLoaded(.failure(error)):
        if error.isUnsupported {
          state.isUnsupported = true
          state.loadError = nil
          return .cancel(id: CancelID.poll)
        }
        if !state.hasLoaded { state.loadError = error.summary("Couldn’t load tasks") }
        return poll(state)

      case let .projectsLoaded(result):
        state.directory.read(result)
        if let id = state.projectID, state.directory.registry != .unread, !state.directory.choices.contains(where: { $0.id == id }) {
          state.projectID = nil
        }
        return .none

      case let .flagsLoaded(.success(flags)):
        state.flags = flags
        return .none

      case .flagsLoaded(.failure):
        return .none

      case let .columnPicked(column):
        state.column = column
        return .none

      case let .projectPicked(id):
        state.projectID = id
        return .none

      case let .startTapped(id, run):
        return act(on: id, &state, failure: "Couldn’t start the task", haptic: .confirm) { [board, server = state.server] () throws(OpenCodeClientError) in
          try await board.start(server, id, run)
        }

      case let .primaryTapped(id):
        guard let task = state.tasks.first(where: { $0.id == id }), let action = task.primaryAction else { return .none }
        let server = state.server
        switch action {
        // Start asks how to run first.
        case .start: return .none
        case .retry:
          return act(on: id, &state, failure: "Couldn’t retry the task", haptic: .confirm) { [board] () throws(OpenCodeClientError) in
            try await board.start(server, id, nil)
          }
        case .approvePlan:
          return act(on: id, &state, failure: "Couldn’t approve the plan", haptic: .confirm) { [board] () throws(OpenCodeClientError) in
            try await board.approve(server, id)
          }
        case .publish:
          return act(on: id, &state, failure: "Couldn’t publish the task", haptic: .confirm) { [board] () throws(OpenCodeClientError) in
            try await board.approve(server, id)
          }
        case .stop:
          return act(on: id, &state, failure: "Couldn’t stop the task", haptic: .cancel) { [board] () throws(OpenCodeClientError) in
            try await board.stop(server, id)
          }
        }

      case let .deleteTapped(id):
        guard let task = state.tasks.first(where: { $0.id == id }), task.canDelete, !state.busyIDs.contains(id) else { return .none }
        state.pendingDeletion = task
        return .none

      case .deleteCancelled:
        state.pendingDeletion = nil
        return .none

      case .deleteConfirmed:
        guard let id = state.pendingDeletion?.id else { return .none }
        state.pendingDeletion = nil
        return act(on: id, &state, failure: "Couldn’t delete the task", haptic: .confirm) { [board, server = state.server] () throws(OpenCodeClientError) in
          try await board.delete(server, id)
        }

      case let .actionFinished(id, failure, error):
        state.busyIDs.remove(id)
        if let error {
          state.actionError = error.summary(failure)
          haptics.play(.error)
        }
        return readTasks(state)

      case .errorDismissed:
        state.actionError = nil
        return .none
      }
    }
  }

  private func readTasks(_ state: State) -> Effect<Action> {
    let server = state.server
    return .merge(
      .cancel(id: CancelID.poll),
      .request({ [board] () throws(OpenCodeClientError) in try await board.tasks(server) }, Action.tasksLoaded)
        .cancellable(id: CancelID.tasks, cancelInFlight: true)
    )
  }

  private func readProjects(_ state: State) -> Effect<Action> {
    let server = state.server
    return .request({ [registry] () throws(OpenCodeClientError) in try await registry.projects(server) }, Action.projectsLoaded)
      .cancellable(id: CancelID.projects, cancelInFlight: true)
  }

  private func poll(_ state: State) -> Effect<Action> {
    let interval = state.pollInterval
    return .run { [clock] send in
      try await clock.sleep(for: interval)
      await send(.polled)
    }
    .cancellable(id: CancelID.poll, cancelInFlight: true)
  }

  private func act(
    on id: String, _ state: inout State, failure: String, haptic: Haptic,
    _ work: @escaping @Sendable () async throws(OpenCodeClientError) -> Void
  ) -> Effect<Action> {
    guard state.busyIDs.insert(id).inserted else { return .none }
    state.actionError = nil
    haptics.play(haptic)
    return .run { send in
      do throws(OpenCodeClientError) {
        try await work()
        await send(.actionFinished(taskID: id, failure: failure, nil))
      } catch {
        await send(.actionFinished(taskID: id, failure: failure, error))
      }
    }
  }
}
