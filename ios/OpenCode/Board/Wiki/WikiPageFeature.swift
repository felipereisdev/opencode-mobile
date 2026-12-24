import ComposableArchitecture
import Foundation

/// One wiki page: read, edited, deleted, and the versions before it.
@Reducer
struct WikiPageFeature {
  @ObservableState
  struct State: Equatable {
    var server: OpenCodeServer
    var projectID: String
    var slug: String
    var title: String
    var page: WikiPage?
    var loadError: String?
    var isGone = false
    /// Nil while closed.
    var versions: Versions?
    var isBusy = false
    var isConfirmingDelete = false
    var error: String?

    init(server: OpenCodeServer, projectID: String, slug: String, title: String) {
      self.server = server
      self.projectID = projectID
      self.slug = slug
      self.title = title
    }
  }

  nonisolated enum Versions: Equatable, Sendable {
    case loading
    case loaded([WikiVersion])
    case failed(String)
  }

  enum Action: Equatable, Sendable {
    case appeared
    case disappeared
    case polled
    case pageLoaded(Result<WikiPage, OpenCodeClientError>)
    /// The editor saved it.
    case pageSaved(WikiPage)
    case historyTapped
    case historyClosed
    case versionsLoaded(Result<[WikiVersion], OpenCodeClientError>)
    case restoreTapped(String)
    case restored(OpenCodeClientError?)
    case deleteTapped
    case deleteCancelled
    case deleteConfirmed
    case deleted(OpenCodeClientError?)
    case errorDismissed
  }

  @Dependency(\.wikiClient) var wiki
  @Dependency(\.continuousClock) var clock
  @Dependency(\.haptics) var haptics

  nonisolated private enum CancelID { case page, versions, poll }

  var body: some Reducer<State, Action> {
    Reduce { state, action in
      let server = state.server
      let project = state.projectID
      let slug = state.slug
      switch action {
      case .appeared, .polled:
        return read(state)

      case .disappeared:
        return .merge(.cancel(id: CancelID.page), .cancel(id: CancelID.versions), .cancel(id: CancelID.poll))

      case let .pageLoaded(result):
        switch result {
        case let .success(page):
          if state.page != page { state.page = page }
          state.title = page.title
          state.loadError = nil
        case let .failure(error) where error.isNotFound:
          state.isGone = true
          return .cancel(id: CancelID.poll)
        case let .failure(error):
          if state.page == nil { state.loadError = error.summary("Couldn’t load the page") }
        }
        return .run { [clock] send in
          try await clock.sleep(for: WorkspacePolling.wiki)
          await send(.polled)
        }
        .cancellable(id: CancelID.poll, cancelInFlight: true)

      case let .pageSaved(page):
        state.page = page
        state.title = page.title
        return .none

      case .historyTapped:
        state.versions = .loading
        return readVersions(state)

      case .historyClosed:
        state.versions = nil
        return .cancel(id: CancelID.versions)

      case let .versionsLoaded(result):
        guard state.versions != nil else { return .none }
        switch result {
        case let .success(versions): state.versions = .loaded(versions)
        case let .failure(error): state.versions = .failed(error.summary("Couldn’t load the versions"))
        }
        return .none

      case let .restoreTapped(version):
        guard !state.isBusy else { return .none }
        state.isBusy = true
        haptics.play(.confirm)
        return finish(Action.restored) { [wiki] () throws(OpenCodeClientError) in try await wiki.restore(server, project, version) }

      case let .restored(error):
        state.isBusy = false
        if let error {
          fail(&state, error.summary("Couldn’t restore the version"))
          return .none
        }
        state.versions = nil
        return read(state)

      case .deleteTapped:
        state.isConfirmingDelete = true
        return .none

      case .deleteCancelled:
        state.isConfirmingDelete = false
        return .none

      case .deleteConfirmed:
        guard !state.isBusy else { return .none }
        state.isConfirmingDelete = false
        state.isBusy = true
        haptics.play(.confirm)
        return finish(Action.deleted) { [wiki] () throws(OpenCodeClientError) in try await wiki.delete(server, project, slug) }

      case let .deleted(error):
        state.isBusy = false
        guard let error else {
          state.isGone = true
          return .merge(.cancel(id: CancelID.poll), .cancel(id: CancelID.page))
        }
        fail(&state, error.summary("Couldn’t delete the page"))
        return .none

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

  private func read(_ state: State) -> Effect<Action> {
    let (server, project, slug) = (state.server, state.projectID, state.slug)
    return .merge(
      .cancel(id: CancelID.poll),
      .request({ [wiki] () throws(OpenCodeClientError) in try await wiki.page(server, project, slug) }, Action.pageLoaded)
        .cancellable(id: CancelID.page, cancelInFlight: true)
    )
  }

  private func readVersions(_ state: State) -> Effect<Action> {
    let (server, project, slug) = (state.server, state.projectID, state.slug)
    return .request({ [wiki] () throws(OpenCodeClientError) in try await wiki.versions(server, project, slug) }, Action.versionsLoaded)
      .cancellable(id: CancelID.versions, cancelInFlight: true)
  }

  private func finish(
    _ action: @escaping @Sendable (OpenCodeClientError?) -> Action,
    _ work: @escaping @Sendable () async throws(OpenCodeClientError) -> Void
  ) -> Effect<Action> {
    .run { send in
      do throws(OpenCodeClientError) {
        try await work()
        await send(action(nil))
      } catch {
        await send(action(error))
      }
    }
  }
}

/// The pages that were deleted, to bring one back.
@Reducer
struct WikiDeletedFeature {
  @ObservableState
  struct State: Equatable {
    var server: OpenCodeServer
    var projectID: String
    var pages: WikiPageFeature.Versions = .loading
    var busyID: String?
    var error: String?
  }

  enum Action: Equatable, Sendable {
    case appeared
    case loaded(Result<[WikiVersion], OpenCodeClientError>)
    case restoreTapped(String)
    case restored(OpenCodeClientError?)
    case errorDismissed
  }

  @Dependency(\.wikiClient) var wiki
  @Dependency(\.haptics) var haptics

  var body: some Reducer<State, Action> {
    Reduce { state, action in
      let (server, project) = (state.server, state.projectID)
      switch action {
      case .appeared:
        return .request({ [wiki] () throws(OpenCodeClientError) in try await wiki.deleted(server, project) }, Action.loaded)

      case let .loaded(.success(pages)):
        state.pages = .loaded(pages)
        return .none

      case let .loaded(.failure(error)):
        state.pages = .failed(error.summary("Couldn’t load the deleted pages"))
        return .none

      case let .restoreTapped(id):
        guard state.busyID == nil else { return .none }
        state.busyID = id
        haptics.play(.confirm)
        return .run { [wiki] send in
          do throws(OpenCodeClientError) {
            try await wiki.restore(server, project, id)
            await send(.restored(nil))
          } catch {
            await send(.restored(error))
          }
        }

      case let .restored(error):
        state.busyID = nil
        if let error {
          state.error = error.summary("Couldn’t restore the page")
          haptics.play(.error)
          return .none
        }
        return .send(.appeared)

      case .errorDismissed:
        state.error = nil
        return .none
      }
    }
  }
}
