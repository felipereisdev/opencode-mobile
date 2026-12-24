import Foundation
import Testing
@testable import OpenCode

/// Where a task sits on the board and what it says (`BoardRules.swift`), and
/// the wire types, from answers a real server gave.
struct BoardRulesTests {
  nonisolated static func task(_ id: String = "t", _ change: (inout BoardTask) -> Void = { _ in }) -> BoardTask {
    var task = BoardTask(
      id: id, projectID: "p", directory: "/repo",
      repositories: [.init(name: "repo", directory: "/repo", projectID: "p")],
      title: id, status: .todo, time: RecordTime(created: 1, updated: 1)
    )
    change(&task)
    return task
  }

  private func pull(_ state: BoardTask.PullRequest.State?, _ change: (inout BoardTask.PullRequest) -> Void = { _ in }) -> BoardTask.PullRequest {
    var pull = BoardTask.PullRequest(url: "https://example.com/pull/7", number: 7, state: state)
    change(&pull)
    return pull
  }

  @Test(arguments: [
    (BoardTask.Status.todo, nil, nil, BoardColumn.todo),
    (.queued, nil, .direct, .todo),
    (.running, .plan, nil, .progress),
    (.running, .implement, .direct, .progress),
    (.awaitingPlan, .plan, nil, .progress),
    (.running, .review, nil, .review),
    (.failed, .qa, nil, .review),
    (.failed, .implement, nil, .progress),
    (.awaitingPublish, .qa, nil, .review),
    (.publishing, nil, .direct, .review),
    (.done, .qa, nil, .done),
  ] as [(BoardTask.Status, BoardTask.Stage?, BoardTask.Run?, BoardColumn)])
  func aTaskSitsInTheColumnOfItsStage(status: BoardTask.Status, stage: BoardTask.Stage?, run: BoardTask.Run?, column: BoardColumn) {
    #expect(Self.task { $0.status = status; $0.stage = stage; $0.run = run }.column == column)
  }

  @Test func anOpenPullRequestKeepsATaskInReview() {
    var task = Self.task { $0.status = .done }
    task.repositories[0].pullRequest = pull(.open)
    #expect(task.column == .review)
    #expect(task.trail().text == "PR open")
    task.repositories[0].pullRequest = pull(.merged)
    #expect(task.column == .done)
    #expect(task.trail().text == "Merged")
  }

  @Test func severalPullRequestsAreMergedOnlyOnceAllAre() {
    var task = Self.task { $0.status = .done }
    task.repositories = ["a", "b"].map { .init(name: $0, directory: "/\($0)", projectID: $0) }
    task.repositories[0].pullRequest = pull(.merged)
    task.repositories[1].pullRequest = pull(nil)
    #expect(task.pullRequestState == nil)
    task.repositories[1].pullRequest = pull(.closed)
    #expect(task.pullRequestState == .closed)
    task.repositories[1].pullRequest = pull(.merged)
    #expect(task.pullRequestState == .merged)
  }

  @Test func theBoardOpensWhereAPersonIsNeeded() {
    let running = Self.task("r") { $0.status = .running; $0.stage = .implement }
    let publish = Self.task("p") { $0.status = .awaitingPublish }
    let todo = Self.task("t")
    #expect(BoardColumn.start([]) == nil)
    #expect(BoardColumn.start([todo]) == .todo)
    #expect(BoardColumn.start([todo, running]) == .progress)
    #expect(BoardColumn.start([todo, running, publish]) == .review)
  }

  @Test func failureOutranksApproval() {
    let tasks = [
      Self.task("a") { $0.status = .awaitingPlan; $0.stage = .plan },
      Self.task("b") { $0.status = .failed; $0.stage = .implement },
    ]
    #expect(BoardTask.need(in: .progress, of: tasks) == .failed)
    #expect(BoardTask.need(in: .done, of: tasks) == nil)
  }

  @Test func theTrailNamesTheStageSubtaskAndBlocker() {
    #expect(Self.task { $0.status = .running; $0.stage = .plan }.trail().text == "Plan · Running")
    #expect(Self.task { $0.status = .running; $0.run = .direct }.trail() == BoardTrail(text: "Direct · Running", tone: .quiet, stages: nil))
    let split = Self.task {
      $0.status = .running
      $0.stage = .implement
      $0.stages.plan = .succeeded
      $0.subtasks = [
        .init(id: "1", title: "One", state: .succeeded), .init(id: "2", title: "Two", state: .reviewing),
        .init(id: "3", title: "Three", state: .pending),
      ]
    }
    #expect(split.trail().text == "Review 2/3 · Running")
    #expect(split.trail().doneCount == 1)
    let blocker = Self.task("Login")
    let waiting = Self.task { $0.status = .queued; $0.dependsOn = ["gone", "Login"] }
    #expect(waiting.trail(in: [blocker]).text == "Waiting for Login")
    #expect(waiting.trail(in: [Self.task("Login") { $0.status = .done }]).text == "Queued")
  }

  @Test func usageReadsAsMoneyThenTokens() {
    func usage(_ cost: Double, _ input: Double) -> BoardTask.Usage { .init(cost: cost, tokens: .init(input: input)) }
    #expect(usage(0, 0).cardText == nil)
    #expect(usage(0, 1).cardText == "1 token")
    #expect(usage(0.004, 10).cardText?.hasPrefix("<") == true)
    let cents = usage(1.239, 10).cardText?.filter(\.isNumber)
    #expect(cents == "124", "two decimals, whatever the region’s separator")
  }

  @Test func onlyAnIdleTaskCanBeDeleted() {
    #expect(Self.task().canDelete)
    #expect(!Self.task { $0.status = .publishing }.canDelete)
    #expect(Self.task { $0.status = .publishing }.primaryAction == nil)
    #expect(Self.task { $0.status = .awaitingPublish }.primaryAction == .publish)
  }

  // MARK: Wire

  @Test func aNewTaskDecodesWithoutWhatItHasntGotYet() throws {
    let json = #"{"id":"tsk_1","project":"rpj_1","projectID":"p","directory":"/a","repositories":[{"name":"a","directory":"/a","projectID":"p","base":"main"}],"title":"Add a login page","description":"**Goal**","kind":"feature","status":"todo","stages":{"plan":"pending","implement":"pending","review":"pending","qa":"pending"},"position":0,"subtasks":[],"dependsOn":[],"comments":0,"attachments":0,"time":{"created":1798126319120,"updated":1798126319120}}"#
    let task = try JSONDecoder().decode(BoardTask.self, from: Data(json.utf8))
    #expect(task.kind == .feature && task.run == nil && task.usage == nil && task.column == .todo)
  }

  @Test func settingsReadModelsByFieldAndAKeyAsAFlag() throws {
    let json = #"{"planModel":{"id":"m","providerID":"p"},"autonomy":"cautious","autoApprovePlan":true,"autoPublish":false,"jevKey":true}"#
    let settings = try JSONDecoder().decode(BoardSettings.self, from: Data(json.utf8))
    #expect(settings.models[.plan]?.id == "m" && settings.models[.qa] == nil)
    #expect(settings.hasJevKey && settings.autonomy == .cautious)
  }

  @Test func aChangeSendsOnlyWhatChangedAndNullToClear() throws {
    func json(_ value: some Encodable) throws -> String {
      let encoder = JSONEncoder()
      encoder.outputFormatting = [.sortedKeys, .withoutEscapingSlashes]
      return String(decoding: try encoder.encode(value), as: UTF8.self)
    }
    #expect(try json(BoardTaskChange(kind: .clear)) == #"{"kind":null}"#)
    #expect(try json(BoardTaskChange(title: "New")) == #"{"title":"New"}"#)
    #expect(try json(BoardSettingsChange.model(.qa, nil)) == #"{"qaModel":null}"#)
    #expect(try json(BoardSettingsChange.jevKey(nil)) == #"{"jevKey":null}"#)
    #expect(try json(RegisteredProjectInput(name: "A", repositories: [.init(directory: "/a", base: "main", source: .clear)]))
      == #"{"name":"A","repositories":[{"base":"main","directory":"/a","source":null}]}"#)
  }

  @Test func aRefusalKeepsTheServersWords() {
    let body = Data(#"{"_tag":"TaskRepositoryError","message":"Choose the repository in Projects."}"#.utf8)
    let error = OpenCodeClientError(message: "The server returned HTTP 409", statusCode: 409, answer: .init(body: body))
    #expect(error.isRepositoryMissing)
    #expect(error.summary("Couldn’t load the issues") == "Couldn’t load the issues. Choose the repository in Projects.")
    #expect(OpenCodeClientError.Answer(body: Data("oops".utf8)) == nil)
  }

  // MARK: Markdown

  @Test func formattingWrapsWordsAndStartsLines() {
    #expect(MarkdownFormat.bold.apply(to: "a word", selection: 2..<6) == .init(text: "a **word**", selection: 4..<8))
    #expect(MarkdownFormat.list.apply(to: "one\ntwo", selection: 1..<5) == .init(text: "- one\n- two", selection: 3..<9))
    #expect(MarkdownFormat.link.apply(to: "site", selection: 0..<4) == .init(text: "[site]()", selection: 7..<7))
    #expect(MarkdownFormat.bold.apply(to: "a", selection: 9..<12).text == "a****", "a stale selection never crashes")
    #expect(MarkdownFormat.insert("![x](y)", into: "ab", at: 1).text == "a\n![x](y)\nb")
  }

  @Test func onlyATasksFilesAreBlobs() {
    #expect(BlobReference("attachments/blob_1/a.png")?.id == "blob_1")
    #expect(BlobReference("https://example.com/attachments/x") == nil)
    #expect(BlobReference("attachments//a.png") == nil)
  }
}
