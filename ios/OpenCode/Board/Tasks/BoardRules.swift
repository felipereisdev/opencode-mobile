import Foundation

/// Where a task sits on the board, in the order the columns read.
nonisolated enum BoardColumn: String, CaseIterable, Identifiable, Sendable {
  case todo, progress, review, done

  var id: String { rawValue }

  var title: String {
    switch self {
    case .todo: "To Do"
    case .progress: "In Progress"
    case .review: "In Review"
    case .done: "Done"
    }
  }

  var emptyText: String {
    switch self {
    case .todo: "Nothing waiting to start"
    case .progress: "No tasks in progress"
    case .review: "Nothing to review or publish"
    case .done: "Finished tasks show up here"
    }
  }

  /// The column to open on: the one nearest to done where a task needs the
  /// person, else where work goes on, else the first with a task.
  static func start(_ tasks: [BoardTask]) -> Self? {
    [.review, .progress].first { column in tasks.contains { $0.column == column && $0.need != nil } }
      ?? [.progress, .review, .todo, .done].first { column in tasks.contains { $0.column == column } }
  }
}

/// What a task needs from the person, the more urgent last.
nonisolated enum BoardNeed: Int, Comparable, Sendable {
  /// Its plan or pull request waits for approval.
  case approval
  case failed

  static func < (a: Self, b: Self) -> Bool { a.rawValue < b.rawValue }
  var title: String { self == .failed ? "Failed" : "Needs you" }
}

/// The one thing a task waits for the person to do.
nonisolated enum BoardAction: Equatable, Sendable {
  case start, retry, approvePlan, publish, stop

  var title: String {
    switch self {
    case .start: "Start"
    case .retry: "Retry"
    case .approvePlan: "Approve Plan"
    case .publish: "Publish PR"
    case .stop: "Stop"
    }
  }
}

nonisolated enum BoardTone: Equatable, Sendable { case quiet, active, attention, success, danger }

/// What a task is doing in a few words, and its stages when it runs through them.
nonisolated struct BoardTrail: Equatable, Sendable {
  var text: String
  var tone: BoardTone
  /// Nil for a direct run, which has no stages.
  var stages: [BoardTask.StageState]?

  var doneCount: Int { stages?.count { $0 == .succeeded } ?? 0 }
}

nonisolated extension BoardTask.Stage {
  var title: String {
    switch self {
    case .plan: "Plan"
    case .implement: "Implement"
    case .review: "Review"
    case .qa: "QA"
    }
  }
}

nonisolated extension BoardTask.Status {
  var title: String {
    switch self {
    case .todo: "Not started"
    case .queued: "Queued"
    case .running: "Running"
    case .awaitingPlan: "Plan ready"
    case .awaitingPublish: "Ready to publish"
    case .publishing: "Publishing"
    case .failed: "Failed"
    case .done: "Done"
    }
  }

  var awaitsApproval: Bool { self == .awaitingPlan || self == .awaitingPublish }
  /// The server is working on it, so its state changes without the person.
  var isActive: Bool { self == .queued || self == .running || self == .publishing }
}

nonisolated extension BoardTask.Kind {
  var title: String {
    switch self {
    case .feature: "Feature"
    case .improvement: "Improvement"
    case .bug: "Bug"
    }
  }

  var systemImage: String {
    switch self {
    case .feature: "sparkles"
    case .improvement: "arrow.up.circle"
    case .bug: "ladybug"
    }
  }
}

nonisolated extension BoardTask.Subtask.State {
  var title: String {
    switch self {
    case .pending: "Pending"
    case .implementing: "Implementing"
    case .reviewing: "In review"
    case .succeeded: "Committed"
    case .failed: "Failed"
    }
  }

  var tone: BoardTone {
    switch self {
    case .pending: .quiet
    case .implementing, .reviewing: .active
    case .succeeded: .success
    case .failed: .danger
    }
  }
}

nonisolated extension BoardTask {
  var pullRequests: [PullRequest] { repositories.compactMap(\.pullRequest) }
  var hasOpenPullRequest: Bool { pullRequests.contains(where: \.isOpen) }

  /// Its pull requests taken together: open while one is, and merged only
  /// once every one is known to be.
  var pullRequestState: PullRequest.State? {
    let states = pullRequests.compactMap(\.state)
    if states.contains(.open) { return .open }
    if states.contains(.closed) { return .closed }
    return !states.isEmpty && states.count == pullRequests.count ? .merged : nil
  }

  /// The checks that hold the open pull requests back the most.
  var openChecks: PullRequest.Checks? {
    let checks = pullRequests.filter(\.isOpen).compactMap(\.checks)
    return [.failing, .pending, .passing].first(where: checks.contains)
  }

  /// A task with an open pull request stays in review until it merges or
  /// closes. A direct run has no stages: it's in progress until it's ready
  /// to publish.
  var column: BoardColumn {
    if hasOpenPullRequest { return .review }
    switch status {
    case .done: return .done
    case .awaitingPublish, .publishing: return .review
    case .todo, .queued where run == .direct || stages.plan == .pending: return .todo
    default: break
    }
    if run == .direct || status == .awaitingPlan { return .progress }
    switch stage {
    case .review, .qa, nil: return .review
    case .plan, .implement: return .progress
    }
  }

  var need: BoardNeed? {
    if status == .failed { return .failed }
    if status.awaitsApproval || pullRequests.contains(where: { $0.isOpen && $0.needsAttention == true }) { return .approval }
    return nil
  }

  var primaryAction: BoardAction? {
    switch status {
    case .todo: .start
    case .failed: .retry
    case .awaitingPlan: .approvePlan
    case .awaitingPublish: .publish
    case .queued, .running: .stop
    case .publishing, .done: nil
    }
  }

  var canDelete: Bool { !status.isActive }

  /// The first unfinished task it waits for.
  func waitingFor(in tasks: [BoardTask]) -> BoardTask? {
    guard status == .queued else { return nil }
    return dependsOn.lazy.compactMap { id in tasks.first { $0.id == id } }.first { $0.status != .done }
  }

  /// The subtask a split task is on, counted from 1.
  private var currentSubtask: (number: Int, subtask: Subtask)? {
    let index = subtasks.firstIndex { $0.state == .implementing || $0.state == .reviewing }
      ?? subtasks.firstIndex { $0.state == .failed }
      ?? subtasks.firstIndex { $0.state == .pending }
    return index.map { ($0 + 1, subtasks[$0]) }
  }

  func trail(in tasks: [BoardTask] = []) -> BoardTrail {
    let stages = run == .direct ? nil : Stage.allCases.map { self.stages[$0] }
    func trail(_ text: String, _ tone: BoardTone) -> BoardTrail { BoardTrail(text: text, tone: tone, stages: stages) }

    if hasOpenPullRequest, status.isActive {
      return trail("Fixing PR · \(status.title)", status == .queued ? .quiet : .active)
    }
    if status == .done {
      let (text, tone) = finishedText
      return trail(text, tone)
    }
    if let blocker = waitingFor(in: tasks) { return trail("Waiting for \(blocker.title)", .quiet) }
    let tone: BoardTone = switch status {
    case .failed: .danger
    case .awaitingPlan, .awaitingPublish: .attention
    default: .quiet
    }
    if run == .direct { return trail("Direct · \(status.title)", tone) }
    guard status == .running || status == .failed, let stage else { return trail(status.title, tone) }
    if stage == .implement, let (number, subtask) = currentSubtask {
      let step = subtask.state == .reviewing ? Stage.review : .implement
      return trail("\(step.title) \(number)/\(subtasks.count) · \(status.title)", tone)
    }
    return trail("\(stage.title) · \(status.title)", tone)
  }

  private var finishedText: (String, BoardTone) {
    let pulls = pullRequests
    let isDraft = !pulls.isEmpty && pulls.allSatisfy { $0.draft == true }
    return switch pullRequestState {
    case .closed: ("PR closed", .danger)
    case .merged: ("Merged", .success)
    case .open: isDraft ? ("Draft PR", .quiet) : ("PR open", .active)
    case nil where isDraft: (pulls.allSatisfy(\.isMergeRequest) ? "Draft MR opened" : "Draft PR opened", .success)
    case nil: ("Published", .success)
    }
  }

  /// How the task runs and who chose it, over the plan.
  var planText: String {
    if run == .direct { return "This task was started in direct mode, so it has no plan." }
    guard let sizing else { return "Before the plan, Jev judges whether the task runs directly or split into subtasks." }
    let mode = sizing.mode == .direct
      ? "Runs directly: one session and one commit."
      : "Split into subtasks: each one implemented, reviewed and committed on its own."
    guard sizing.by == .jev else { return "\(mode) Chosen by the planner." }
    return sizing.detail.map { "\(mode) Chosen by Jev (\($0))." } ?? "\(mode) Chosen by Jev."
  }

  /// The most urgent thing in a column, for its tab.
  static func need(in column: BoardColumn, of tasks: [BoardTask]) -> BoardNeed? {
    tasks.filter { $0.column == column }.compactMap(\.need).max()
  }
}

nonisolated extension BoardTask.Repository {
  /// Its pull request's number, or the branch the task works on.
  var reference: String? { pullRequest?.reference ?? branch }
}

nonisolated extension BoardTask.Usage {
  /// “$1.24”, “<$0.01”, or nil when it cost nothing.
  var costText: String? {
    guard cost.isFinite, cost > 0 else { return nil }
    let style = FloatingPointFormatStyle<Double>.Currency(code: "USD").precision(.fractionLength(2))
    return cost < 0.01 ? "<\((0.01).formatted(style))" : cost.formatted(style)
  }

  /// A card's one figure: the cost, else the tokens; nil before any reply.
  var cardText: String? {
    if let costText { return costText }
    guard tokens.total > 0 else { return nil }
    let count = tokens.total.formatted(.number.notation(.compactName).precision(.fractionLength(0...1)))
    return tokens.total == 1 ? "1 token" : "\(count) tokens"
  }

  var breakdown: [(title: String, count: Double)] {
    [
      ("Input", tokens.input), ("Output", tokens.output), ("Reasoning", tokens.reasoning),
      ("Cache Read", tokens.cache.read), ("Cache Write", tokens.cache.write),
    ]
  }
}
