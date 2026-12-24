import ComposableArchitecture
import Foundation

/// The projects registered on the server (`/api/experimental/registered-project`).
nonisolated struct RegisteredProjectClient: Sendable {
  var projects: @Sendable (_ server: OpenCodeServer) async throws(OpenCodeClientError) -> [RegisteredProject] = { _ in [] }
  var create: @Sendable (_ server: OpenCodeServer, _ input: RegisteredProjectInput) async throws(OpenCodeClientError) -> RegisteredProject = { _, _ throws(OpenCodeClientError) in throw .notStubbed }
  var update: @Sendable (_ server: OpenCodeServer, _ id: String, _ input: RegisteredProjectInput) async throws(OpenCodeClientError) -> RegisteredProject = { _, _, _ throws(OpenCodeClientError) in throw .notStubbed }
  var delete: @Sendable (_ server: OpenCodeServer, _ id: String) async throws(OpenCodeClientError) -> Void = { _, _ in }
  var inspect: @Sendable (_ server: OpenCodeServer, _ directory: String) async throws(OpenCodeClientError) -> RepositoryInspection = { _, _ throws(OpenCodeClientError) in throw .notStubbed }
  /// The folder that holds every repository of the project, for a session
  /// that works on them all.
  var folder: @Sendable (_ server: OpenCodeServer, _ id: String) async throws(OpenCodeClientError) -> String = { _, _ throws(OpenCodeClientError) in throw .notStubbed }
}

nonisolated extension DependencyValues {
  var registeredProjects: RegisteredProjectClient {
    get { self[RegisteredProjectClient.self] }
    set { self[RegisteredProjectClient.self] = newValue }
  }
}

nonisolated extension RegisteredProjectClient: DependencyKey {
  private static let base = "/api/experimental/registered-project"
  private struct Folder: Decodable, Sendable { var directory: String }

  static let testValue = Self()

  static let liveValue = Self(
    projects: { server throws(OpenCodeClientError) in
      try await OpenCodeClient.featureList(base, server: server)
    },
    create: { server, input throws(OpenCodeClientError) in
      try await OpenCodeClient.data("POST", base, body: OpenCodeClient.encodedBody(input, describing: "project"), timeout: 45, server: server)
    },
    update: { server, id, input throws(OpenCodeClientError) in
      try await OpenCodeClient.data("PATCH", "\(base)/\(OpenCodeClient.component(id))", body: OpenCodeClient.encodedBody(input, describing: "project"), timeout: 45, server: server)
    },
    delete: { server, id throws(OpenCodeClientError) in
      try await OpenCodeClient.act("DELETE", "\(base)/\(OpenCodeClient.component(id))", server: server)
    },
    inspect: { server, directory throws(OpenCodeClientError) in
      try await OpenCodeClient.data("GET", "\(base)/inspect", query: [URLQueryItem(name: "directory", value: directory)], timeout: 30, server: server)
    },
    folder: { server, id throws(OpenCodeClientError) in
      let folder: Folder = try await OpenCodeClient.data("POST", "\(base)/\(OpenCodeClient.component(id))/folder", timeout: 45, server: server)
      return folder.directory
    }
  )
}

nonisolated extension RegisteredProjectClient {
  /// The folder a session on the project works in: its repository's, or the
  /// one the server makes to hold several.
  func sessionFolder(_ server: OpenCodeServer, _ project: RegisteredProject) async throws(OpenCodeClientError) -> String {
    if project.repositories.count == 1, let only = project.repositories.first { return only.directory }
    return try await folder(server, project.id)
  }
}
