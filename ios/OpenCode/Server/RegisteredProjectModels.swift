import Foundation

/// A repository on a saved git host, or a Jira project, on a saved connection.
nonisolated struct HostedProject: Codable, Equatable, Hashable, Sendable {
  var connectionID: String
  /// `owner/repo`, or a Jira project's key.
  var project: String
}

/// A project registered on the server (`/api/experimental/registered-project`):
/// a name and the repositories that make it up. `OpenCodeProject` is one
/// checkout, found from any folder a session opens.
nonisolated struct RegisteredProject: Codable, Equatable, Identifiable, Sendable {
  struct Repository: Codable, Equatable, Identifiable, Sendable {
    var directory: String
    var projectID: String
    var name: String
    /// The branch tasks start from.
    var base: String?
    /// The repository chosen on a git host; nil follows `origin`.
    var source: HostedProject?
    var id: String { directory }
  }

  var id: String
  var name: String
  var description: String?
  var repositories: [Repository]
  var tracker: HostedProject?
  var models = RoleModels()
  var time: RecordTime
}

nonisolated struct RegisteredProjectInput: Encodable, Equatable, Sendable {
  struct Repository: Encodable, Equatable, Sendable {
    var directory: String
    var base: String?
    /// Kept for a repository that didn't change: the server checks a new one
    /// against its host.
    var source = FieldChange<HostedProject>.keep

    private enum CodingKeys: String, CodingKey { case directory, base, source }

    func encode(to encoder: any Encoder) throws {
      var container = encoder.container(keyedBy: CodingKeys.self)
      try container.encode(directory, forKey: .directory)
      try container.encodeIfPresent(base, forKey: .base)
      try container.encode(source, forKey: .source)
    }
  }

  var name: String?
  var description: String?
  var repositories: [Repository]?
  var tracker = FieldChange<HostedProject>.keep
  var models: RoleModelChange?

  private enum CodingKeys: String, CodingKey { case name, description, repositories, tracker, models }

  func encode(to encoder: any Encoder) throws {
    var container = encoder.container(keyedBy: CodingKeys.self)
    try container.encodeIfPresent(name, forKey: .name)
    try container.encodeIfPresent(description, forKey: .description)
    try container.encodeIfPresent(repositories, forKey: .repositories)
    try container.encode(tracker, forKey: .tracker)
    try container.encodeIfPresent(models, forKey: .models)
  }
}

/// What a folder holds, read before it's registered.
nonisolated struct RepositoryInspection: Codable, Equatable, Sendable {
  var directory: String
  var projectID: String
  var name: String
  var git: Bool
  /// The suggested one first, then the most recently changed.
  var branches: [String]
  var base: String?
  /// The repository `origin` points at, when its host is saved.
  var detected: HostedProject?
}
