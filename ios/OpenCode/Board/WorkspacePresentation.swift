import ComposableArchitecture
import SwiftUI

/// What Home does for the board, the wiki and the projects.
nonisolated enum WorkspaceAction: Equatable, Sendable {
  case opened
  case closed
  case sessionOpened(String)
  /// A new session in a folder.
  case newSessionTapped(directory: String)
}

extension HomeFeature.State {
  var showsWorkspaceRow: Bool { ExperimentalFeature.board.isActive(boardSwitch) }
}

extension HomeFeature {
  func reduceWorkspace(into state: inout State, action: WorkspaceAction) -> Effect<Action> {
    switch action {
    case .opened:
      state.isWorkspaceShown = true
      return .none

    case .closed:
      state.isWorkspaceShown = false
      return .none

    case let .sessionOpened(id):
      state.isWorkspaceShown = false
      state.drawerCloseRequests += 1
      return openSessionLink(id, into: &state)

    case let .newSessionTapped(directory):
      state.isWorkspaceShown = false
      state.drawerCloseRequests += 1
      state.leaveCatchUp()
      state.sessionDetail = state.makeDraft(directory: directory, reason: "you started a session on a project")
      return .none
    }
  }
}

/// A sheet, not a cover: a cover takes Home off screen, which would end the
/// session's tasks (a call's start, its refresh) beneath it.
struct WorkspacePresentation: ViewModifier {
  let store: StoreOf<HomeFeature>

  func body(content: Content) -> some View {
    content.sheet(
      isPresented: Binding(get: { store.isWorkspaceShown }, set: { if !$0, store.isWorkspaceShown { store.send(.workspace(.closed)) } })
    ) {
      WorkspaceView(
        server: store.server, projects: store.state.projectsByRecency,
        openSession: { store.send(.workspace(.sessionOpened($0))) },
        newSession: { store.send(.workspace(.newSessionTapped(directory: $0))) },
        close: { store.send(.workspace(.closed)) }
      )
      .presentationSizing(.page)
    }
  }
}
