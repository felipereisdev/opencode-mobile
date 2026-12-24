import ComposableArchitecture
import Foundation
import Testing
@testable import OpenCode

/// Marks, pins and switches of its own for each test: the app's are shared
/// by every test that runs beside it.
nonisolated private struct OwnStorageTrait: SuiteTrait, TestTrait, TestScoping, Sendable {
  var isRecursive: Bool { true }

  @concurrent
  func provideScope(
    for test: Testing.Test,
    testCase: Testing.Test.Case?,
    performing function: @concurrent @Sendable () async throws -> Void
  ) async throws {
    let name = "settling-\(UUID().uuidString)"
    defer { UserDefaults.standard.removePersistentDomain(forName: name) }
    try await withDependencies {
      $0.defaultInMemoryStorage = InMemoryStorage()
      $0.defaultFileStorage = .inMemory
      $0.defaultAppStorage = UserDefaults(suiteName: name)!
    } operation: {
      try await function()
    }
  }
}

/// Settle Sessions (experimental): off the drawer's list, back when
/// something newer happens.
@MainActor
@Suite(OwnStorageTrait())
struct SessionSettlingTests {
  private let server = OpenCodeServer(url: "http://localhost:9", username: "", password: "")
  private let now = Date()

  private func session(_ id: String, ago: TimeInterval) -> OpenCodeSession {
    OpenCodeSession(id: id, title: id, projectID: "p", directory: "/project", updatedAt: now.addingTimeInterval(-ago), idleMilliseconds: 2_000, viewedMilliseconds: 2_000)
  }

  private func state(on: Bool = true, active: Set<String> = []) -> HomeFeature.State {
    let state = HomeFeature.State(server: server, snapshot: .init(
      projects: [OpenCodeProject(id: "p", name: "opencode", directory: "/project")],
      sessions: [session("fresh", ago: 60), session("second", ago: 120), session("old", ago: 8 * 86_400)],
      activeSessionIDs: active
    ))
    state.$settleSessionsSwitch.withLock { $0 = on }
    state.$settleMarks.withLock { $0 = [:] }
    state.$pinnedSessionKeys.withLock { $0 = [] }
    return state
  }

  private func store(_ state: HomeFeature.State) -> TestStoreOf<HomeFeature> {
    let store = TestStore(initialState: state) { HomeFeature() } withDependencies: {
      $0.date.now = now
      $0.continuousClock = TestClock()
    }
    store.exhaustivity = .off
    return store
  }

  @Test func theRulesOfAMark() {
    let week = SettleMark.settlesAfter
    func settled(_ mark: SettleMark?, activity: TimeInterval, running: Bool = false, idle: TimeInterval? = nil) -> Bool {
      SettleMark.isSettled(mark, activity: now.addingTimeInterval(-activity), isRunning: running, lastIdle: idle.map { now.addingTimeInterval(-$0) }, now: now)
    }
    #expect(!settled(nil, activity: week - 1) && settled(nil, activity: week))
    #expect(!settled(nil, activity: week, running: true))
    let mark = SettleMark.settled(at: now.addingTimeInterval(-100), whileRunning: false)
    #expect(settled(mark, activity: 100) && !settled(mark, activity: 99))
    let midRun = SettleMark.settled(at: now.addingTimeInterval(-100), whileRunning: true)
    #expect(settled(midRun, activity: 1, running: true, idle: 200), "its own run doesn’t bring it back")
    #expect(!settled(midRun, activity: 1, idle: 1), "the end of the run does")
    #expect(!settled(midRun, activity: 1, running: true, idle: 50), "nor does it hide a later run")
    #expect(!settled(.reopened(at: now), activity: week * 2))
  }

  @Test func offChangesNothing() {
    let state = state(on: false)
    #expect(state.recentSessions.map(\.id) == ["fresh", "second", "old"])
    #expect(!state.hasSettledSessions && state.settledSessions().isEmpty)
    #expect(!state.sessionRowMenu(state.sessions[0], isPinned: false, opensWindows: false)[0].contains(.settle(isSettled: false)))
  }

  @Test func aWeekWithoutActivitySettlesASessionButSearchFindsIt() {
    var state = state()
    #expect(state.recentSessions.map(\.id) == ["fresh", "second"])
    #expect(state.settledSessions().map(\.id) == ["old"])
    state.attentionSessionIDs = ["old"]
    #expect(state.settledSessions().isEmpty, "one that needs the person stays")
    state.attentionSessionIDs = []
    let key = state.sessionKey("old")
    state.$pinnedSessionKeys.withLock { $0 = [key] }
    #expect(state.settledSessions().isEmpty && state.pinnedSessions.map(\.id) == ["old"], "a pinned one stays")
    state.$pinnedSessionKeys.withLock { $0 = [] }
    state.search = "old"
    #expect(state.recentSessions.map(\.id) == ["old"])
  }

  @Test func theDrawerStopsReadingWhereOnlySettledSessionsRemain() {
    var state = state()
    state.sessionPages.older.next = "cursor"
    #expect(state.drawerListFooter != nil)
    #expect(state.drawerListFooter(now: now) == nil && state.settledPageFooter(now: now) == state.drawerListFooter)
    state.sessions.removeAll { $0.id == "old" }
    #expect(state.drawerListFooter(now: now) == state.drawerListFooter && state.settledPageFooter(now: now) == nil)
    state.$settleSessionsSwitch.withLock { $0 = false }
    #expect(state.settledPageFooter(now: now) == nil)
  }

  @Test func settlingUnpinsAndUndoPutsItBack() async {
    let state = state()
    let keys = ["second", "fresh"].map(state.sessionKey)
    state.$pinnedSessionKeys.withLock { $0 = keys }
    let store = store(state)
    await store.send(.settling(.settleTapped("second")))
    #expect(store.state.pinnedSessions.map(\.id) == ["fresh"])
    #expect(store.state.settledSessions(now: now).map(\.id) == ["second", "old"])
    await store.send(.settling(.undoTapped))
    #expect(store.state.pinnedSessions.map(\.id) == ["second", "fresh"])
    #expect(store.state.settleUndo == nil)
    await store.finish()
  }

  @Test func reopeningKeepsAnOldSessionForAnotherWeek() async {
    let store = store(state())
    await store.send(.settling(.reopenTapped("old")))
    #expect(store.state.settledSessions(now: now).isEmpty)
    #expect(store.state.settledSessions(now: now.addingTimeInterval(SettleMark.settlesAfter)).map(\.id).contains("old"))
  }

  @Test func deleteAllLeavesASessionThatRuns() {
    var state = state(active: ["fresh"])
    let key = state.sessionKey("fresh")
    let mark = SettleMark.settled(at: now, whileRunning: true)
    state.$settleMarks.withLock { $0[key] = mark }
    #expect(Set(state.settledSessions(now: now).map(\.id)) == ["fresh", "old"])
    #expect(state.deletableSettledSessions(now: now).map(\.id) == ["old"])
    state.activeSessionIDs.insert("child")
    state.activeSessionParents["child"] = "old"
    #expect(state.deletableSettledSessions(now: now).isEmpty)
  }

  @Test func theBoardsSessionClosesItAndASessionStartsInAFolder() async {
    var state = state()
    state.isWorkspaceShown = true
    let store = store(state)
    await store.send(.workspace(.newSessionTapped(directory: "/made")))
    #expect(!store.state.isWorkspaceShown && store.state.drawerCloseRequests == 1)
    #expect(store.state.sessionDetail?.draftProject?.directory == "/made")
  }
}
