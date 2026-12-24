import ComposableArchitecture
import Foundation

/// The board's settings: the model of each role, for every project or for
/// one; the autopilot; and the hosts issues and pull requests are on.
@Reducer
struct BoardSettingsFeature {
  /// A connection being added, or a saved one being renamed or given a new token.
  nonisolated struct ConnectionForm: Equatable, Sendable {
    /// Nil adds one.
    var id: String?
    var provider = IssueHost.github
    var name = ""
    var url = IssueHost.github.defaultAddress
    var email = ""
    var token = ""
    var isSaving = false
    var error: String?

    /// The token would travel unencrypted.
    var isInsecure: Bool { url.trimmingCharacters(in: .whitespaces).lowercased().hasPrefix("http://") }

    var canSave: Bool {
      func isWritten(_ text: String) -> Bool { !text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty }
      guard !isSaving, isWritten(name) else { return false }
      return id != nil || (isWritten(url) && isWritten(token) && (provider != .jira || isWritten(email)))
    }
  }

  @ObservableState
  struct State: Equatable {
    var server: OpenCodeServer
    var projects: [RegisteredProject]
    var flags: Set<ServerFlag>
    var settings: BoardSettings?
    var wiki: WikiSettings?
    var connections: [GitHostConnection]?
    var models = ModelChoices()
    /// Nil sets every project's models.
    var scopeID: String?
    var loadError: String?
    var connectionsError: String?
    var error: String?
    /// The key being pasted; dropped once it's saved.
    var jevKey = ""
    var isTestingKey = false
    /// Changes in flight, by what they change.
    var saving: Set<String> = []
    var form: ConnectionForm?
    var pendingRemoval: GitHostConnection?

    init(server: OpenCodeServer, projects: [RegisteredProject] = [], flags: Set<ServerFlag> = []) {
      self.server = server
      self.projects = projects
      self.flags = flags
    }

    var scope: RegisteredProject? { projects.first { $0.id == scopeID } }

    /// The wiki's agent runs only on a server that proposes pages by itself.
    var roles: [BoardRole] { BoardRole.allCases.filter { $0 != .wiki || flags.contains(.proactiveWiki) } }

    func model(_ role: BoardRole) -> OpenCodeModelRef? { scopeID == nil ? settings?.models[role] : scope?.models[role] }

    /// What no model means for the role: a project follows every project's.
    func emptyTitle(_ role: BoardRole) -> String {
      guard scopeID != nil else { return "Default" }
      return settings?.models[role].map { "Inherits: \(models.title($0))" } ?? "Inherits Default"
    }
  }

  enum Action: BindableAction, Equatable, Sendable {
    case binding(BindingAction<State>)
    case appeared
    case retryTapped
    case settingsLoaded(Result<BoardSettings, OpenCodeClientError>)
    case wikiLoaded(Result<WikiSettings, OpenCodeClientError>)
    case modelsLoaded(Result<OpenCodeModelCatalog, OpenCodeClientError>)
    case connectionsLoaded(Result<[GitHostConnection], OpenCodeClientError>)
    case scopePicked(String?)
    case modelPicked(BoardRole, OpenCodeModelRef?)
    case projectSaved(role: BoardRole, Result<RegisteredProject, OpenCodeClientError>)
    case autonomyPicked(BoardSettings.Autonomy)
    case approvesPlansChanged(Bool)
    case publishesChanged(Bool)
    case curatesChanged(Bool)
    case keySaved
    case keyRemoved
    case settingSaved(key: String, Result<BoardSettings, OpenCodeClientError>)
    case curateSaved(Result<WikiSettings, OpenCodeClientError>)
    case addConnectionTapped
    case editConnectionTapped(GitHostConnection)
    case providerPicked(IssueHost)
    case connectionEdited(ConnectionForm)
    case connectionCancelled
    case connectionSubmitted
    case connectionSaved(OpenCodeClientError?)
    case removeConnectionTapped(GitHostConnection)
    case removeConnectionCancelled
    case removeConnectionConfirmed
    case connectionRemoved(id: String, OpenCodeClientError?)
    case errorDismissed
  }

  @Dependency(\.boardClient) var board
  @Dependency(\.wikiClient) var wiki
  @Dependency(\.registeredProjects) var registry
  @Dependency(\.openCodeClient) var openCodeClient
  @Dependency(\.haptics) var haptics

  static let keySetting = "jevKey"
  static let curateSetting = "curate"

  var body: some Reducer<State, Action> {
    BindingReducer()
    Reduce { state, action in
      let server = state.server
      switch action {
      case .binding:
        return .none

      case .appeared, .retryTapped:
        state.loadError = nil
        state.connectionsError = nil
        return .merge(
          .request({ [board] () throws(OpenCodeClientError) in try await board.settings(server) }, Action.settingsLoaded),
          .request({ [wiki] () throws(OpenCodeClientError) in try await wiki.settings(server) }, Action.wikiLoaded),
          .request({ [openCodeClient] () throws(OpenCodeClientError) in try await openCodeClient.modelCatalog(server, nil) }, Action.modelsLoaded),
          readConnections(server)
        )

      case let .settingsLoaded(result):
        switch result {
        case let .success(settings): state.settings = settings
        case let .failure(error): state.loadError = error.summary("Couldn’t load the board settings")
        }
        return .none

      case let .wikiLoaded(result):
        if case let .success(settings) = result { state.wiki = settings }
        return .none

      case let .modelsLoaded(result):
        if case let .success(catalog) = result { state.models.models = catalog.models }
        return .none

      case let .connectionsLoaded(result):
        switch result {
        case let .success(connections):
          state.connections = connections
          state.connectionsError = nil
        case let .failure(error):
          state.connectionsError = error.summary("Couldn’t load the connections")
        }
        return .none

      case let .scopePicked(id):
        state.scopeID = id
        return .none

      case let .modelPicked(role, model):
        guard model != state.model(role) else { return .none }
        guard let scope = state.scope else {
          return save(.model(role, model), key: role.rawValue, &state)
        }
        guard state.saving.insert(role.rawValue).inserted else { return .none }
        haptics.play(.selection)
        let input = RegisteredProjectInput(models: RoleModelChange(role: role, model: model))
        return .request({ [registry] () throws(OpenCodeClientError) in try await registry.update(server, scope.id, input) }) {
          .projectSaved(role: role, $0)
        }

      case let .projectSaved(role, result):
        state.saving.remove(role.rawValue)
        switch result {
        case let .success(project):
          if let index = state.projects.firstIndex(where: { $0.id == project.id }) { state.projects[index] = project }
        case let .failure(error):
          fail(&state, error.summary("Couldn’t save the model"))
        }
        return .none

      case let .autonomyPicked(autonomy):
        guard autonomy != state.settings?.autonomy else { return .none }
        return save(.autonomy(autonomy), key: "autonomy", &state)

      case let .approvesPlansChanged(on):
        return save(.autoApprovePlan(on), key: "autoApprovePlan", &state)

      case let .publishesChanged(on):
        return save(.autoPublish(on), key: "autoPublish", &state)

      case let .curatesChanged(on):
        guard state.saving.insert(Self.curateSetting).inserted else { return .none }
        haptics.play(.selection)
        return .request({ [wiki] () throws(OpenCodeClientError) in try await wiki.updateSettings(server, WikiSettings(autoCurate: on)) }, Action.curateSaved)

      case let .curateSaved(result):
        state.saving.remove(Self.curateSetting)
        switch result {
        case let .success(settings): state.wiki = settings
        case let .failure(error): fail(&state, error.summary("Couldn’t save the wiki setting"))
        }
        return .none

      case .keySaved:
        let key = state.jevKey.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !key.isEmpty else { return .none }
        state.isTestingKey = true
        return save(.jevKey(key), key: Self.keySetting, &state)

      case .keyRemoved:
        return save(.jevKey(nil), key: Self.keySetting, &state)

      case let .settingSaved(key, result):
        state.saving.remove(key)
        if key == Self.keySetting { state.isTestingKey = false }
        switch result {
        case let .success(settings):
          state.settings = settings
          if key == Self.keySetting { state.jevKey = "" }
        case let .failure(error):
          fail(&state, error.summary(key == Self.keySetting ? "Couldn’t save the key" : "Couldn’t save the board settings"))
        }
        return .none

      case .addConnectionTapped:
        state.form = ConnectionForm()
        return .none

      case let .editConnectionTapped(connection):
        state.form = ConnectionForm(id: connection.id, provider: connection.provider, name: connection.name, url: connection.url)
        return .none

      case let .providerPicked(provider):
        guard var form = state.form, form.id == nil, form.provider != provider else { return .none }
        // An address the person wrote stays.
        if form.url.isEmpty || form.url == form.provider.defaultAddress { form.url = provider.defaultAddress }
        form.provider = provider
        form.error = nil
        state.form = form
        return .none

      case let .connectionEdited(form):
        guard state.form?.isSaving == false else { return .none }
        state.form = form
        return .none

      case .connectionCancelled:
        state.form = nil
        return .none

      case .connectionSubmitted:
        guard var form = state.form, form.canSave else { return .none }
        form.isSaving = true
        form.error = nil
        state.form = form
        haptics.play(.confirm)
        func written(_ text: String) -> String { text.trimmingCharacters(in: .whitespacesAndNewlines) }
        let token = written(form.token)
        if let id = form.id {
          let change = GitHostConnectionChange(name: written(form.name), token: token.isEmpty ? nil : token)
          return finish(Action.connectionSaved) { [board] () throws(OpenCodeClientError) in try await board.updateConnection(server, id, change) }
        }
        let connection = NewGitHostConnection(
          provider: form.provider, name: written(form.name), url: written(form.url),
          email: form.provider == .jira ? written(form.email) : nil, token: token
        )
        return finish(Action.connectionSaved) { [board] () throws(OpenCodeClientError) in try await board.addConnection(server, connection) }

      case let .connectionSaved(error):
        guard let error else {
          state.form = nil
          return readConnections(server)
        }
        state.form?.isSaving = false
        state.form?.error = error.summary("Couldn’t save the connection")
        haptics.play(.error)
        return .none

      case let .removeConnectionTapped(connection):
        state.pendingRemoval = connection
        return .none

      case .removeConnectionCancelled:
        state.pendingRemoval = nil
        return .none

      case .removeConnectionConfirmed:
        guard let id = state.pendingRemoval?.id else { return .none }
        state.pendingRemoval = nil
        guard state.saving.insert(id).inserted else { return .none }
        haptics.play(.confirm)
        return finish({ .connectionRemoved(id: id, $0) }) { [board] () throws(OpenCodeClientError) in try await board.deleteConnection(server, id) }

      case let .connectionRemoved(id, error):
        state.saving.remove(id)
        if let error { fail(&state, error.summary("Couldn’t remove the connection")) }
        return readConnections(server)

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

  private func save(_ change: BoardSettingsChange, key: String, _ state: inout State) -> Effect<Action> {
    guard state.saving.insert(key).inserted else { return .none }
    state.error = nil
    haptics.play(.selection)
    let server = state.server
    return .request({ [board] () throws(OpenCodeClientError) in try await board.updateSettings(server, change) }) {
      .settingSaved(key: key, $0)
    }
  }

  private func readConnections(_ server: OpenCodeServer) -> Effect<Action> {
    .request({ [board] () throws(OpenCodeClientError) in try await board.connections(server) }, Action.connectionsLoaded)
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

nonisolated extension IssueHost {
  /// Where most people's account is; the other hosts have none.
  var defaultAddress: String { self == .github ? "https://github.com" : "" }

  var addressPrompt: String {
    switch self {
    case .github: "https://github.com"
    case .gitlab: "https://gitlab.example.com"
    case .jira: "https://acme.atlassian.net"
    }
  }

  var tokenPrompt: String {
    switch self {
    case .github: "ghp_… or github_pat_…"
    case .gitlab: "glpat-…"
    case .jira: "ATATT…"
    }
  }

  var tokenHint: String {
    switch self {
    case .github: "Needs Issues, Pull requests, Checks and Actions read permissions, or the classic repo scope."
    case .gitlab: "Needs the api scope."
    case .jira: "A Jira Cloud API token, from your Atlassian account’s security settings. A token with scopes needs read:jira-work, read:jira-user and write:jira-work."
    }
  }
}

nonisolated extension BoardSettings.Autonomy {
  var title: String {
    switch self {
    case .off: "Off"
    case .cautious: "Cautious"
    case .balanced: "Balanced"
    case .high: "High"
    }
  }
}
