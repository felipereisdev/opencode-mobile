import ComposableArchitecture
import Foundation

/// The board, the wiki and the projects have no server events, so each page
/// reads again after a while, while it's on screen.
nonisolated enum WorkspacePolling {
  static let boardActive: Duration = .milliseconds(1_500)
  static let boardIdle: Duration = .seconds(5)
  static let taskThread: Duration = .seconds(4)
  static let wiki: Duration = .seconds(10)
  static let wikiScanning: Duration = .seconds(3)
  static let projects: Duration = .seconds(5)
}

nonisolated extension Effect {
  /// One client call as an action, whichever way it ends.
  static func request<Value: Sendable>(
    _ work: @escaping @Sendable () async throws(OpenCodeClientError) -> Value,
    _ action: @escaping @Sendable (Result<Value, OpenCodeClientError>) -> Action
  ) -> Self where Action: Sendable {
    .run { send in
      do throws(OpenCodeClientError) {
        await send(action(.success(try await work())))
      } catch {
        // Leaving the page isn't a failure to report.
        guard !Task.isCancelled else { return }
        await send(action(.failure(error)))
      }
    }
  }
}

nonisolated extension OpenCodeClientError {
  /// “Couldn’t start the task. The branch already exists.”: what failed, and
  /// the server's reason when it gave one.
  func summary(_ failure: String) -> String {
    guard let detail = ServerConnectionNotice.sanitizedDetail(explanation) else { return failure }
    return "\(failure). \(detail)"
  }
}
