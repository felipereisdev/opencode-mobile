import ComposableArchitecture
import Foundation

/// The board's routes (`/api/experimental/task`, `/board`, `/blob`): tasks an
/// agent carries to a pull request, their comments and files, the board's
/// settings, and the git hosts issues come from. A server without them
/// answers its list with 404, which reads as `isUnsupported`.
nonisolated struct BoardClient: Sendable {
  var tasks: @Sendable (_ server: OpenCodeServer) async throws(OpenCodeClientError) -> [BoardTask] = { _ in [] }
  var task: @Sendable (_ server: OpenCodeServer, _ id: String) async throws(OpenCodeClientError) -> BoardTask = { _, _ throws(OpenCodeClientError) in throw .notStubbed }
  var create: @Sendable (_ server: OpenCodeServer, _ task: NewBoardTask) async throws(OpenCodeClientError) -> BoardTask = { _, _ throws(OpenCodeClientError) in throw .notStubbed }
  var update: @Sendable (_ server: OpenCodeServer, _ id: String, _ change: BoardTaskChange) async throws(OpenCodeClientError) -> BoardTask = { _, _, _ throws(OpenCodeClientError) in throw .notStubbed }
  var delete: @Sendable (_ server: OpenCodeServer, _ id: String) async throws(OpenCodeClientError) -> Void = { _, _ in }
  /// `run` nil retries the way it was started before.
  var start: @Sendable (_ server: OpenCodeServer, _ id: String, _ run: BoardTask.Run?) async throws(OpenCodeClientError) -> Void = { _, _, _ in }
  var approve: @Sendable (_ server: OpenCodeServer, _ id: String) async throws(OpenCodeClientError) -> Void = { _, _ in }
  var stop: @Sendable (_ server: OpenCodeServer, _ id: String) async throws(OpenCodeClientError) -> Void = { _, _ in }
  /// Has an agent write the functional description from the task's notes.
  var describe: @Sendable (_ server: OpenCodeServer, _ id: String) async throws(OpenCodeClientError) -> Void = { _, _ in }
  var comments: @Sendable (_ server: OpenCodeServer, _ taskID: String) async throws(OpenCodeClientError) -> [BoardComment] = { _, _ in [] }
  var addComment: @Sendable (_ server: OpenCodeServer, _ taskID: String, _ body: String) async throws(OpenCodeClientError) -> Void = { _, _, _ in }
  var deleteComment: @Sendable (_ server: OpenCodeServer, _ taskID: String, _ id: String) async throws(OpenCodeClientError) -> Void = { _, _, _ in }
  var attachments: @Sendable (_ server: OpenCodeServer, _ taskID: String) async throws(OpenCodeClientError) -> [BoardAttachment] = { _, _ in [] }
  var attach: @Sendable (_ server: OpenCodeServer, _ taskID: String, _ upload: BoardUpload) async throws(OpenCodeClientError) -> Void = { _, _, _ in }
  var deleteAttachment: @Sendable (_ server: OpenCodeServer, _ taskID: String, _ id: String) async throws(OpenCodeClientError) -> Void = { _, _, _ in }
  var upload: @Sendable (_ server: OpenCodeServer, _ data: Data, _ name: String, _ mime: String) async throws(OpenCodeClientError) -> BoardUpload = { _, _, _, _ throws(OpenCodeClientError) in throw .notStubbed }
  var blob: @Sendable (_ server: OpenCodeServer, _ id: String) async throws(OpenCodeClientError) -> Data = { _, _ in Data() }
  var settings: @Sendable (_ server: OpenCodeServer) async throws(OpenCodeClientError) -> BoardSettings = { _ in BoardSettings() }
  var updateSettings: @Sendable (_ server: OpenCodeServer, _ change: BoardSettingsChange) async throws(OpenCodeClientError) -> BoardSettings = { _, _ in BoardSettings() }
  var connections: @Sendable (_ server: OpenCodeServer) async throws(OpenCodeClientError) -> [GitHostConnection] = { _ in [] }
  var addConnection: @Sendable (_ server: OpenCodeServer, _ connection: NewGitHostConnection) async throws(OpenCodeClientError) -> Void = { _, _ in }
  var updateConnection: @Sendable (_ server: OpenCodeServer, _ id: String, _ change: GitHostConnectionChange) async throws(OpenCodeClientError) -> Void = { _, _, _ in }
  var deleteConnection: @Sendable (_ server: OpenCodeServer, _ id: String) async throws(OpenCodeClientError) -> Void = { _, _ in }
  var issues: @Sendable (_ server: OpenCodeServer, _ query: BoardIssueQuery) async throws(OpenCodeClientError) -> BoardIssuePage = { _, _ throws(OpenCodeClientError) in throw .notStubbed }
  var importIssue: @Sendable (_ server: OpenCodeServer, _ issue: BoardIssueImport) async throws(OpenCodeClientError) -> Void = { _, _ in }
  /// The server's feature flags its clients adapt to (`GET /api/experimental/flag`).
  var flags: @Sendable (_ server: OpenCodeServer) async throws(OpenCodeClientError) -> Set<ServerFlag> = { _ in [] }
}

/// Server flags the board and the wiki follow; one the server doesn't list is off.
nonisolated enum ServerFlag: String, CaseIterable, Sendable {
  case importsIssues = "task_import"
  case proactiveWiki = "wiki_proactive"
}

nonisolated extension OpenCodeClientError {
  static let notStubbed = Self(message: "Not stubbed")

  /// The project has no repository to import issues from.
  var isRepositoryMissing: Bool { answer?.tag == "TaskRepositoryError" }
  /// The page, task or project is gone.
  var isNotFound: Bool { statusCode == 404 && answer != nil }

  /// The refusal in the server's words, which say what to fix.
  var explanation: String { answer?.message ?? message }
}

nonisolated extension DependencyValues {
  var boardClient: BoardClient {
    get { self[BoardClient.self] }
    set { self[BoardClient.self] = newValue }
  }
}

nonisolated extension OpenCodeClient {
  /// A request whose answer is `{"data": …}`, as every route here gives.
  @concurrent
  static func data<Value: Decodable & Sendable>(
    _ method: String, _ path: String, query: [URLQueryItem] = [], body: Data? = nil,
    timeout: TimeInterval = 15, server: OpenCodeServer
  ) async throws(OpenCodeClientError) -> Value {
    let payload: DataPayload<Value> = try await request(
      path: path, query: query, method: method, body: body, timeout: timeout, server: server
    )
    return payload.data
  }

  /// A list only servers with the feature have: without it, `isUnsupported`.
  @concurrent
  static func featureList<Value: Decodable & Sendable>(
    _ path: String, query: [URLQueryItem] = [], server: OpenCodeServer
  ) async throws(OpenCodeClientError) -> Value {
    do throws(OpenCodeClientError) {
      return try await data("GET", path, query: query, server: server)
    } catch var error {
      if let status = error.statusCode, [404, 405, 501].contains(status) { error.isUnsupported = true }
      throw error
    }
  }

  @concurrent
  static func act(
    _ method: String, _ path: String, body: Data? = nil, timeout: TimeInterval = 30, server: OpenCodeServer
  ) async throws(OpenCodeClientError) {
    _ = try await perform(path: path, method: method, body: body, timeout: timeout, server: server)
  }

  /// An ID as one path component.
  static func component(_ id: String) -> String {
    id.addingPercentEncoding(withAllowedCharacters: .alphanumerics.union(CharacterSet(charactersIn: "-._~"))) ?? id
  }
}

nonisolated extension BoardClient: DependencyKey {
  private static let taskPath = "/api/experimental/task"
  private static let boardPath = "/api/experimental/board"
  private static let blobPath = "/api/experimental/blob"

  private static func path(_ id: String, _ rest: String = "") -> String {
    "\(taskPath)/\(OpenCodeClient.component(id))\(rest)"
  }

  private struct Blob: Decodable, Sendable {
    var id: String
    var mime: String?
  }

  private struct Run: Encodable { var run: BoardTask.Run? }
  private struct CommentBody: Encodable { var body: String }

  static let testValue = Self()

  static let liveValue = Self(
    tasks: { server throws(OpenCodeClientError) in
      try await OpenCodeClient.featureList(taskPath, server: server)
    },
    task: { server, id throws(OpenCodeClientError) in
      try await OpenCodeClient.data("GET", path(id), server: server)
    },
    create: { server, task throws(OpenCodeClientError) in
      try await OpenCodeClient.data("POST", taskPath, body: OpenCodeClient.encodedBody(task, describing: "task"), timeout: 30, server: server)
    },
    update: { server, id, change throws(OpenCodeClientError) in
      try await OpenCodeClient.data("PATCH", path(id), body: OpenCodeClient.encodedBody(change, describing: "task"), timeout: 30, server: server)
    },
    delete: { server, id throws(OpenCodeClientError) in
      try await OpenCodeClient.act("DELETE", path(id), server: server)
    },
    start: { server, id, run throws(OpenCodeClientError) in
      try await OpenCodeClient.act("POST", path(id, "/start"), body: OpenCodeClient.encodedBody(Run(run: run)), server: server)
    },
    approve: { server, id throws(OpenCodeClientError) in
      try await OpenCodeClient.act("POST", path(id, "/approve"), server: server)
    },
    stop: { server, id throws(OpenCodeClientError) in
      try await OpenCodeClient.act("POST", path(id, "/stop"), server: server)
    },
    describe: { server, id throws(OpenCodeClientError) in
      try await OpenCodeClient.act("POST", path(id, "/describe"), server: server)
    },
    comments: { server, id throws(OpenCodeClientError) in
      try await OpenCodeClient.data("GET", path(id, "/comment"), server: server)
    },
    addComment: { server, id, body throws(OpenCodeClientError) in
      try await OpenCodeClient.act("POST", path(id, "/comment"), body: OpenCodeClient.encodedBody(CommentBody(body: body), describing: "comment"), server: server)
    },
    deleteComment: { server, id, comment throws(OpenCodeClientError) in
      try await OpenCodeClient.act("DELETE", path(id, "/comment/\(OpenCodeClient.component(comment))"), server: server)
    },
    attachments: { server, id throws(OpenCodeClientError) in
      try await OpenCodeClient.data("GET", path(id, "/attachment"), server: server)
    },
    attach: { server, id, upload throws(OpenCodeClientError) in
      try await OpenCodeClient.act("POST", path(id, "/attachment"), body: OpenCodeClient.encodedBody(upload, describing: "attachment"), server: server)
    },
    deleteAttachment: { server, id, attachment throws(OpenCodeClientError) in
      try await OpenCodeClient.act("DELETE", path(id, "/attachment/\(OpenCodeClient.component(attachment))"), server: server)
    },
    upload: { server, data, name, mime throws(OpenCodeClientError) in
      let response = try await OpenCodeClient.perform(
        path: blobPath, query: [URLQueryItem(name: "name", value: name)], method: "POST",
        body: data, contentType: mime, timeout: 120, server: server
      )
      let blob: OpenCodeClient.DataPayload<Blob> = try OpenCodeClient.decoded(from: response)
      return BoardUpload(blobID: blob.data.id, name: name, mime: mime)
    },
    blob: { server, id throws(OpenCodeClientError) in
      try await OpenCodeClient.perform(path: "\(blobPath)/\(OpenCodeClient.component(id))/content", timeout: 60, server: server).data
    },
    settings: { server throws(OpenCodeClientError) in
      try await OpenCodeClient.featureList("\(boardPath)/settings", server: server)
    },
    updateSettings: { server, change throws(OpenCodeClientError) in
      try await OpenCodeClient.data("PATCH", "\(boardPath)/settings", body: OpenCodeClient.encodedBody(change, describing: "setting"), timeout: 30, server: server)
    },
    connections: { server throws(OpenCodeClientError) in
      try await OpenCodeClient.featureList("\(boardPath)/git-host", server: server)
    },
    addConnection: { server, connection throws(OpenCodeClientError) in
      try await OpenCodeClient.act("POST", "\(boardPath)/git-host", body: OpenCodeClient.encodedBody(connection, describing: "connection"), timeout: 45, server: server)
    },
    updateConnection: { server, id, change throws(OpenCodeClientError) in
      try await OpenCodeClient.act("PATCH", "\(boardPath)/git-host/\(OpenCodeClient.component(id))", body: OpenCodeClient.encodedBody(change, describing: "connection"), timeout: 45, server: server)
    },
    deleteConnection: { server, id throws(OpenCodeClientError) in
      try await OpenCodeClient.act("DELETE", "\(boardPath)/git-host/\(OpenCodeClient.component(id))", server: server)
    },
    issues: { server, query throws(OpenCodeClientError) in
      try await OpenCodeClient.data("GET", "\(boardPath)/issue", query: query.items, timeout: 45, server: server)
    },
    importIssue: { server, issue throws(OpenCodeClientError) in
      // Copies the issue's comments, images and files before it answers.
      try await OpenCodeClient.act("POST", "\(boardPath)/issue/import", body: OpenCodeClient.encodedBody(issue, describing: "issue"), timeout: 600, server: server)
    },
    flags: { server throws(OpenCodeClientError) in
      let flags: [String: Bool] = try await OpenCodeClient.featureList("/api/experimental/flag", server: server)
      return Set(ServerFlag.allCases.filter { flags[$0.rawValue] == true })
    }
  )
}
