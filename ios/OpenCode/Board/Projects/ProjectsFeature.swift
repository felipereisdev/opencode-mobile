import ComposableArchitecture
import Foundation

/// The projects registered on the server.
@Reducer
struct ProjectsFeature {
  @ObservableState
  struct State: Equatable {
    var server: OpenCodeServer
    var projects: [RegisteredProject]?
    var isUnsupported = false
    var loadError: String?
    var busyIDs: Set<String> = []
    var pendingRemoval: RegisteredProject?
    var error: String?
    /// The project whose session folder is being made.
    var openingID: String?
    /// The folder to start a session in.
    var openedFolder: String?

    init(server: OpenCodeServer) { self.server = server }
  }

  enum Action: Equatable, Sendable {
    case appeared
    case disappeared
    case polled
    case loaded(Result<[RegisteredProject], OpenCodeClientError>)
    case removeTapped(RegisteredProject)
    case removeCancelled
    case removeConfirmed
    case removed(id: String, OpenCodeClientError?)
    case newSessionTapped(RegisteredProject)
    case folderOpened(Result<String, OpenCodeClientError>)
    case errorDismissed
  }

  @Dependency(\.registeredProjects) var registry
  @Dependency(\.continuousClock) var clock
  @Dependency(\.haptics) var haptics

  nonisolated private enum CancelID { case list, poll }

  var body: some Reducer<State, Action> {
    Reduce { state, action in
      let server = state.server
      switch action {
      case .appeared, .polled:
        return read(server)

      case .disappeared:
        return .merge(.cancel(id: CancelID.list), .cancel(id: CancelID.poll))

      case let .loaded(result):
        switch result {
        case let .success(projects):
          if state.projects != projects { state.projects = projects }
          state.loadError = nil
          state.isUnsupported = false
        case let .failure(error) where error.isUnsupported:
          state.isUnsupported = true
          return .cancel(id: CancelID.poll)
        case let .failure(error):
          if state.projects == nil { state.loadError = error.summary("Couldn’t load the projects") }
        }
        return .run { [clock] send in
          try await clock.sleep(for: WorkspacePolling.projects)
          await send(.polled)
        }
        .cancellable(id: CancelID.poll, cancelInFlight: true)

      case let .removeTapped(project):
        state.pendingRemoval = project
        return .none

      case .removeCancelled:
        state.pendingRemoval = nil
        return .none

      case .removeConfirmed:
        guard let id = state.pendingRemoval?.id else { return .none }
        state.pendingRemoval = nil
        guard state.busyIDs.insert(id).inserted else { return .none }
        state.error = nil
        haptics.play(.confirm)
        return .run { [registry] send in
          do throws(OpenCodeClientError) {
            try await registry.delete(server, id)
            await send(.removed(id: id, nil))
          } catch {
            await send(.removed(id: id, error))
          }
        }

      case let .removed(id, error):
        state.busyIDs.remove(id)
        if let error {
          state.error = error.summary("Couldn’t remove the project")
          haptics.play(.error)
        } else {
          state.projects?.removeAll { $0.id == id }
        }
        return read(server)

      case let .newSessionTapped(project):
        guard state.openingID == nil else { return .none }
        state.openingID = project.id
        state.error = nil
        return .request({ [registry] () throws(OpenCodeClientError) in try await registry.sessionFolder(server, project) }, Action.folderOpened)

      case let .folderOpened(result):
        state.openingID = nil
        switch result {
        case let .success(directory): state.openedFolder = directory
        case let .failure(error):
          state.error = error.summary("Couldn’t open the project")
          haptics.play(.error)
        }
        return .none

      case .errorDismissed:
        state.error = nil
        return .none
      }
    }
  }

  private func read(_ server: OpenCodeServer) -> Effect<Action> {
    .merge(
      .cancel(id: CancelID.poll),
      .request({ [registry] () throws(OpenCodeClientError) in try await registry.projects(server) }, Action.loaded)
        .cancellable(id: CancelID.list, cancelInFlight: true)
    )
  }
}
