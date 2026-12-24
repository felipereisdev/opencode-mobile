import ComposableArchitecture
import Foundation
import Testing
@testable import OpenCode

@MainActor
struct WikiAndProjectsTests {
  private let server = OpenCodeServer(url: "http://localhost:9", username: "", password: "")

  private func page(_ version: Int) -> WikiPage {
    WikiPage(id: "w", projectID: "p", slug: "build", title: "Build", summary: "How", version: version, time: .init(created: 1, updated: 1), content: "v\(version)")
  }

  private func inspection(_ directory: String, _ projectID: String, detected: HostedProject? = nil) -> RepositoryInspection {
    RepositoryInspection(directory: directory, projectID: projectID, name: ServerPath.name(of: directory), git: true, branches: ["main", "dev"], base: "main", detected: detected)
  }

  // MARK: Wiki

  @Test func anEditOfAPageThatChangedOffersToReloadIt() async {
    let latest = page(2)
    var state = WikiEditorFeature.State(server: server, projectID: "p", page: page(1))
    state.content = "mine"
    let store = TestStore(initialState: state) {
      WikiEditorFeature()
    } withDependencies: {
      $0.wikiClient.update = { _, _, _, change throws(OpenCodeClientError) in
        #expect(change.baseVersion == 1)
        throw OpenCodeClientError(message: "HTTP 400", statusCode: 400, answer: .init(tag: "InvalidRequestError", message: "The page changed since you opened it."))
      }
      $0.wikiClient.page = { _, _, _ in latest }
    }
    store.exhaustivity = .off
    await store.send(.saveTapped)
    await store.receive(\.saveFinished)
    #expect(store.state.offersReload && store.state.content == "mine" && store.state.saved == nil)
    await store.send(.reloadTapped)
    await store.receive(\.reloaded)
    #expect(store.state.content == "v2" && store.state.page?.version == 2 && !store.state.offersReload)
  }

  @Test func aSummaryOverTheLimitCantBeSaved() {
    var state = WikiEditorFeature.State(server: server, projectID: "p")
    state.title = "Build"
    state.summary = String(repeating: "a", count: 241)
    #expect(!state.canSave)
    state.summary.removeLast()
    #expect(state.canSave)
  }

  @Test func theScanIsReadOnlyFromAServerThatScans() async {
    let scans = LockIsolated(0)
    var state = WikiFeature.State(server: server)
    state.directory.registry = .unsupported
    state.projectID = "p"
    let store = TestStore(initialState: state) { WikiFeature() } withDependencies: {
      $0.wikiClient.scan = { _, _ in
        scans.withValue { $0 += 1 }
        return WikiScan(state: .running, sessionID: "s", proposals: 0)
      }
      $0.continuousClock = TestClock()
    }
    store.exhaustivity = .off
    await store.send(.polled)
    await store.receive(\.contentsLoaded)
    #expect(scans.value == 0 && !store.state.offersScan)
    await store.send(.flagsLoaded(.success([.proactiveWiki])))
    await store.receive(\.contentsLoaded)
    #expect(scans.value == 1 && store.state.isScanning)
    await store.send(.disappeared)
  }

  @Test func anAnswerForAnotherProjectIsDropped() async {
    var state = WikiFeature.State(server: server)
    state.projectID = "p"
    let store = TestStore(initialState: state) { WikiFeature() }
    await store.send(.contentsLoaded(projectID: "old", .success(.init())))
  }

  @Test func aWikiUsesTheRegisteredProjectIDAndKeepsASelectionWhileOffered() async {
    let other = RegisteredProject(id: "o", name: "Other", repositories: [.init(directory: "/other", projectID: "other", name: "other")], time: .init(created: 1, updated: 1))
    let shop = RegisteredProject(
      id: "r", name: "Shop",
      repositories: [.init(directory: "/api", projectID: "api", name: "api"), .init(directory: "/db", projectID: "db", name: "db")],
      time: .init(created: 1, updated: 1)
    )
    let pageIDs = LockIsolated<[String]>([])
    let proposalIDs = LockIsolated<[String]>([])
    let store = TestStore(
      initialState: WikiFeature.State(server: server, usedProjects: [OpenCodeProject(id: "api", name: "api", directory: "/api")])
    ) {
      WikiFeature()
    } withDependencies: {
      $0.registeredProjects.projects = { _ in [other, shop] }
      $0.wikiClient.pages = { _, id in pageIDs.withValue { $0.append(id) }; return [] }
      $0.wikiClient.proposals = { _, id in proposalIDs.withValue { $0.append(id) }; return [] }
      $0.continuousClock = TestClock()
    }
    store.exhaustivity = .off
    await store.send(.appeared)
    await store.receive(\.projectsLoaded)
    await store.receive(\.contentsLoaded)
    #expect(store.state.projectID == "r" && store.state.project?.name == "Shop")
    #expect(pageIDs.value == ["r"] && proposalIDs.value == ["r"])

    await store.send(.projectPicked("o"))
    await store.receive(\.contentsLoaded)
    #expect(store.state.projectID == "o" && store.state.project?.name == "Other")
    #expect(pageIDs.value == ["r", "o"])

    // Reloading projects while "o" is still offered keeps the selection.
    await store.send(.projectsLoaded(.success([other, shop])))
    #expect(store.state.projectID == "o" && pageIDs.value == ["r", "o"])

    // Once "o" is no longer offered, the selection falls back to the default.
    await store.send(.projectsLoaded(.success([shop])))
    await store.receive(\.contentsLoaded)
    #expect(store.state.projectID == "r" && pageIDs.value == ["r", "o", "r"])
    await store.send(.disappeared)
  }

  @Test func anUnsupportedRegistryUsesTheCheckoutIDForTheWiki() async {
    let pageIDs = LockIsolated<[String]>([])
    let used = [OpenCodeProject(id: "web", name: "web", directory: "/web"), OpenCodeProject(id: "api", name: "api", directory: "/api")]
    let store = TestStore(initialState: WikiFeature.State(server: server, usedProjects: used)) {
      WikiFeature()
    } withDependencies: {
      $0.registeredProjects.projects = { _ throws(OpenCodeClientError) in
        throw OpenCodeClientError(message: "HTTP 404", statusCode: 404, isUnsupported: true)
      }
      $0.wikiClient.pages = { _, id in pageIDs.withValue { $0.append(id) }; return [] }
      $0.continuousClock = TestClock()
    }
    store.exhaustivity = .off
    await store.send(.appeared)
    await store.receive(\.projectsLoaded)
    await store.receive(\.contentsLoaded)
    #expect(store.state.projectID == "web" && store.state.project?.name == "web" && pageIDs.value == ["web"])
    await store.send(.disappeared)
  }

  // MARK: Projects

  @Test func aServerThatRegistersNoneOffersItsCheckouts() {
    let used = [
      OpenCodeProject(id: "web", name: "web", directory: "/web"),
      OpenCodeProject(id: "web", name: "web", directory: "/web-wt"),
      OpenCodeProject(id: "api", name: "api", directory: "/api"),
    ]
    var directory = ProjectDirectory(registry: .unsupported, used: used)
    #expect(directory.choices.map(\.directory) == ["/web", "/web-wt", "/api"])
    #expect(directory.wikis.map(\.wikiID) == ["web", "api"])
    #expect(directory.wikis.map(\.name) == ["web", "api"])
    let shop = RegisteredProject(id: "r", name: "Shop", repositories: [.init(directory: "/api", projectID: "api", name: "api"), .init(directory: "/db", projectID: "db", name: "db")], time: .init(created: 1, updated: 1))
    directory.registry = .registered([RegisteredProject(id: "o", name: "Other", repositories: [], time: .init(created: 1, updated: 1)), shop])
    #expect(directory.preferred?.id == "r", "the project of the checkout used last")
    #expect(directory.preferred?.wikiID == "r")
    #expect(directory.wikis.map(\.wikiID) == ["o", "r"])
    #expect(directory.wikis.map(\.name) == ["Other", "Shop"], "two repositories share one wiki under the project’s name")
    directory.read(.failure(.init(message: "offline")))
    #expect(directory.registered.count == 2, "a dropped connection keeps what was read")
  }

  @Test func aFormSuggestsTheBaseAndRefusesARepositoryTwice() async {
    let repo = inspection("/web", "web")
    let store = TestStore(initialState: ProjectFormFeature.State(server: server)) { ProjectFormFeature() } withDependencies: {
      $0.registeredProjects.inspect = { _, _ in repo }
    }
    store.exhaustivity = .off
    await store.send(.folderPicked("/web"))
    #expect(!store.state.canSave, "its folder isn’t read yet")
    await store.receive(\.inspected)
    #expect(store.state.canSave && store.state.entries[0].base == "main" && store.state.suggestedName == "web")
    await store.send(.folderPicked("/web/src"))
    await store.receive(\.inspected)
    #expect(store.state.entries.count == 1)
    #expect(store.state.error == "web is already in the project.")
  }

  @Test func anUntouchedRepositoryKeepsItsSourceEvenWithoutItsFolder() async {
    let source = HostedProject(connectionID: "g", project: "o/web")
    let saved = RegisteredProject(id: "r", name: "Shop", repositories: [.init(directory: "/web", projectID: "web", name: "web", base: "main", source: source)], time: .init(created: 1, updated: 1))
    let store = TestStore(initialState: ProjectFormFeature.State(server: server, project: saved)) { ProjectFormFeature() } withDependencies: {
      $0.registeredProjects.inspect = { _, _ throws(OpenCodeClientError) in throw OpenCodeClientError(message: "gone") }
    }
    store.exhaustivity = .off
    await store.send(.appeared)
    await store.receive(\.inspected)
    #expect(store.state.canSave && store.state.input.repositories?[0].source == .keep && store.state.input.tracker == .keep)
    await store.send(.originTapped(0))
    #expect(!store.state.canSave, "a change needs the folder")
    #expect(store.state.input.repositories?[0].source == .clear)
  }

  @Test func anotherRepositoryStartsFromOriginsAndTrackerFollowsProviderTransitions() async {
    let found = inspection("/web", "web", detected: HostedProject(connectionID: "g1", project: "o/web"))
    let connections = [
      GitHostConnection(id: "j1", provider: .jira, name: "Work Jira", url: "https://acme.atlassian.net", username: "a"),
      GitHostConnection(id: "g1", provider: .github, name: "Personal GitHub", url: "https://github.com", username: "a"),
      GitHostConnection(id: "g2", provider: .github, name: "Work GitHub", url: "https://github.com", username: "b"),
      GitHostConnection(id: "l1", provider: .gitlab, name: "GitLab", url: "https://gitlab.com", username: "a"),
    ]
    var state = ProjectFormFeature.State(server: server)
    var entry = ProjectFormFeature.Entry(id: 0, directory: "/web")
    entry.folder = .read(found)
    state.entries = [entry]
    state.connections = connections
    let store = TestStore(initialState: state) { ProjectFormFeature() }
    store.exhaustivity = .off

    #expect(store.state.trackerProviders == [.github, .gitlab, .jira])
    #expect(store.state.gitHosts.map(\.id) == ["g1", "g2", "l1"])

    await store.send(.hostPicked(id: 0, connectionID: "x"))
    #expect(store.state.entries[0].source == .chosen(connectionID: "g1", project: "o/web"))

    // Picking a provider links its first connection with empty text; blank text blocks saving.
    await store.send(.trackerProviderPicked(.github))
    #expect(store.state.tracker == HostedProject(connectionID: "g1", project: ""))
    #expect(store.state.trackerChoice == .provider(.github))
    #expect(store.state.trackerAccounts.map(\.id) == ["g1", "g2"])
    #expect(!store.state.canSave)

    await store.send(.trackerEdited(" acme/issues "))
    #expect(store.state.canSave && store.state.input.tracker == .set(.init(connectionID: "g1", project: "acme/issues")))

    // Picking another account of the same provider keeps the written text.
    await store.send(.trackerAccountPicked("g2"))
    #expect(store.state.tracker == HostedProject(connectionID: "g2", project: " acme/issues "))

    // Picking the provider already chosen changes nothing.
    await store.send(.trackerProviderPicked(.github))
    #expect(store.state.tracker == HostedProject(connectionID: "g2", project: " acme/issues "))

    // Picking another provider starts with its first connection and empty text.
    await store.send(.trackerProviderPicked(.jira))
    #expect(store.state.tracker == HostedProject(connectionID: "j1", project: ""))
    #expect(!store.state.canSave)
    await store.send(.trackerEdited(" ABC "))
    #expect(store.state.canSave && store.state.input.tracker == .set(.init(connectionID: "j1", project: "ABC")))

    // Picking None unlinks.
    await store.send(.trackerProviderPicked(nil))
    #expect(store.state.tracker == nil && store.state.trackerChoice == .none && store.state.canSave && store.state.input.tracker == .keep)
  }

  @Test func aTrackerWaitsForConnectionsAndHandlesARemovedAccount() async {
    let saved = RegisteredProject(
      id: "r", name: "Shop",
      repositories: [.init(directory: "/web", projectID: "web", name: "web", base: "main")],
      tracker: HostedProject(connectionID: "gone", project: "acme/issues"),
      time: .init(created: 1, updated: 1)
    )
    let gh = GitHostConnection(id: "g1", provider: .github, name: "GitHub", url: "https://github.com", username: "a")
    let store = TestStore(initialState: ProjectFormFeature.State(server: server, project: saved)) { ProjectFormFeature() }
    store.exhaustivity = .off

    // Before connections are read, do not claim the account was removed.
    #expect(!store.state.hasReadConnections)
    #expect(store.state.trackerChoice == .unread)
    #expect(store.state.trackerProvider == nil && store.state.trackerAccounts.isEmpty)
    #expect(store.state.tracker?.project == "acme/issues" && store.state.input.tracker == .keep)

    // A failed read still leaves connections unread.
    await store.send(.connectionsLoaded(.failure(.init(message: "offline"))))
    #expect(!store.state.hasReadConnections && store.state.trackerChoice == .unread)

    // Once connections are read without the saved account, show Removed Account and keep the field.
    await store.send(.connectionsLoaded(.success([gh])))
    #expect(store.state.hasReadConnections && store.state.trackerChoice == .removed)
    #expect(store.state.trackerProvider == nil && store.state.trackerAccounts.isEmpty)
    #expect(store.state.tracker?.project == "acme/issues")

    // Picking a saved provider replaces it with empty text; picking None sends clear.
    await store.send(.trackerProviderPicked(.github))
    #expect(store.state.tracker == HostedProject(connectionID: "g1", project: "") && store.state.trackerChoice == .provider(.github))
    await store.send(.trackerProviderPicked(nil))
    #expect(store.state.tracker == nil && store.state.input.tracker == .clear)
  }

  @Test func anUnlinkedFormDoesNotClaimNoAccountSavedBeforeConnectionsLoad() async {
    let store = TestStore(initialState: ProjectFormFeature.State(server: server)) { ProjectFormFeature() }
    store.exhaustivity = .off

    #expect(!store.state.hasReadConnections && store.state.trackerChoice == .none)
    await store.send(.connectionsLoaded(.failure(.init(message: "offline"))))
    #expect(!store.state.hasReadConnections)
    await store.send(.connectionsLoaded(.success([])))
    #expect(store.state.hasReadConnections && store.state.trackerProviders.isEmpty)
  }

  @Test func theProjectSheetListsRegisteredProjectsOnlyWithTheExperiment() async {
    let shop = RegisteredProject(id: "r", name: "Shop", repositories: ["web", "api"].map { .init(directory: "/\($0)", projectID: $0, name: $0) }, time: .init(created: 1, updated: 1))
    let isOn = LockIsolated(false)
    let fails = LockIsolated(true)
    let store = TestStore(initialState: FolderBrowserFeature.State(server: server)) { FolderBrowserFeature() } withDependencies: {
      $0.experimentalFeatures.isEnabled = { $0 == .board && isOn.value }
      $0.registeredProjects.projects = { _ in [shop] }
      $0.registeredProjects.folder = { _, _ throws(OpenCodeClientError) in
        if fails.value { throw OpenCodeClientError(message: "HTTP 500") }
        return "/made/shop"
      }
    }
    await store.send(.sheetAppeared)
    isOn.setValue(true)
    await store.send(.sheetAppeared)
    await store.receive(\.registeredLoaded) { $0.registered = [shop] }
    store.exhaustivity = .off
    await store.send(.registeredTapped(shop))
    await store.receive(\.registeredOpened)
    #expect(store.state.registeredError != nil && store.state.openingID == nil)
    fails.setValue(false)
    await store.send(.registeredTapped(shop))
    await store.receive(.delegate(.selected("/made/shop")))
  }

  @Test func aSessionOnSeveralRepositoriesOpensInTheFolderTheServerMakes() async throws {
    var client = RegisteredProjectClient()
    client.folder = { _, id in "/made/\(id)" }
    var project = RegisteredProject(id: "r", name: "Shop", repositories: [.init(directory: "/web", projectID: "web", name: "web")], time: .init(created: 1, updated: 1))
    #expect(try await client.sessionFolder(server, project) == "/web")
    project.repositories.append(.init(directory: "/api", projectID: "api", name: "api"))
    #expect(try await client.sessionFolder(server, project) == "/made/r")
  }
}
