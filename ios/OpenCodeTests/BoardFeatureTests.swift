import ComposableArchitecture
import Foundation
import Testing
@testable import OpenCode

@MainActor
struct BoardFeatureTests {
  private let server = OpenCodeServer(url: "http://localhost:9", username: "", password: "")
  private let project = RegisteredProject(
    id: "r", name: "Shop",
    repositories: [.init(directory: "/web", projectID: "web", name: "web"), .init(directory: "/api", projectID: "api", name: "api")],
    tracker: HostedProject(connectionID: "j", project: "ABC"), time: RecordTime(created: 1, updated: 1)
  )
  nonisolated private static let refusal = OpenCodeClientError(
    message: "HTTP 400", statusCode: 400, answer: .init(tag: "InvalidRequestError", message: "The branch already exists.")
  )

  private func page(_ numbers: [Int], more: Bool = false, taken: Set<Int> = []) -> BoardIssuePage {
    BoardIssuePage(
      host: .github, project: "o/r",
      issues: numbers.map { BoardIssue(number: $0, title: "Issue \($0)", url: "u", taskID: taken.contains($0) ? "t" : nil) },
      labels: ["bug"], more: more
    )
  }

  // MARK: Board

  @Test func theFirstTasksChooseTheColumnAndAPollNeverMovesIt() async {
    let clock = TestClock()
    let failed = BoardRulesTests.task("a") { $0.status = .failed; $0.stage = .implement }
    let tasks = LockIsolated([failed])
    let store = TestStore(initialState: BoardFeature.State(server: server)) { BoardFeature() } withDependencies: {
      $0.boardClient.tasks = { _ in tasks.value }
      $0.continuousClock = clock
    }
    store.exhaustivity = .off
    await store.send(.appeared)
    await store.receive(\.tasksLoaded)
    #expect(store.state.column == .progress)
    await store.send(.columnPicked(.done))
    tasks.setValue([BoardRulesTests.task("b") { $0.status = .awaitingPublish }])
    await clock.advance(by: WorkspacePolling.boardIdle)
    await store.receive(\.polled)
    await store.receive(\.tasksLoaded)
    #expect(store.state.column == .done && store.state.tasks.map(\.id) == ["b"])
    await store.send(.disappeared)
    await store.finish()
  }

  @Test func aServerWithoutABoardIsntPolled() async {
    let store = TestStore(initialState: BoardFeature.State(server: server)) { BoardFeature() } withDependencies: {
      $0.boardClient.tasks = { _ throws(OpenCodeClientError) in
        throw OpenCodeClientError(message: "HTTP 404", statusCode: 404, isUnsupported: true)
      }
      $0.continuousClock = TestClock()
    }
    store.exhaustivity = .off
    await store.send(.appeared)
    await store.receive(\.tasksLoaded)
    #expect(store.state.isUnsupported && !store.state.canCreate)
    await store.finish()
  }

  @Test func anActionFiresOnceAndSaysWhyItFailed() async {
    let starts = LockIsolated(0)
    let server = TestClock()
    var state = BoardFeature.State(server: self.server)
    state.tasks = [BoardRulesTests.task("a")]
    let store = TestStore(initialState: state) { BoardFeature() } withDependencies: {
      $0.boardClient.start = { _, _, _ throws(OpenCodeClientError) in
        starts.withValue { $0 += 1 }
        try? await server.sleep(for: .seconds(1))
        throw Self.refusal
      }
      $0.continuousClock = TestClock()
    }
    store.exhaustivity = .off
    await store.send(.startTapped(taskID: "a", .direct))
    await store.send(.startTapped(taskID: "a", .direct))
    #expect(store.state.busyIDs == ["a"])
    await server.advance(by: .seconds(1))
    await store.receive(\.actionFinished)
    #expect(starts.value == 1)
    #expect(store.state.busyIDs.isEmpty)
    #expect(store.state.actionError == "Couldn’t start the task. The branch already exists.")
    await store.send(.disappeared)
  }

  @Test func aProjectFiltersItsTasks() {
    var state = BoardFeature.State(server: server)
    state.directory.registry = .registered([project])
    state.tasks = [
      BoardRulesTests.task("mine") { $0.project = "r" },
      BoardRulesTests.task("older") { $0.projectID = "api" },
      BoardRulesTests.task("other") { $0.project = "x"; $0.projectID = "api" },
    ]
    state.projectID = "r"
    #expect(Set(state.shownTasks.map(\.id)) == ["mine", "older"])
    #expect(state.directory.name(of: state.tasks[0]) == "Shop")
  }

  // MARK: New task

  @Test func aTaskWithFilesIsDescribedOnlyOnceTheyAreAttached() async {
    let calls = LockIsolated<[String]>([])
    var state = NewTaskFeature.State(server: server, choices: [ProjectChoice(project)], projectID: nil)
    state.title = " Login "
    let kept = BoardUpload(blobID: "b1", name: "a.png", mime: "image/png")
    state.files = [kept, BoardUpload(blobID: "b2", name: "b.png", mime: "image/png")]
    state.notes = kept.markdown
    let store = TestStore(initialState: state) { NewTaskFeature() } withDependencies: {
      $0.boardClient.create = { _, task in
        calls.withValue { $0.append("create \(task.title) \(task.project ?? "") describe=\(task.describe == true)") }
        return BoardRulesTests.task("made")
      }
      $0.boardClient.attach = { _, id, upload in calls.withValue { $0.append("attach \(id) \(upload.blobID)") } }
      $0.boardClient.describe = { _, id in calls.withValue { $0.append("describe \(id)") } }
    }
    store.exhaustivity = .off
    await store.send(.createTapped)
    await store.receive(\.createFinished)
    #expect(calls.value == ["create Login r describe=false", "attach made b1", "describe made"])
    #expect(store.state.created?.id == "made")
  }

  @Test func aRefusedTaskKeepsItsForm() async {
    var state = NewTaskFeature.State(server: server, choices: [ProjectChoice(project)], projectID: nil)
    state.title = "Login"
    let store = TestStore(initialState: state) { NewTaskFeature() } withDependencies: {
      $0.boardClient.create = { _, _ throws(OpenCodeClientError) in throw Self.refusal }
    }
    store.exhaustivity = .off
    await store.send(.createTapped)
    await store.receive(\.createFinished)
    #expect(store.state.created == nil && store.state.title == "Login" && store.state.canCreate)
    #expect(store.state.error == "Couldn’t create the task. The branch already exists.")
  }

  // MARK: Import

  private func importStore(
    _ issues: @escaping @Sendable (BoardIssueQuery) throws(OpenCodeClientError) -> BoardIssuePage,
    importIssue: @escaping @Sendable (Int) throws(OpenCodeClientError) -> Void = { _ in }
  ) -> TestStoreOf<IssueImportFeature> {
    let choice = ProjectChoice(project)
    let store = TestStore(initialState: IssueImportFeature.State(server: server, choices: [choice], project: choice)) {
      IssueImportFeature()
    } withDependencies: {
      $0.boardClient.issues = { _, query throws(OpenCodeClientError) in try issues(query) }
      $0.boardClient.importIssue = { _, issue throws(OpenCodeClientError) in try importIssue(issue.number) }
      $0.continuousClock = ImmediateClock()
    }
    store.exhaustivity = .off
    return store
  }

  @Test func aProjectWithATrackerStartsThereAndPagesDontRepeat() async {
    let first = page([1, 2], more: true, taken: [2]), second = page([2, 3])
    let store = importStore { query throws(OpenCodeClientError) in
      #expect(query.tracker)
      return query.page == 1 ? first : second
    }
    await store.send(.appeared)
    await store.receive(\.listed)
    await store.send(.toggled(2))
    #expect(store.state.pickedCount == 0, "one already on the board can’t be picked")
    await store.send(.moreRequested)
    await store.receive(\.listed)
    guard case let .listed(list) = store.state.phase else { Issue.record("not listed"); return }
    #expect(list.issues.map(\.number) == [1, 2, 3] && list.more == .none)
  }

  @Test func aLateAnswerToAnOlderFilterIsDropped() async {
    let answer = page([1])
    let store = importStore { _ throws(OpenCodeClientError) in answer }
    await store.send(.appeared)
    await store.receive(\.listed)
    let asked = store.state.asked
    await store.send(.assignedChanged(true))
    await store.receive(\.listed)
    #expect(store.state.asked == asked + 1)
    await store.send(.listed(asked: asked, page: 1, .success(page([9]))))
    #expect(store.state.phase == .listed(.init(issues: answer.issues)))
  }

  @Test func issuesImportInOrderAndFailuresAreListed() async {
    let answer = page([3, 1, 2])
    let tried = LockIsolated<[Int]>([])
    let store = importStore({ _ throws(OpenCodeClientError) in answer }, importIssue: { number throws(OpenCodeClientError) in
      tried.withValue { $0.append(number) }
      if number == 1 { throw Self.refusal }
    })
    await store.send(.appeared)
    await store.receive(\.listed)
    await store.send(.allToggled)
    await store.send(.importTapped)
    #expect(!store.state.isBrowsing)
    for _ in 0..<3 { await store.receive(\.imported) }
    #expect(tried.value == [3, 1, 2])
    #expect(store.state.phase == .finished(imported: 2, [.init(number: 1, title: "Issue 1", reason: "The branch already exists.")]))
    #expect(store.state.addedTasks && !store.state.isDone)
  }

  @Test func aProjectWithoutARepositorySaysSo() async {
    let store = importStore { _ throws(OpenCodeClientError) in
      throw OpenCodeClientError(message: "HTTP 409", statusCode: 409, answer: .init(tag: "TaskRepositoryError", message: "Choose the repository."))
    }
    await store.send(.appeared)
    await store.receive(\.listed)
    #expect(store.state.phase == .noRepository("Choose the repository."))
  }

  @Test func theImportMenuNamesTheTrackerByItsProvider() async {
    let githubProject = RegisteredProject(
      id: "r2", name: "App",
      repositories: [.init(directory: "/app", projectID: "app", name: "app")],
      tracker: HostedProject(connectionID: "g1", project: "acme/issues"),
      time: RecordTime(created: 1, updated: 1)
    )
    let choice = ProjectChoice(githubProject)
    let jiraChoice = ProjectChoice(project)
    let answer = page([1])
    let connections = LockIsolated<Result<[GitHostConnection], OpenCodeClientError>>(.failure(.init(message: "offline")))
    let store = TestStore(initialState: IssueImportFeature.State(server: server, choices: [choice, jiraChoice], project: choice)) {
      IssueImportFeature()
    } withDependencies: {
      $0.boardClient.issues = { _, _ in answer }
      $0.boardClient.connections = { _ throws(OpenCodeClientError) in try connections.value.get() }
      $0.continuousClock = ImmediateClock()
    }
    store.exhaustivity = .off

    // While unread, show just the tracker's project text.
    #expect(store.state.trackerTitle == "acme/issues")

    // A failure reading connections shows no error and does not block listing issues.
    await store.send(.appeared)
    await store.receive(\.listed)
    await store.receive(\.connectionsLoaded)
    #expect(store.state.phase == .listed(.init(issues: answer.issues)))
    #expect(store.state.trackerTitle == "acme/issues")

    // Known connections name the provider and project.
    await store.send(.connectionsLoaded(.success([
      GitHostConnection(id: "g1", provider: .github, name: "GitHub", url: "https://github.com", username: "a"),
      GitHostConnection(id: "j", provider: .jira, name: "Jira", url: "https://acme.atlassian.net", username: "a"),
    ])))
    #expect(store.state.trackerTitle == "GitHub · acme/issues")
    await store.send(.projectPicked(jiraChoice))
    await store.receive(\.listed)
    #expect(store.state.trackerTitle == "Jira · ABC")

    // When the tracker's account is gone, fall back to the project text alone.
    await store.send(.connectionsLoaded(.success([
      GitHostConnection(id: "other", provider: .gitlab, name: "GitLab", url: "https://gitlab.com", username: "a"),
    ])))
    #expect(store.state.trackerTitle == "ABC")
  }

  // MARK: Settings

  @Test func aFailedKeyStaysToFixAndASavedOneIsDropped() async {
    let fails = LockIsolated(true)
    var state = BoardSettingsFeature.State(server: server)
    state.settings = BoardSettings()
    state.jevKey = "secret"
    let store = TestStore(initialState: state) { BoardSettingsFeature() } withDependencies: {
      $0.boardClient.updateSettings = { _, _ throws(OpenCodeClientError) in
        if fails.value { throw Self.refusal }
        return BoardSettings(hasJevKey: true)
      }
    }
    store.exhaustivity = .off
    await store.send(.keySaved)
    await store.receive(\.settingSaved)
    #expect(store.state.jevKey == "secret" && store.state.error != nil)
    fails.setValue(false)
    await store.send(.keySaved)
    await store.receive(\.settingSaved)
    #expect(store.state.jevKey.isEmpty && store.state.settings?.hasJevKey == true)
  }

  @Test func aConnectionFormAsksForWhatItsHostNeeds() {
    var form = BoardSettingsFeature.ConnectionForm(provider: .jira, name: "Jira", url: "http://jira.example", token: "t")
    #expect(!form.canSave && form.isInsecure)
    form.email = "a@example.com"
    #expect(form.canSave)
    let rename = BoardSettingsFeature.ConnectionForm(id: "c", name: "Work")
    #expect(rename.canSave, "a rename keeps the saved token")
  }
}
