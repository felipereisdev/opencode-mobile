import ComposableArchitecture
import Foundation

/// A project's form, new or saved: its name, its repositories, the branch
/// tasks start from in each, and where its issues are.
@Reducer
struct ProjectFormFeature {
  /// One repository of the form.
  nonisolated struct Entry: Equatable, Identifiable, Sendable {
    enum Folder: Equatable, Sendable {
      case reading
      case read(RepositoryInspection)
      case failed(String)
    }

    /// The repository on a git host its issues and pull requests are of.
    enum Source: Equatable, Sendable {
      /// The one `origin` points at.
      case origin
      /// One the person writes, on a saved host.
      case chosen(connectionID: String, project: String)
    }

    var id: Int
    var directory: String
    var name: String
    var folder = Folder.reading
    var base: String?
    var source = Source.origin
    var saved: RegisteredProject.Repository?

    init(id: Int, directory: String) {
      self.id = id
      self.directory = directory
      name = ServerPath.name(of: directory)
    }

    init(id: Int, saved: RegisteredProject.Repository) {
      self.id = id
      directory = saved.directory
      name = saved.name
      base = saved.base
      if let source = saved.source { self.source = .chosen(connectionID: source.connectionID, project: source.project) }
      self.saved = saved
    }

    var inspection: RepositoryInspection? {
      if case let .read(inspection) = folder { return inspection }
      return nil
    }

    var chosen: HostedProject? {
      guard case let .chosen(connection, project) = source else { return nil }
      let path = project.trimmingCharacters(in: .whitespacesAndNewlines)
      return path.isEmpty || connection.isEmpty ? nil : HostedProject(connectionID: connection, project: path)
    }

    /// As the server has it, so its folder needn't be there to save.
    var isUntouched: Bool { saved.map { $0.base == base && $0.source == chosen } ?? false }
    var isReady: Bool { inspection != nil || isUntouched }

    var input: RegisteredProjectInput.Repository {
      .init(directory: directory, base: base, source: isUntouched ? .keep : FieldChange(chosen))
    }
  }

  /// What the Provider menu shows for the project's task provider.
  nonisolated enum ProviderChoice: Hashable, Sendable {
    case none
    case provider(IssueHost)
    case removed
    case unread
  }

  @ObservableState
  struct State: Equatable {
    var server: OpenCodeServer
    /// Nil adds a project.
    var projectID: String?
    var name = ""
    var description = ""
    var entries: [Entry] = []
    var tracker: HostedProject?
    var savedTracker: HostedProject?
    /// Nil until the server answers; stays nil if reading fails.
    var connections: [GitHostConnection]?
    var isSaving = false
    var error: String?
    var saved: RegisteredProject?
    var nextID = 0

    init(server: OpenCodeServer, project: RegisteredProject? = nil) {
      self.server = server
      guard let project else { return }
      projectID = project.id
      name = project.name
      description = project.description ?? ""
      entries = project.repositories.enumerated().map { Entry(id: $0.offset, saved: $0.element) }
      tracker = project.tracker
      savedTracker = project.tracker
      nextID = entries.count
    }

    /// What a new project is called when no name is written.
    var suggestedName: String? { entries.first?.name }

    var canSave: Bool {
      let isNamed = projectID == nil || !name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
      let isTracked = tracker.map { !$0.project.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty } ?? true
      return !isSaving && isNamed && isTracked && !entries.isEmpty && entries.allSatisfy(\.isReady)
    }

    var hasReadConnections: Bool { connections != nil }
    var gitHosts: [GitHostConnection] { (connections ?? []).filter { $0.provider != .jira } }

    /// Providers with at least one saved connection, in GitHub, GitLab, Jira order.
    var trackerProviders: [IssueHost] {
      let saved = Set((connections ?? []).map(\.provider))
      return IssueHost.allCases.filter(saved.contains)
    }

    /// The provider of the linked tracker's connection, when it is saved.
    var trackerProvider: IssueHost? {
      guard let id = tracker?.connectionID else { return nil }
      return connections?.first { $0.id == id }?.provider
    }

    /// Saved connections of the linked tracker's provider.
    var trackerAccounts: [GitHostConnection] {
      guard let provider = trackerProvider else { return [] }
      return (connections ?? []).filter { $0.provider == provider }
    }

    /// What the Provider menu currently shows.
    var trackerChoice: ProviderChoice {
      guard tracker != nil else { return .none }
      guard hasReadConnections else { return .unread }
      return trackerProvider.map(ProviderChoice.provider) ?? .removed
    }

    var input: RegisteredProjectInput {
      let tracker = tracker.map {
        HostedProject(connectionID: $0.connectionID, project: $0.project.trimmingCharacters(in: .whitespacesAndNewlines))
      }
      return RegisteredProjectInput(
        name: name.trimmingCharacters(in: .whitespacesAndNewlines),
        description: description.trimmingCharacters(in: .whitespacesAndNewlines),
        repositories: entries.map(\.input),
        tracker: tracker == savedTracker ? .keep : FieldChange(tracker)
      )
    }
  }

  enum Action: BindableAction, Equatable, Sendable {
    case binding(BindingAction<State>)
    case appeared
    case connectionsLoaded(Result<[GitHostConnection], OpenCodeClientError>)
    case folderPicked(String)
    case inspected(id: Int, Result<RepositoryInspection, OpenCodeClientError>)
    case retryTapped(Int)
    case removeTapped(Int)
    case basePicked(id: Int, String)
    case hostPicked(id: Int, connectionID: String)
    case sourceEdited(id: Int, String)
    case originTapped(Int)
    case trackerProviderPicked(IssueHost?)
    case trackerAccountPicked(String)
    case trackerEdited(String)
    case saveTapped
    case saveFinished(Result<RegisteredProject, OpenCodeClientError>)
  }

  @Dependency(\.registeredProjects) var registry
  @Dependency(\.boardClient) var board
  @Dependency(\.haptics) var haptics

  var body: some Reducer<State, Action> {
    BindingReducer()
    Reduce { state, action in
      let server = state.server
      switch action {
      case .appeared:
        let reads = state.entries.filter { $0.folder == .reading }.map { inspect($0, server) }
        return .merge(reads + [
          .request({ [board] () throws(OpenCodeClientError) in try await board.connections(server) }, Action.connectionsLoaded)
        ])

      case let .connectionsLoaded(result):
        if case let .success(connections) = result { state.connections = connections }
        return .none

      case let .inspected(id, result):
        inspected(id, result, &state)
        return .none

      case let .saveFinished(result):
        state.isSaving = false
        switch result {
        case let .success(project): state.saved = project
        case let .failure(error):
          state.error = error.summary("Couldn’t save the project")
          haptics.play(.error)
        }
        return .none

      // What is being saved stays as it was sent.
      case _ where state.isSaving:
        return .none

      case .binding:
        return .none

      case let .folderPicked(directory):
        let entry = Entry(id: state.nextID, directory: directory)
        state.nextID += 1
        state.error = nil
        state.entries.append(entry)
        return inspect(entry, server)

      case let .retryTapped(id):
        guard let index = state.entries.firstIndex(where: { $0.id == id }) else { return .none }
        state.entries[index].folder = .reading
        return inspect(state.entries[index], server)

      case let .removeTapped(id):
        state.entries.removeAll { $0.id == id }
        state.error = nil
        return .none

      case let .basePicked(id, branch):
        edit(id, &state) { $0.base = branch }
        return .none

      case let .hostPicked(id, connection):
        edit(id, &state) { entry in
          if case let .chosen(_, project) = entry.source {
            entry.source = .chosen(connectionID: connection, project: project)
          } else if let detected = entry.inspection?.detected {
            // Writing starts from the repository `origin` points at.
            entry.source = .chosen(connectionID: detected.connectionID, project: detected.project)
          } else {
            entry.source = .chosen(connectionID: connection, project: "")
          }
        }
        return .none

      case let .sourceEdited(id, project):
        edit(id, &state) { entry in
          guard case let .chosen(connection, _) = entry.source else { return }
          entry.source = .chosen(connectionID: connection, project: project)
        }
        return .none

      case let .originTapped(id):
        edit(id, &state) { $0.source = .origin }
        return .none

      case let .trackerProviderPicked(provider):
        guard let provider else {
          state.tracker = nil
          return .none
        }
        guard state.trackerProvider != provider else { return .none }
        guard let connection = state.connections?.first(where: { $0.provider == provider }) else { return .none }
        state.tracker = HostedProject(connectionID: connection.id, project: "")
        return .none

      case let .trackerAccountPicked(connection):
        guard state.tracker != nil else { return .none }
        state.tracker?.connectionID = connection
        return .none

      case let .trackerEdited(project):
        state.tracker?.project = project
        return .none

      case .saveTapped:
        guard state.canSave else { return .none }
        state.isSaving = true
        state.error = nil
        haptics.play(.confirm)
        let input = state.input
        let id = state.projectID
        return .request({ [registry] () throws(OpenCodeClientError) in
          if let id { return try await registry.update(server, id, input) }
          return try await registry.create(server, input)
        }, Action.saveFinished)
      }
    }
  }

  private func edit(_ id: Int, _ state: inout State, _ change: (inout Entry) -> Void) {
    guard let index = state.entries.firstIndex(where: { $0.id == id }) else { return }
    change(&state.entries[index])
  }

  private func inspected(_ id: Int, _ result: Result<RepositoryInspection, OpenCodeClientError>, _ state: inout State) {
    guard let index = state.entries.firstIndex(where: { $0.id == id }) else { return }
    switch result {
    case let .failure(error):
      state.entries[index].folder = .failed(error.summary("Couldn’t read the folder"))
    case let .success(inspection):
      let isRepeated = state.entries.contains {
        $0.id != id && ($0.inspection?.projectID ?? $0.saved?.projectID ?? $0.directory) == inspection.projectID
      }
      if isRepeated {
        state.entries.remove(at: index)
        state.error = "\(inspection.name) is already in the project."
        haptics.play(.warning)
        return
      }
      state.entries[index].directory = inspection.directory
      if state.entries[index].saved == nil { state.entries[index].name = inspection.name }
      // The branch saved with the project stays, whatever the folder suggests.
      state.entries[index].base = state.entries[index].base ?? inspection.base
      state.entries[index].folder = .read(inspection)
    }
  }

  private func inspect(_ entry: Entry, _ server: OpenCodeServer) -> Effect<Action> {
    let (id, directory) = (entry.id, entry.directory)
    return .request({ [registry] () throws(OpenCodeClientError) in try await registry.inspect(server, directory) }) {
      .inspected(id: id, $0)
    }
  }
}
