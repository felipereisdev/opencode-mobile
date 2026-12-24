import Foundation

/// A change to a field the server treats three ways: absent keeps it, `null`
/// clears it, a value replaces it (`PATCH` bodies of the board, projects and
/// settings routes).
nonisolated enum FieldChange<Value: Codable & Equatable & Sendable>: Equatable, Sendable {
  case keep
  case clear
  case set(Value)

  init(_ value: Value?) { self = value.map(Self.set) ?? .clear }
}

nonisolated extension KeyedEncodingContainer {
  mutating func encode<Value>(_ change: FieldChange<Value>, forKey key: Key) throws {
    switch change {
    case .keep: break
    case .clear: try encodeNil(forKey: key)
    case let .set(value): try encode(value, forKey: key)
    }
  }
}

/// The `{created, updated}` milliseconds these routes put under `time`.
nonisolated struct RecordTime: Codable, Equatable, Sendable {
  var created: Double
  var updated: Double

  var createdAt: Date { Date(timeIntervalSince1970: created / 1_000) }
  var updatedAt: Date { Date(timeIntervalSince1970: updated / 1_000) }
}

/// A task on the board (`Task.Info`, `/api/experimental/task`): a title and
/// description an agent plans, implements, reviews and checks in a worktree
/// of its own, until its pull request opens.
nonisolated struct BoardTask: Codable, Equatable, Identifiable, Sendable {
  enum Kind: String, Codable, CaseIterable, Identifiable, Sendable {
    case feature, improvement, bug
    var id: String { rawValue }
  }

  enum Stage: String, Codable, CaseIterable, Sendable { case plan, implement, review, qa }
  enum StageState: String, Codable, Sendable { case pending, running, succeeded, failed }

  struct Stages: Codable, Equatable, Sendable {
    var plan = StageState.pending
    var implement = StageState.pending
    var review = StageState.pending
    var qa = StageState.pending

    subscript(stage: Stage) -> StageState {
      switch stage {
      case .plan: plan
      case .implement: implement
      case .review: review
      case .qa: qa
      }
    }
  }

  enum Status: String, Codable, Sendable {
    case todo, queued, running, publishing, done, failed
    case awaitingPlan = "awaiting_plan"
    case awaitingPublish = "awaiting_publish"
  }

  /// How Start runs it: through every stage, or straight to the work.
  enum Run: String, Codable, Sendable { case orchestrated, direct }

  struct Sizing: Codable, Equatable, Sendable {
    enum Mode: String, Codable, Sendable { case direct, split }
    enum Author: String, Codable, Sendable { case jev, planner }
    var mode: Mode
    var by: Author
    var detail: String?
  }

  struct Subtask: Codable, Equatable, Identifiable, Sendable {
    enum State: String, Codable, Sendable { case pending, implementing, reviewing, succeeded, failed }
    var id: String
    var title: String
    var state: State
    var sessionID: String?
    var reviewSessionID: String?
    var rounds: Int?
    var commit: String?
  }

  struct Source: Codable, Equatable, Sendable {
    var host: IssueHost
    var project: String
    var number: Int
    var url: String

    /// How its host writes the issue: `owner/repo#12`, or Jira's `ABC-12`.
    var reference: String {
      host == .jira ? host.issueReference(project: project, number: number) : "\(project)\(host.issueReference(project: project, number: number))"
    }
  }

  struct Describe: Codable, Equatable, Sendable {
    enum State: String, Codable, Sendable { case running, failed }
    var state: State
    var error: String?
  }

  struct Usage: Codable, Equatable, Sendable {
    struct Tokens: Codable, Equatable, Sendable {
      struct Cache: Codable, Equatable, Sendable {
        var read: Double = 0
        var write: Double = 0
      }
      var input: Double = 0
      var output: Double = 0
      var reasoning: Double = 0
      var cache = Cache()
      var total: Double { input + output + reasoning + cache.read + cache.write }
    }
    var cost: Double
    var tokens: Tokens
  }

  struct PullRequest: Codable, Equatable, Sendable {
    enum State: String, Codable, Sendable { case open, merged, closed }
    enum Checks: String, Codable, Sendable { case none, pending, passing, failing }
    var url: String
    var number: Int?
    var draft: Bool?
    /// Absent means GitHub.
    var host: IssueHost?
    var state: State?
    var checks: Checks?
    var changesRequested: Bool?
    var checkedAt: Double?
    var needsAttention: Bool?

    var isOpen: Bool { state == .open }
    var isMergeRequest: Bool { host == .gitlab }
    /// How its host writes it: `#12`, or GitLab's `!12`.
    var reference: String? { number.map { isMergeRequest ? "!\($0)" : "#\($0)" } }
  }

  struct Repository: Codable, Equatable, Identifiable, Sendable {
    var name: String
    var directory: String
    var projectID: String
    var base: String?
    var worktree: String?
    var branch: String?
    /// Whether the task changes it; nil until the plan says.
    var selected: Bool?
    var pullRequest: PullRequest?
    var id: String { directory }
  }

  var id: String
  /// The registered project it belongs to.
  var project: String?
  var projectID: String
  var directory: String
  var repositories: [Repository]
  var title: String
  var description: String?
  var kind: Kind?
  var model: OpenCodeModelRef?
  var status: Status
  var stage: Stage?
  var stages = Stages()
  var position = 0
  var sessionID: String?
  var worktree: String?
  var source: Source?
  var error: String?
  var describe: Describe?
  var sizing: Sizing?
  var run: Run?
  var plan: String?
  var subtasks: [Subtask] = []
  var report: String?
  var dependsOn: [String] = []
  var comments = 0
  var attachments = 0
  var usage: Usage?
  var time: RecordTime
}

/// Where issues and repositories are hosted.
nonisolated enum IssueHost: String, Codable, CaseIterable, Identifiable, Sendable {
  case github, gitlab, jira

  var id: String { rawValue }
  var title: String {
    switch self {
    case .github: "GitHub"
    case .gitlab: "GitLab"
    case .jira: "Jira"
    }
  }

  func issueReference(project: String, number: Int) -> String {
    self == .jira ? "\(project)-\(number)" : "#\(number)"
  }
}

nonisolated enum BoardAuthor: String, Codable, Sendable { case user, agent, jev, external }

nonisolated struct BoardComment: Codable, Equatable, Identifiable, Sendable {
  var id: String
  var taskID: String
  var author: BoardAuthor
  var authorName: String?
  var sessionID: String?
  var body: String
  var time: RecordTime
}

nonisolated struct BoardAttachment: Codable, Equatable, Identifiable, Sendable {
  struct Time: Codable, Equatable, Sendable { var created: Double }
  var id: String
  var taskID: String
  var blobID: String
  var name: String
  var mime: String
  var size: Int
  var author: BoardAuthor
  var time: Time
}

/// A blob uploaded for a task, before or as it's attached.
nonisolated struct BoardUpload: Codable, Equatable, Sendable {
  var blobID: String
  var name: String
  var mime: String

  /// How task Markdown refers to it; the server resolves the same path.
  var markdown: String {
    let link = "[\(name)](attachments/\(blobID)/\(name.addingPercentEncoding(withAllowedCharacters: .urlPathAllowed) ?? name))"
    return mime.hasPrefix("image/") ? "!\(link)" : link
  }
}

nonisolated struct NewBoardTask: Encodable, Equatable, Sendable {
  /// The registered project; without one, `directory` finds the repository.
  var project: String?
  var directory: String?
  var title: String
  var description: String?
  var kind: BoardTask.Kind?
  var model: OpenCodeModelRef?
  var describe: Bool?
  var dependsOn: [String]?
}

nonisolated struct BoardTaskChange: Encodable, Equatable, Sendable {
  var title: String?
  var description: String?
  var kind = FieldChange<BoardTask.Kind>.keep
  var model = FieldChange<OpenCodeModelRef>.keep
  var dependsOn: [String]?

  private enum CodingKeys: String, CodingKey { case title, description, kind, model, dependsOn }

  func encode(to encoder: any Encoder) throws {
    var container = encoder.container(keyedBy: CodingKeys.self)
    try container.encodeIfPresent(title, forKey: .title)
    try container.encodeIfPresent(description, forKey: .description)
    try container.encode(kind, forKey: .kind)
    try container.encode(model, forKey: .model)
    try container.encodeIfPresent(dependsOn, forKey: .dependsOn)
  }
}

/// The agents whose model the board, or one project, chooses.
nonisolated enum BoardRole: String, CaseIterable, Identifiable, Sendable {
  case orchestrator, plan, implement, review, qa, describe, wiki
  var id: String { rawValue }
  var field: String { rawValue + "Model" }
}

/// Models by role, coded as the server's `planModel`, `qaModel`, … fields.
nonisolated struct RoleModels: Codable, Equatable, Sendable {
  var models: [BoardRole: OpenCodeModelRef] = [:]

  subscript(role: BoardRole) -> OpenCodeModelRef? {
    get { models[role] }
    set { models[role] = newValue }
  }

  init(_ models: [BoardRole: OpenCodeModelRef] = [:]) { self.models = models }

  init(from decoder: any Decoder) throws {
    let container = try decoder.container(keyedBy: AnyCodingKey.self)
    for role in BoardRole.allCases {
      models[role] = try container.decodeIfPresent(OpenCodeModelRef.self, forKey: AnyCodingKey(role.field))
    }
  }

  func encode(to encoder: any Encoder) throws {
    var container = encoder.container(keyedBy: AnyCodingKey.self)
    for (role, model) in models { try container.encode(model, forKey: AnyCodingKey(role.field)) }
  }
}

nonisolated struct AnyCodingKey: CodingKey {
  var stringValue: String
  var intValue: Int? { nil }
  init(_ value: String) { stringValue = value }
  init?(stringValue: String) { self.stringValue = stringValue }
  init?(intValue: Int) { nil }
}

/// One role's new model; `model` nil clears it.
nonisolated struct RoleModelChange: Encodable, Equatable, Sendable {
  var role: BoardRole
  var model: OpenCodeModelRef?

  func encode(to encoder: any Encoder) throws {
    var container = encoder.container(keyedBy: AnyCodingKey.self)
    try container.encode(FieldChange(model), forKey: AnyCodingKey(role.field))
  }
}

nonisolated struct BoardSettings: Decodable, Equatable, Sendable {
  /// How sure Jev must be to answer or approve.
  enum Autonomy: String, Codable, CaseIterable, Identifiable, Sendable {
    case off, cautious, balanced, high
    var id: String { rawValue }
  }

  var models = RoleModels()
  var autonomy: Autonomy
  var autoApprovePlan: Bool
  var autoPublish: Bool
  /// Whether a key is saved. The key itself is never sent back.
  var hasJevKey: Bool

  private enum CodingKeys: String, CodingKey { case autonomy, autoApprovePlan, autoPublish, jevKey }

  init(models: RoleModels = .init(), autonomy: Autonomy = .off, autoApprovePlan: Bool = false, autoPublish: Bool = false, hasJevKey: Bool = false) {
    self.models = models
    self.autonomy = autonomy
    self.autoApprovePlan = autoApprovePlan
    self.autoPublish = autoPublish
    self.hasJevKey = hasJevKey
  }

  init(from decoder: any Decoder) throws {
    models = try RoleModels(from: decoder)
    let container = try decoder.container(keyedBy: CodingKeys.self)
    autonomy = try container.decode(Autonomy.self, forKey: .autonomy)
    autoApprovePlan = try container.decode(Bool.self, forKey: .autoApprovePlan)
    autoPublish = try container.decode(Bool.self, forKey: .autoPublish)
    hasJevKey = try container.decode(Bool.self, forKey: .jevKey)
  }
}

/// One change to the board's settings, sent alone so two never undo each other.
nonisolated enum BoardSettingsChange: Encodable, Equatable, Sendable {
  case model(BoardRole, OpenCodeModelRef?)
  case autonomy(BoardSettings.Autonomy)
  case autoApprovePlan(Bool)
  case autoPublish(Bool)
  /// Nil removes the saved key.
  case jevKey(String?)

  func encode(to encoder: any Encoder) throws {
    if case let .model(role, model) = self { return try RoleModelChange(role: role, model: model).encode(to: encoder) }
    var container = encoder.container(keyedBy: AnyCodingKey.self)
    switch self {
    case .model: break
    case let .autonomy(value): try container.encode(value, forKey: AnyCodingKey("autonomy"))
    case let .autoApprovePlan(value): try container.encode(value, forKey: AnyCodingKey("autoApprovePlan"))
    case let .autoPublish(value): try container.encode(value, forKey: AnyCodingKey("autoPublish"))
    case let .jevKey(value): try container.encode(FieldChange(value), forKey: AnyCodingKey("jevKey"))
    }
  }
}

/// A saved GitHub, GitLab or Jira connection. The token is never sent back.
nonisolated struct GitHostConnection: Codable, Equatable, Identifiable, Sendable {
  var id: String
  var provider: IssueHost
  var name: String
  var url: String
  var username: String
}

nonisolated struct NewGitHostConnection: Encodable, Equatable, Sendable {
  var provider: IssueHost
  var name: String
  var url: String
  /// The Atlassian account the token belongs to; Jira only.
  var email: String?
  var token: String
}

nonisolated struct GitHostConnectionChange: Encodable, Equatable, Sendable {
  var name: String?
  var token: String?
}

nonisolated struct BoardIssue: Codable, Equatable, Identifiable, Sendable {
  var number: Int
  var title: String
  var url: String
  var labels: [String] = []
  var author: String?
  var comments: Int?
  /// The task it was already imported to.
  var taskID: String?
  var id: Int { number }
}

nonisolated struct BoardIssuePage: Decodable, Equatable, Sendable {
  var host: IssueHost
  var project: String
  var issues: [BoardIssue]
  /// Only on the first page.
  var labels: [String]
  var more: Bool
}

nonisolated struct BoardIssueQuery: Equatable, Sendable {
  var directory: String
  var project: String?
  /// The registered project's task provider instead of the repository.
  var tracker = false
  var search = ""
  var label: String?
  var assigned = false
  var page = 1

  var items: [URLQueryItem] {
    var items = [URLQueryItem(name: "directory", value: directory)]
    if let project { items.append(URLQueryItem(name: "project", value: project)) }
    let search = search.trimmingCharacters(in: .whitespacesAndNewlines)
    if !search.isEmpty { items.append(URLQueryItem(name: "search", value: search)) }
    if let label { items.append(URLQueryItem(name: "label", value: label)) }
    if assigned { items.append(URLQueryItem(name: "assigned", value: "true")) }
    if tracker { items.append(URLQueryItem(name: "tracker", value: "true")) }
    if page > 1 { items.append(URLQueryItem(name: "page", value: String(page))) }
    return items
  }
}

nonisolated struct BoardIssueImport: Encodable, Equatable, Sendable {
  var project: String?
  var directory: String
  var tracker: Bool?
  var number: Int
}
