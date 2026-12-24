import ComposableArchitecture
import Foundation

/// A project's wiki: its pages, what agents propose for it, and the scan
/// that proposes the first ones.
@Reducer
struct WikiFeature {
  nonisolated enum Tab: String, CaseIterable, Identifiable, Sendable {
    case pages, proposals
    var id: String { rawValue }
  }

  /// What a proposal would change.
  nonisolated enum Preview: Equatable, Sendable {
    case loading
    case loaded(WikiPage)
    case failed
  }

  nonisolated enum Filter: String, CaseIterable, Identifiable, Sendable {
    case pending, decided
    var id: String { rawValue }
  }

  /// One project's wiki, read together.
  nonisolated struct Contents: Equatable, Sendable {
    var pages: [WikiPageSummary] = []
    var proposals: [WikiProposal] = []
    var scan: WikiScan?
  }

  @ObservableState
  struct State: Equatable {
    var server: OpenCodeServer
    var directory = ProjectDirectory()
    var projectID: String?
    var contents: Contents?
    var isUnsupported = false
    var loadError: String?
    var tab = Tab.pages
    var filter = Filter.pending
    var query = ""
    /// Nil until the query's answer arrives.
    var hits: [WikiSearchHit]?
    var flags: Set<ServerFlag> = []
    var busyIDs: Set<String> = []
    var isStartingScan = false
    /// The current page of each proposal whose changes were opened.
    var previews: [String: Preview] = [:]
    /// The ended scan whose result was dismissed, by its session.
    var dismissedScan: String?
    var error: String?

    init(server: OpenCodeServer, usedProjects: [OpenCodeProject] = []) {
      self.server = server
      directory.used = usedProjects
    }

    var project: ProjectChoice? { directory.wikis.first { $0.wikiID == projectID } }
    var isSearching: Bool { !query.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty }
    var pendingCount: Int { contents?.proposals.count { $0.status == .pending } ?? 0 }
    var shownProposals: [WikiProposal] {
      (contents?.proposals ?? []).filter { ($0.status == .pending) == (filter == .pending) }
    }
    var offersScan: Bool { flags.contains(.proactiveWiki) && contents != nil }
    var isScanning: Bool { contents?.scan?.state == .running }
    var shownScan: WikiScan? {
      contents?.scan.flatMap { $0.state != .running && $0.sessionID == dismissedScan ? nil : $0 }
    }
  }

  enum Action: BindableAction, Equatable, Sendable {
    case binding(BindingAction<State>)
    case appeared
    case disappeared
    case polled
    case projectsLoaded(Result<[RegisteredProject], OpenCodeClientError>)
    case flagsLoaded(Result<Set<ServerFlag>, OpenCodeClientError>)
    case contentsLoaded(projectID: String, Result<Contents, OpenCodeClientError>)
    case projectPicked(String)
    case searchSettled
    case searched(query: String, Result<[WikiSearchHit], OpenCodeClientError>)
    case scanTapped
    case scanDismissed
    case scanStarted(Result<WikiScan, OpenCodeClientError>)
    case previewOpened(String)
    case previewLoaded(id: String, Result<WikiPage, OpenCodeClientError>)
    case acceptTapped(String)
    case rejectTapped(String)
    case proposalDecided(id: String, failure: String, OpenCodeClientError?)
    case errorDismissed
  }

  @Dependency(\.wikiClient) var wiki
  @Dependency(\.boardClient) var board
  @Dependency(\.registeredProjects) var registry
  @Dependency(\.continuousClock) var clock
  @Dependency(\.haptics) var haptics

  nonisolated private enum CancelID { case contents, projects, flags, poll, search }
  static let searchDelay: Duration = .milliseconds(300)

  var body: some Reducer<State, Action> {
    BindingReducer()
    Reduce { state, action in
      let server = state.server
      switch action {
      case .binding(\.query):
        state.hits = nil
        guard state.isSearching else { return .cancel(id: CancelID.search) }
        return .run { [clock] send in
          try await clock.sleep(for: Self.searchDelay)
          await send(.searchSettled)
        }
        .cancellable(id: CancelID.search, cancelInFlight: true)

      case .binding:
        return .none

      case .appeared:
        return .merge(
          .request({ [registry] () throws(OpenCodeClientError) in try await registry.projects(server) }, Action.projectsLoaded)
            .cancellable(id: CancelID.projects, cancelInFlight: true),
          .request({ [board] () throws(OpenCodeClientError) in try await board.flags(server) }, Action.flagsLoaded)
            .cancellable(id: CancelID.flags, cancelInFlight: true),
          read(state)
        )

      case .disappeared:
        return .merge(
          .cancel(id: CancelID.contents), .cancel(id: CancelID.projects), .cancel(id: CancelID.flags),
          .cancel(id: CancelID.poll), .cancel(id: CancelID.search)
        )

      case .polled:
        return read(state)

      case let .projectsLoaded(result):
        state.directory.read(result)
        if state.directory.registry == .unread, case let .failure(error) = result {
          state.loadError = error.summary("Couldn’t load the projects")
          return .none
        }
        let wikis = state.directory.wikis
        guard state.projectID.map({ id in !wikis.contains { $0.wikiID == id } }) ?? true else { return .none }
        let preferred = state.directory.preferred?.wikiID
        let fallback = preferred.flatMap { $0.isEmpty ? nil : $0 } ?? wikis.first?.wikiID
        return show(fallback, &state)

      case let .flagsLoaded(result):
        guard case let .success(flags) = result, flags != state.flags else { return .none }
        state.flags = flags
        // The scan is read only once the server is known to have one.
        return flags.contains(.proactiveWiki) ? read(state) : .none

      case let .contentsLoaded(projectID, result):
        guard projectID == state.projectID else { return .none }
        switch result {
        case let .success(contents):
          if state.contents != contents { state.contents = contents }
          state.loadError = nil
          state.isUnsupported = false
        case let .failure(error) where error.isUnsupported:
          state.isUnsupported = true
          return .cancel(id: CancelID.poll)
        case let .failure(error):
          if state.contents == nil { state.loadError = error.summary("Couldn’t load the wiki") }
        }
        let interval = state.isScanning ? WorkspacePolling.wikiScanning : WorkspacePolling.wiki
        return .run { [clock] send in
          try await clock.sleep(for: interval)
          await send(.polled)
        }
        .cancellable(id: CancelID.poll, cancelInFlight: true)

      case let .projectPicked(id):
        guard id != state.projectID else { return .none }
        return show(id, &state)

      case .searchSettled:
        guard let projectID = state.projectID, state.isSearching else { return .none }
        let query = state.query
        return .request({ [wiki] () throws(OpenCodeClientError) in try await wiki.search(server, projectID, query) }) {
          .searched(query: query, $0)
        }
        .cancellable(id: CancelID.search, cancelInFlight: true)

      case let .searched(query, result):
        guard query == state.query else { return .none }
        switch result {
        case let .success(hits): state.hits = hits
        case let .failure(error):
          state.hits = []
          state.error = error.summary("Couldn’t search the wiki")
        }
        return .none

      case .scanTapped:
        guard let projectID = state.projectID, !state.isStartingScan, !state.isScanning else { return .none }
        state.isStartingScan = true
        state.error = nil
        haptics.play(.confirm)
        return .request({ [wiki] () throws(OpenCodeClientError) in try await wiki.startScan(server, projectID) }, Action.scanStarted)

      case .scanDismissed:
        state.dismissedScan = state.contents?.scan?.sessionID
        return .none

      case let .scanStarted(result):
        state.isStartingScan = false
        switch result {
        case let .success(scan): state.contents?.scan = scan
        case let .failure(error): fail(&state, error.summary("Couldn’t start the scan"))
        }
        return read(state)

      case let .previewOpened(id):
        // Read each time: an accepted proposal changes the page.
        guard let projectID = state.projectID, let proposal = state.contents?.proposals.first(where: { $0.id == id }),
              proposal.kind != .create, state.previews[id] != .loading else { return .none }
        state.previews[id] = .loading
        let slug = proposal.slug
        return .request({ [wiki] () throws(OpenCodeClientError) in try await wiki.page(server, projectID, slug) }) {
          .previewLoaded(id: id, $0)
        }

      case let .previewLoaded(id, result):
        switch result {
        case let .success(page): state.previews[id] = .loaded(page)
        case .failure: state.previews[id] = .failed
        }
        return .none

      case let .acceptTapped(id):
        return decide(id, &state, failure: "Couldn’t accept the proposal") { [wiki] project throws(OpenCodeClientError) in
          try await wiki.accept(server, project, id)
        }

      case let .rejectTapped(id):
        return decide(id, &state, failure: "Couldn’t reject the proposal") { [wiki] project throws(OpenCodeClientError) in
          try await wiki.reject(server, project, id)
        }

      case let .proposalDecided(id, failure, error):
        state.busyIDs.remove(id)
        if let error { fail(&state, error.summary(failure)) }
        return read(state)

      case .errorDismissed:
        state.error = nil
        return .none
      }
    }
  }

  private func fail(_ state: inout State, _ message: String) {
    state.error = message
    haptics.play(.error)
  }

  private func show(_ projectID: String?, _ state: inout State) -> Effect<Action> {
    state.projectID = projectID
    state.contents = nil
    state.previews = [:]
    state.loadError = nil
    state.query = ""
    state.hits = nil
    state.error = nil
    return .merge(.cancel(id: CancelID.search), read(state))
  }

  private func read(_ state: State) -> Effect<Action> {
    guard let projectID = state.projectID else { return .cancel(id: CancelID.contents) }
    let server = state.server
    // Only a server that scans by itself has a scan to read.
    let scans = state.flags.contains(.proactiveWiki)
    return .merge(
      .cancel(id: CancelID.poll),
      .request({ [wiki] () throws(OpenCodeClientError) in
        Contents(
          pages: try await wiki.pages(server, projectID),
          proposals: try await wiki.proposals(server, projectID),
          scan: scans ? try await wiki.scan(server, projectID) : nil
        )
      }) { .contentsLoaded(projectID: projectID, $0) }
      .cancellable(id: CancelID.contents, cancelInFlight: true)
    )
  }

  private func decide(
    _ id: String, _ state: inout State, failure: String,
    _ work: @escaping @Sendable (_ projectID: String) async throws(OpenCodeClientError) -> Void
  ) -> Effect<Action> {
    guard let projectID = state.projectID, state.busyIDs.insert(id).inserted else { return .none }
    state.error = nil
    haptics.play(.confirm)
    return .run { send in
      do throws(OpenCodeClientError) {
        try await work(projectID)
        await send(.proposalDecided(id: id, failure: failure, nil))
      } catch {
        await send(.proposalDecided(id: id, failure: failure, error))
      }
    }
  }
}
