import Foundation

/// A page of a project's wiki, which agents search and read
/// (`/api/experimental/wiki`).
nonisolated struct WikiPageSummary: Codable, Equatable, Identifiable, Sendable {
  var id: String
  var projectID: String
  var slug: String
  var title: String
  var summary: String
  var version: Int
  var time: RecordTime
}

nonisolated struct WikiPage: Codable, Equatable, Identifiable, Sendable {
  var id: String
  var projectID: String
  var slug: String
  var title: String
  var summary: String
  var version: Int
  var time: RecordTime
  var content: String
}

/// What a page said before a change replaced it or a deletion removed it.
nonisolated struct WikiVersion: Codable, Equatable, Identifiable, Sendable {
  struct Time: Codable, Equatable, Sendable { var replaced: Double }
  var id: String
  var pageID: String
  var slug: String
  var title: String
  var summary: String
  var content: String
  var version: Int
  var time: Time
  var replacedAt: Date { Date(timeIntervalSince1970: time.replaced / 1_000) }
}

nonisolated struct WikiSearchHit: Codable, Equatable, Identifiable, Sendable {
  var slug: String
  var title: String
  var summary: String
  var section: String?
  var snippet: String
  var id: String { slug }
}

nonisolated struct WikiProposal: Codable, Equatable, Identifiable, Sendable {
  enum Kind: String, Codable, Sendable { case create, update, delete }
  enum Status: String, Codable, Sendable { case pending, accepted, rejected }
  enum Author: String, Codable, Sendable { case agent, user }
  struct Decision: Codable, Equatable, Sendable {
    enum Author: String, Codable, Sendable { case user, jev }
    var by: Author
    /// On a pending proposal, why Jev left it to the person.
    var detail: String?
  }

  var id: String
  var kind: Kind
  var pageID: String?
  var slug: String
  var title: String
  var summary: String
  var content: String
  var baseVersion: Int?
  var rationale: String
  var status: Status
  var author: Author
  var sessionID: String?
  var taskID: String?
  var decision: Decision?
  var time: RecordTime
}

/// The last reading of a whole project for its wiki.
nonisolated struct WikiScan: Codable, Equatable, Sendable {
  enum State: String, Codable, Sendable { case running, done, failed }
  var state: State
  var sessionID: String
  var proposals: Int
  var summary: String?
  var error: String?
}

nonisolated struct WikiSettings: Codable, Equatable, Sendable {
  /// Jev accepts or rejects proposals while the board's key is saved.
  var autoCurate: Bool
}

nonisolated struct NewWikiPage: Encodable, Equatable, Sendable {
  /// Made from the title when nil.
  var slug: String?
  var title: String
  var summary: String
  var content: String
}

nonisolated struct WikiPageChange: Encodable, Equatable, Sendable {
  var title: String
  var summary: String
  var content: String
  /// The version the edit started from; a page changed since is refused.
  var baseVersion: Int
}
