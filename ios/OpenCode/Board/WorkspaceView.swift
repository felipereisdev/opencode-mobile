import SwiftUI

/// The pages of the workspace.
nonisolated enum WorkspaceTab: String, Equatable, Hashable, Sendable { case board, wiki, projects }

/// The board, the wiki and the projects of the server, over the drawer and
/// the session, which stay as they were.
struct WorkspaceView: View {
  let server: OpenCodeServer
  let projects: [OpenCodeProject]
  let openSession: (String) -> Void
  let newSession: (String) -> Void
  let close: () -> Void
  @State private var tab: WorkspaceTab

  init(
    server: OpenCodeServer, projects: [OpenCodeProject], tab: WorkspaceTab = .board,
    openSession: @escaping (String) -> Void, newSession: @escaping (String) -> Void, close: @escaping () -> Void
  ) {
    self.server = server
    self.projects = projects
    self.openSession = openSession
    self.newSession = newSession
    self.close = close
    _tab = State(initialValue: tab)
  }

  var body: some View {
    TabView(selection: $tab) {
      Tab("Board", systemImage: "rectangle.split.3x1", value: WorkspaceTab.board) {
        page { BoardView(server: server, projects: projects, openSession: openSession, openProjects: { tab = .projects }) }
      }
      Tab("Wiki", systemImage: "book.closed", value: WorkspaceTab.wiki) {
        page { WikiView(server: server, projects: projects, openSession: openSession, openProjects: { tab = .projects }) }
      }
      Tab("Projects", systemImage: "folder", value: WorkspaceTab.projects) {
        page { ProjectsView(server: server, newSession: newSession) }
      }
    }
    .accessibilityIdentifier("workspace")
  }

  private func page(@ViewBuilder _ content: () -> some View) -> some View {
    NavigationStack {
      content().toolbar {
        ToolbarItem(placement: .cancellationAction) {
          Button("Close", systemImage: "xmark", action: close).accessibilityIdentifier("workspace-close")
        }
      }
    }
  }
}
