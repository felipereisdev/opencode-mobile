import ComposableArchitecture
import Foundation

/// Settle Sessions (experimental, docs/experiments.md): a session done with
/// leaves the drawer's list for the Settled page, and comes back when
/// something newer happens in it. One idle for a week settles on its own.
nonisolated enum SettleMark: Codable, Equatable, Sendable {
  /// `whileRunning`: settled during a run, whose own activity doesn't bring
  /// it back until the run ends.
  case settled(at: Date, whileRunning: Bool)
  case reopened(at: Date)

  static let settlesAfter: TimeInterval = 7 * 24 * 60 * 60

  /// Whether a session is settled, given its mark. `lastIdle` is when its
  /// latest run ended.
  static func isSettled(_ mark: Self?, activity: Date, isRunning: Bool, lastIdle: Date?, now: Date) -> Bool {
    if case let .settled(at, whileRunning) = mark {
      if activity <= at { return true }
      if isRunning, whileRunning, lastIdle.map({ $0 <= at }) ?? true { return true }
    }
    if isRunning { return false }
    var last = activity
    if case let .reopened(at) = mark { last = max(activity, at) }
    return now.timeIntervalSince(last) >= settlesAfter
  }
}

/// What Undo puts back.
nonisolated struct SettleUndo: Equatable, Sendable {
  var sessionID: String
  var mark: SettleMark?
  /// Its place among the pins, when it was one.
  var pinnedIndex: Int?
  var wasOpen: Bool
}

nonisolated enum SettlingAction: Equatable, Sendable {
  case settleTapped(String)
  case reopenTapped(String)
  case undoTapped
  case undoExpired
  case pageShown(Bool)
  case deleteAllConfirmed
}

extension HomeFeature.State {
  var settlesSessions: Bool { ExperimentalFeature.settleSessions.isActive(settleSessionsSwitch) }

  /// A session that waits for the person is never put away.
  func canSettle(_ session: OpenCodeSession) -> Bool { !attentionSessionIDs.contains(session.id) }

  func isSettled(_ session: OpenCodeSession, now: Date = .now) -> Bool {
    settledIDs(among: [session], now: now).contains(session.id)
  }

  private func settledIDs(among sessions: [OpenCodeSession], now: Date) -> Set<String> {
    guard settlesSessions else { return [] }
    let busy = busySessionIDs
    let marks = settleMarks
    let prefix = server.persistenceID + "|"
    // A pinned session was asked to stay; Settle unpins it first.
    let pinned = Set(pinnedSessionKeys)
    return Set(sessions.lazy.filter { session in
      canSettle(session) && !pinned.contains(prefix + session.id) && SettleMark.isSettled(
        marks[prefix + session.id], activity: session.updatedAt, isRunning: busy.contains(session.id),
        lastIdle: session.idleMilliseconds.map { Date(timeIntervalSince1970: Double($0) / 1_000) }, now: now
      )
    }.map(\.id))
  }

  /// `sessions` less the settled ones; every one while searching.
  func withoutSettled(_ sessions: [OpenCodeSession], now: Date = .now) -> [OpenCodeSession] {
    guard settlesSessions, search.isEmpty else { return sessions }
    let settled = settledIDs(among: sessions, now: now)
    return settled.isEmpty ? sessions : sessions.filter { !settled.contains($0.id) }
  }

  /// The settled sessions, newest first.
  func settledSessions(now: Date = .now) -> [OpenCodeSession] {
    guard settlesSessions else { return [] }
    let archiving = inboxSidebarStatus.archivedIDs
    let hidden = hiddenSessionIDs
    let listed = sessions.filter {
      $0.parentID == nil && !$0.isArchived && !archiving.contains($0.id) && !hidden.contains($0.id)
    }
    let settled = settledIDs(among: listed, now: now)
    return listed.filter { settled.contains($0.id) }.sorted { $0.updatedAt > $1.updatedAt }
  }

  var hasSettledSessions: Bool {
    settlesSessions && (!settledSessions().isEmpty || settledPageFooter() != nil)
  }

  /// Whether every page still to read holds only sessions a week old: they
  /// belong on the Settled page, so the drawer's list stops there instead of
  /// reading through them all.
  private func settlesOlderPages(now: Date) -> Bool {
    guard settlesSessions, search.isEmpty else { return false }
    let adopted = sessionPages.adoptedIDs
    guard let oldest = sessions.lazy.filter({ $0.parentID == nil && !adopted.contains($0.id) }).map(\.updatedAt).min() else { return false }
    return now.timeIntervalSince(oldest) >= SettleMark.settlesAfter
  }

  /// The drawer list's footer, unless the pages it would read are the
  /// Settled page's.
  func drawerListFooter(now: Date) -> DrawerListFooter? {
    settlesOlderPages(now: now) ? nil : drawerListFooter
  }

  func settledPageFooter(now: Date = .now) -> DrawerListFooter? {
    settlesOlderPages(now: now) ? drawerListFooter : nil
  }

  func settledRows() -> [InboxSidebarRow] {
    let lookup = OpenCodeProject.Lookup(projects)
    let status = statusSnapshot()
    return settledSessions().map { session in
      let project = lookup.resolved(for: session)
      return InboxSidebarRow(
        id: session.id, title: session.title, resolvedProject: project.name.isEmpty ? nil : project,
        line: status.indicator(for: session) == .running ? .working : .none,
        unread: status.isUnread(session) && !status.isMuted(session.id), updatedAt: session.updatedAt
      )
    }
  }

  /// What Delete All takes: not a session that still runs, itself or
  /// through a subagent.
  func deletableSettledSessions(now: Date = .now) -> [OpenCodeSession] {
    let busy = busySessionIDs
    let runningParents = Set(activeSessionParents.filter { activeSessionIDs.contains($0.key) }.values)
    return settledSessions(now: now).filter { !busy.contains($0.id) && !runningParents.contains($0.id) }
  }
}

extension HomeFeature {
  static let settleUndoDuration: Duration = .seconds(6)

  func reduceSettling(into state: inout State, action: SettlingAction) -> Effect<Action> {
    switch action {
    case let .settleTapped(id):
      state.adoptSearchResult(id)
      guard state.settlesSessions, let session = state.sessions.first(where: { $0.id == id }), state.canSettle(session) else { return .none }
      haptics.play(.selection)
      let key = state.sessionKey(id)
      let (pinned, recents) = state.drawerSessions
      let listed = (pinned + recents).map(\.id)
      let isOpen = state.sessionDetail?.familyRootID == id
      let pinnedIndex = state.pinnedSessionKeys.firstIndex(of: key)
      state.settleUndo = SettleUndo(sessionID: id, mark: state.settleMarks[key], pinnedIndex: pinnedIndex, wasOpen: isOpen)
      if pinnedIndex != nil { state.$pinnedSessionKeys.withLock { $0.removeAll { $0 == key } } }
      // The server's clock can run ahead of the phone's.
      let mark = SettleMark.settled(at: max(now, session.updatedAt), whileRunning: state.busySessionIDs.contains(id))
      state.$settleMarks.withLock { $0[key] = mark }
      let expire = Effect<Action>.run { [clock] send in
        try await clock.sleep(for: Self.settleUndoDuration)
        await send(.settling(.undoExpired))
      }
      .cancellable(id: CancelID.settleUndo, cancelInFlight: true)
      guard isOpen else { return expire }
      // On to the next session listed, or a new one.
      let index = listed.firstIndex(of: id)
      if let next = index.flatMap({ $0 + 1 < listed.count ? listed[$0 + 1] : listed.first { $0 != id } }) {
        return .merge(expire, .send(.sessionTapped(next)))
      }
      state.sessionDetail = state.makeDraft(reason: "you settled the session")
      return expire

    case let .reopenTapped(id):
      state.adoptSearchResult(id)
      guard let session = state.sessions.first(where: { $0.id == id }) else { return .none }
      haptics.play(.selection)
      let mark = SettleMark.reopened(at: max(now, session.updatedAt))
      let key = state.sessionKey(id)
      state.$settleMarks.withLock { $0[key] = mark }
      if state.settleUndo?.sessionID == id { state.settleUndo = nil }
      return .none

    case .undoTapped:
      guard let undo = state.settleUndo else { return .none }
      state.settleUndo = nil
      haptics.play(.selection)
      let key = state.sessionKey(undo.sessionID)
      state.$settleMarks.withLock { $0[key] = undo.mark }
      if let index = undo.pinnedIndex, !state.pinnedSessionKeys.contains(key) {
        state.$pinnedSessionKeys.withLock { $0.insert(key, at: min(index, $0.count)) }
      }
      let cancel = Effect<Action>.cancel(id: CancelID.settleUndo)
      return undo.wasOpen ? .merge(cancel, .send(.sessionTapped(undo.sessionID))) : cancel

    case .undoExpired:
      state.settleUndo = nil
      return .none

    case let .pageShown(shown):
      if state.isSettledShown != shown { state.isSettledShown = shown }
      return .none

    case .deleteAllConfirmed:
      return deleteTogether(state.deletableSettledSessions(now: now), &state)
    }
  }
}
