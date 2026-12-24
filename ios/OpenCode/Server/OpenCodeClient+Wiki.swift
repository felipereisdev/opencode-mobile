import ComposableArchitecture
import Foundation

/// A project's wiki (`/api/experimental/wiki`). `projectID` is the registered
/// project's ID, or a checkout's `OpenCodeProject.id` on a server that
/// registers none.
nonisolated struct WikiClient: Sendable {
  var pages: @Sendable (_ server: OpenCodeServer, _ projectID: String) async throws(OpenCodeClientError) -> [WikiPageSummary] = { _, _ in [] }
  var page: @Sendable (_ server: OpenCodeServer, _ projectID: String, _ slug: String) async throws(OpenCodeClientError) -> WikiPage = { _, _, _ throws(OpenCodeClientError) in throw .notStubbed }
  var create: @Sendable (_ server: OpenCodeServer, _ projectID: String, _ page: NewWikiPage) async throws(OpenCodeClientError) -> WikiPage = { _, _, _ throws(OpenCodeClientError) in throw .notStubbed }
  /// A page changed since `baseVersion` is refused with a 400 that says so.
  var update: @Sendable (_ server: OpenCodeServer, _ projectID: String, _ slug: String, _ change: WikiPageChange) async throws(OpenCodeClientError) -> WikiPage = { _, _, _, _ throws(OpenCodeClientError) in throw .notStubbed }
  var delete: @Sendable (_ server: OpenCodeServer, _ projectID: String, _ slug: String) async throws(OpenCodeClientError) -> Void = { _, _, _ in }
  var search: @Sendable (_ server: OpenCodeServer, _ projectID: String, _ query: String) async throws(OpenCodeClientError) -> [WikiSearchHit] = { _, _, _ in [] }
  var versions: @Sendable (_ server: OpenCodeServer, _ projectID: String, _ slug: String) async throws(OpenCodeClientError) -> [WikiVersion] = { _, _, _ in [] }
  var deleted: @Sendable (_ server: OpenCodeServer, _ projectID: String) async throws(OpenCodeClientError) -> [WikiVersion] = { _, _ in [] }
  var restore: @Sendable (_ server: OpenCodeServer, _ projectID: String, _ versionID: String) async throws(OpenCodeClientError) -> Void = { _, _, _ in }
  var proposals: @Sendable (_ server: OpenCodeServer, _ projectID: String) async throws(OpenCodeClientError) -> [WikiProposal] = { _, _ in [] }
  var accept: @Sendable (_ server: OpenCodeServer, _ projectID: String, _ proposalID: String) async throws(OpenCodeClientError) -> Void = { _, _, _ in }
  var reject: @Sendable (_ server: OpenCodeServer, _ projectID: String, _ proposalID: String) async throws(OpenCodeClientError) -> Void = { _, _, _ in }
  /// The last scan, nil before the first.
  var scan: @Sendable (_ server: OpenCodeServer, _ projectID: String) async throws(OpenCodeClientError) -> WikiScan? = { _, _ in nil }
  var startScan: @Sendable (_ server: OpenCodeServer, _ projectID: String) async throws(OpenCodeClientError) -> WikiScan = { _, _ throws(OpenCodeClientError) in throw .notStubbed }
  var settings: @Sendable (_ server: OpenCodeServer) async throws(OpenCodeClientError) -> WikiSettings = { _ in WikiSettings(autoCurate: true) }
  var updateSettings: @Sendable (_ server: OpenCodeServer, _ settings: WikiSettings) async throws(OpenCodeClientError) -> WikiSettings = { _, settings in settings }
}

nonisolated extension DependencyValues {
  var wikiClient: WikiClient {
    get { self[WikiClient.self] }
    set { self[WikiClient.self] = newValue }
  }
}

nonisolated extension WikiClient: DependencyKey {
  static let searchLimit = 10
  private static let base = "/api/experimental/wiki"

  private static func path(_ projectID: String, _ rest: String) -> String {
    "\(base)/\(OpenCodeClient.component(projectID))\(rest)"
  }

  private static func pagePath(_ projectID: String, _ slug: String, _ rest: String = "") -> String {
    path(projectID, "/page/\(OpenCodeClient.component(slug))\(rest)")
  }

  static let testValue = Self()

  static let liveValue = Self(
    pages: { server, project throws(OpenCodeClientError) in
      try await OpenCodeClient.featureList(path(project, "/page"), server: server)
    },
    page: { server, project, slug throws(OpenCodeClientError) in
      try await OpenCodeClient.data("GET", pagePath(project, slug), server: server)
    },
    create: { server, project, page throws(OpenCodeClientError) in
      try await OpenCodeClient.data("POST", path(project, "/page"), body: OpenCodeClient.encodedBody(page, describing: "page"), timeout: 30, server: server)
    },
    update: { server, project, slug, change throws(OpenCodeClientError) in
      try await OpenCodeClient.data("PATCH", pagePath(project, slug), body: OpenCodeClient.encodedBody(change, describing: "page"), timeout: 30, server: server)
    },
    delete: { server, project, slug throws(OpenCodeClientError) in
      try await OpenCodeClient.act("DELETE", pagePath(project, slug), server: server)
    },
    search: { server, project, query throws(OpenCodeClientError) in
      try await OpenCodeClient.data("GET", path(project, "/search"), query: [
        URLQueryItem(name: "query", value: query), URLQueryItem(name: "limit", value: String(searchLimit)),
      ], server: server)
    },
    versions: { server, project, slug throws(OpenCodeClientError) in
      try await OpenCodeClient.data("GET", pagePath(project, slug, "/version"), server: server)
    },
    deleted: { server, project throws(OpenCodeClientError) in
      try await OpenCodeClient.data("GET", path(project, "/deleted"), server: server)
    },
    restore: { server, project, version throws(OpenCodeClientError) in
      try await OpenCodeClient.act("POST", path(project, "/version/\(OpenCodeClient.component(version))/restore"), server: server)
    },
    proposals: { server, project throws(OpenCodeClientError) in
      try await OpenCodeClient.data("GET", path(project, "/proposal"), server: server)
    },
    accept: { server, project, proposal throws(OpenCodeClientError) in
      try await OpenCodeClient.act("POST", path(project, "/proposal/\(OpenCodeClient.component(proposal))/accept"), server: server)
    },
    reject: { server, project, proposal throws(OpenCodeClientError) in
      try await OpenCodeClient.act("POST", path(project, "/proposal/\(OpenCodeClient.component(proposal))/reject"), body: OpenCodeClient.emptyJSONObject, server: server)
    },
    scan: { server, project throws(OpenCodeClientError) in
      try await OpenCodeClient.data("GET", path(project, "/scan"), server: server)
    },
    startScan: { server, project throws(OpenCodeClientError) in
      try await OpenCodeClient.data("POST", path(project, "/scan"), timeout: 30, server: server)
    },
    settings: { server throws(OpenCodeClientError) in
      try await OpenCodeClient.featureList("\(base)/settings", server: server)
    },
    updateSettings: { server, settings throws(OpenCodeClientError) in
      try await OpenCodeClient.data("PATCH", "\(base)/settings", body: OpenCodeClient.encodedBody(settings, describing: "setting"), server: server)
    }
  )
}
