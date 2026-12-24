import Foundation

/// A project a task, an import or a wiki can be of: a registered one, or, on
/// a server that registers none, one of its checkouts.
nonisolated struct ProjectChoice: Equatable, Hashable, Identifiable, Sendable {
  struct Repository: Equatable, Hashable, Sendable {
    var directory: String
    var projectID: String
    var name: String
  }

  /// Nil for a checkout no project registers.
  var registeredID: String?
  var name: String
  var repositories: [Repository]
  /// Its task provider, besides its repositories.
  var tracker: HostedProject?

  var id: String { registeredID ?? directory }
  /// Its first repository's folder.
  var directory: String { repositories.first?.directory ?? "" }
  /// Its wiki's ID: the registered project's, else its first repository's checkout ID.
  var wikiID: String { registeredID ?? repositories.first?.projectID ?? "" }

  init(_ project: RegisteredProject) {
    registeredID = project.id
    name = project.name
    repositories = project.repositories.map { .init(directory: $0.directory, projectID: $0.projectID, name: $0.name) }
    tracker = project.tracker
  }

  init(_ project: OpenCodeProject) {
    name = project.name
    repositories = [.init(directory: project.directory, projectID: project.id, name: ServerPath.name(of: project.directory))]
  }
}

/// The projects the server registers and, for one that registers none, the
/// checkouts it has sessions in.
nonisolated struct ProjectDirectory: Equatable, Sendable {
  enum Registry: Equatable, Sendable {
    case unread
    case registered([RegisteredProject])
    case unsupported
  }

  var registry = Registry.unread
  /// Home's projects, the one used last first.
  var used: [OpenCodeProject] = []

  var registered: [RegisteredProject] {
    if case let .registered(projects) = registry { return projects }
    return []
  }

  var choices: [ProjectChoice] {
    switch registry {
    case .unread: []
    case let .registered(projects): projects.map(ProjectChoice.init)
    case .unsupported: used.filter { !$0.isHomeFolder }.map(ProjectChoice.init)
    }
  }

  /// The project of the checkout used last, else the first.
  var preferred: ProjectChoice? {
    let choices = choices
    for project in used {
      if let match = choices.first(where: { $0.repositories.contains { $0.projectID == project.id } }) { return match }
    }
    return choices.first
  }

  func name(of task: BoardTask) -> String {
    registered.first { $0.id == task.project }?.name
      ?? used.first { $0.id == task.projectID || $0.directory == task.directory }?.name
      ?? ServerPath.name(of: task.directory)
  }

  /// Every project with a wiki of its own: one per registered project, or one
  /// per checkout on a server that registers none.
  var wikis: [ProjectChoice] {
    var seen: Set<String> = []
    return choices.filter { !$0.wikiID.isEmpty && seen.insert($0.wikiID).inserted }
  }

  mutating func read(_ result: Result<[RegisteredProject], OpenCodeClientError>) {
    switch result {
    case let .success(projects): registry = .registered(projects)
    case let .failure(error) where error.isUnsupported: registry = .unsupported
    // What was read stays through a dropped connection.
    case .failure: break
    }
  }
}
