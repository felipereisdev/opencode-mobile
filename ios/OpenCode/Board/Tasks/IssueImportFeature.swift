import ComposableArchitecture
import Foundation

/// Import Issues: a project's open GitHub, GitLab or Jira issues, picked and
/// made into tasks one at a time.
@Reducer
struct IssueImportFeature {
  /// Where the issues shown come from.
  nonisolated enum Origin: Equatable, Hashable, Sendable {
    /// One of the project's repositories, by its folder.
    case repository(String)
    case tracker

    /// A project with a task provider keeps its issues there.
    static func first(_ project: ProjectChoice) -> Self {
      project.tracker != nil ? .tracker : .repository(project.directory)
    }
  }

  /// The pages after the ones shown.
  nonisolated enum More: Equatable, Sendable {
    case none
    case next(Int)
    case loading(Int)
  }

  nonisolated struct Listed: Equatable, Sendable {
    var issues: [BoardIssue]
    var picked: Set<Int> = []
    var more = More.none

    var importable: [Int] { issues.filter { $0.taskID == nil }.map(\.number) }
    var allPicked: Bool { !importable.isEmpty && importable.allSatisfy(picked.contains) }
  }

  nonisolated struct Failure: Equatable, Identifiable, Sendable {
    var number: Int
    var title: String
    var reason: String
    var id: Int { number }
  }

  /// One issue at a time, in the list's order.
  nonisolated struct Run: Equatable, Sendable {
    var current: BoardIssue
    var waiting: [BoardIssue]
    var imported = 0
    var failures: [Failure] = []

    var done: Int { imported + failures.count }
    var total: Int { done + 1 + waiting.count }
  }

  nonisolated enum Phase: Equatable, Sendable {
    case loading
    case listed(Listed)
    /// The project has nothing to import from: it's chosen on its form.
    case noRepository(String)
    case failed(String)
    case importing(Run)
    /// Every picked issue was tried, and these couldn't be imported.
    case finished(imported: Int, [Failure])
  }

  @ObservableState
  struct State: Equatable {
    var server: OpenCodeServer
    var choices: [ProjectChoice]
    var project: ProjectChoice
    var origin: Origin
    var search = ""
    var label: String?
    /// Only issues assigned to the token's user.
    var assigned = false
    /// Saved connections, so the tracker's menu row can name its provider.
    var connections: [GitHostConnection] = []
    /// Named by the server's first answer.
    var host: IssueHost?
    var hostProject = ""
    var labels: [String] = []
    /// Counts the lists asked for, so a late answer to an older filter is dropped.
    var asked = 0
    var phase = Phase.loading
    /// At least one issue became a task.
    var addedTasks = false
    var isDone = false

    init(server: OpenCodeServer, choices: [ProjectChoice], project: ProjectChoice) {
      self.server = server
      self.choices = choices
      self.project = project
      origin = .first(project)
    }

    /// The filters can change: not while an import runs or its result shows.
    var isBrowsing: Bool {
      switch phase {
      case .importing, .finished: false
      default: true
      }
    }

    var pickedCount: Int {
      if case let .listed(list) = phase { return list.picked.count }
      return 0
    }

    /// How the Import From menu names the project's task provider.
    var trackerTitle: String? {
      guard let tracker = project.tracker else { return nil }
      guard let provider = connections.first(where: { $0.id == tracker.connectionID })?.provider else {
        return tracker.project
      }
      return "\(provider.title) · \(tracker.project)"
    }

    func reference(_ number: Int) -> String { host?.issueReference(project: hostProject, number: number) ?? "#\(number)" }

    func query(page: Int) -> BoardIssueQuery {
      var query = BoardIssueQuery(directory: project.directory, project: project.registeredID)
      switch origin {
      case let .repository(directory): query.directory = directory
      case .tracker: query.tracker = true
      }
      query.search = search
      query.label = label
      query.assigned = assigned
      query.page = page
      return query
    }
  }

  enum Action: Equatable, Sendable {
    case appeared
    case connectionsLoaded(Result<[GitHostConnection], OpenCodeClientError>)
    case projectPicked(ProjectChoice)
    case originPicked(Origin)
    case labelPicked(String?)
    case assignedChanged(Bool)
    case searchChanged(String)
    case searchSettled
    case retryTapped
    case moreRequested
    case listed(asked: Int, page: Int, Result<BoardIssuePage, OpenCodeClientError>)
    case toggled(Int)
    case allToggled
    case importTapped
    case imported(number: Int, OpenCodeClientError?)
    /// Stops before the next issue, or closes.
    case closed
  }

  @Dependency(\.boardClient) var board
  @Dependency(\.continuousClock) var clock
  @Dependency(\.haptics) var haptics

  nonisolated private enum CancelID { case list, search, importing, connections }
  /// GitHub allows 30 searches a minute.
  static let searchDelay: Duration = .milliseconds(450)

  var body: some Reducer<State, Action> {
    Reduce { state, action in
      switch action {
      case .appeared:
        guard state.asked == 0 else { return .none }
        let server = state.server
        return .merge(
          reload(&state),
          .request({ [board] () throws(OpenCodeClientError) in try await board.connections(server) }, Action.connectionsLoaded)
            .cancellable(id: CancelID.connections, cancelInFlight: true)
        )

      case let .connectionsLoaded(result):
        if case let .success(connections) = result { state.connections = connections }
        return .none

      case let .projectPicked(project):
        guard state.isBrowsing, project != state.project else { return .none }
        state.project = project
        return turn(to: .first(project), &state)

      case let .originPicked(origin):
        guard state.isBrowsing, origin != state.origin else { return .none }
        return turn(to: origin, &state)

      case let .labelPicked(label):
        guard state.isBrowsing, label != state.label else { return .none }
        state.label = label
        return reload(&state)

      case let .assignedChanged(on):
        guard state.isBrowsing, on != state.assigned else { return .none }
        state.assigned = on
        return reload(&state)

      case let .searchChanged(text):
        guard state.isBrowsing, text != state.search else { return .none }
        state.search = text
        return .run { [clock] send in
          try await clock.sleep(for: Self.searchDelay)
          await send(.searchSettled)
        }
        .cancellable(id: CancelID.search, cancelInFlight: true)

      case .searchSettled:
        guard state.isBrowsing else { return .none }
        return reload(&state)

      case .retryTapped:
        switch state.phase {
        case .failed, .noRepository, .finished: return reload(&state)
        default: return .none
        }

      case .moreRequested:
        guard case var .listed(list) = state.phase, case let .next(page) = list.more else { return .none }
        list.more = .loading(page)
        state.phase = .listed(list)
        return read(page: page, state)

      case let .listed(asked, page, result):
        guard asked == state.asked else { return .none }
        listed(page: page, result, &state)
        return .none

      case let .toggled(number):
        guard case var .listed(list) = state.phase, list.importable.contains(number) else { return .none }
        if list.picked.remove(number) == nil { list.picked.insert(number) }
        state.phase = .listed(list)
        haptics.play(.selection)
        return .none

      case .allToggled:
        guard case var .listed(list) = state.phase else { return .none }
        list.picked = list.allPicked ? [] : Set(list.importable)
        state.phase = .listed(list)
        haptics.play(.selection)
        return .none

      case .importTapped:
        guard case let .listed(list) = state.phase else { return .none }
        let picked = list.issues.filter { list.picked.contains($0.number) }
        guard let first = picked.first else { return .none }
        state.phase = .importing(Run(current: first, waiting: Array(picked.dropFirst())))
        haptics.play(.confirm)
        return importIssue(first.number, state)

      case let .imported(number, error):
        guard case var .importing(run) = state.phase, run.current.number == number else { return .none }
        if let error {
          run.failures.append(Failure(number: number, title: run.current.title, reason: ServerConnectionNotice.sanitizedDetail(error.explanation) ?? "Couldn’t import it"))
        } else {
          run.imported += 1
          state.addedTasks = true
        }
        if !run.waiting.isEmpty {
          run.current = run.waiting.removeFirst()
          state.phase = .importing(run)
          return importIssue(run.current.number, state)
        }
        if run.failures.isEmpty {
          haptics.play(.success)
          state.isDone = true
        } else {
          haptics.play(.warning)
          state.phase = .finished(imported: run.imported, run.failures)
        }
        return .none

      case .closed:
        // The issue on its way still becomes a task: the server finishes it.
        if case .importing = state.phase { state.addedTasks = true }
        state.isDone = true
        return .merge(
          .cancel(id: CancelID.list), .cancel(id: CancelID.search),
          .cancel(id: CancelID.importing), .cancel(id: CancelID.connections)
        )
      }
    }
  }

  private func turn(to origin: Origin, _ state: inout State) -> Effect<Action> {
    state.origin = origin
    state.label = nil
    state.labels = []
    state.host = nil
    state.hostProject = ""
    return reload(&state)
  }

  private func reload(_ state: inout State) -> Effect<Action> {
    state.asked += 1
    state.phase = .loading
    return .merge(.cancel(id: CancelID.search), read(page: 1, state))
  }

  private func read(page: Int, _ state: State) -> Effect<Action> {
    let server = state.server
    let asked = state.asked
    let query = state.query(page: page)
    return .request({ [board] () throws(OpenCodeClientError) in try await board.issues(server, query) }) {
      .listed(asked: asked, page: page, $0)
    }
    .cancellable(id: CancelID.list, cancelInFlight: true)
  }

  private func listed(page: Int, _ result: Result<BoardIssuePage, OpenCodeClientError>, _ state: inout State) {
    switch result {
    case let .success(found):
      let more = found.more ? More.next(page + 1) : .none
      if page == 1 {
        state.host = found.host
        state.hostProject = found.project
        state.labels = found.labels
        state.phase = .listed(Listed(issues: found.issues, more: more))
        return
      }
      guard case var .listed(list) = state.phase else { return }
      // An issue updated meanwhile moves between pages.
      let shown = Set(list.issues.map(\.number))
      list.issues += found.issues.filter { !shown.contains($0.number) }
      list.more = more
      state.phase = .listed(list)
    case let .failure(error):
      if page > 1, case var .listed(list) = state.phase {
        // The issues shown stay; Load More asks again.
        list.more = .next(page)
        state.phase = .listed(list)
        haptics.play(.error)
      } else if error.isRepositoryMissing {
        state.phase = .noRepository(error.explanation)
      } else {
        state.phase = .failed(error.summary("Couldn’t load the issues"))
      }
    }
  }

  private func importIssue(_ number: Int, _ state: State) -> Effect<Action> {
    let server = state.server
    let query = state.query(page: 1)
    let issue = BoardIssueImport(project: query.project, directory: query.directory, tracker: query.tracker ? true : nil, number: number)
    return .run { [board] send in
      do throws(OpenCodeClientError) {
        try await board.importIssue(server, issue)
        await send(.imported(number: number, nil))
      } catch {
        await send(.imported(number: number, error))
      }
    }
    .cancellable(id: CancelID.importing, cancelInFlight: true)
  }
}
