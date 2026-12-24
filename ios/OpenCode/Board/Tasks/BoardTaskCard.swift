import SwiftUI

/// A task in a column: its project and title, what it's doing, its pull
/// request, and the one thing it waits for.
struct BoardTaskCard: View {
  let task: BoardTask
  let projectName: String
  let trail: BoardTrail
  let isBusy: Bool
  let open: () -> Void
  let start: (BoardTask.Run) -> Void
  let act: () -> Void
  let delete: () -> Void

  var body: some View {
    VStack(alignment: .leading, spacing: 0) {
      Button(action: open) { facts }
        .buttonStyle(.plain)
        .accessibilityIdentifier("board-task-\(task.id)")
      if let action = task.primaryAction {
        BoardActionButton(action: action, isBusy: isBusy, start: start, act: act)
          .padding(.top, 12)
      }
    }
    .padding(14)
    .frame(maxWidth: .infinity, alignment: .leading)
    .background(Color(.secondarySystemGroupedBackground), in: .rect(cornerRadius: 20))
    .contextMenu {
      if task.canDelete {
        Button("Delete Task", systemImage: "trash", role: .destructive, action: delete)
      }
    }
    .accessibilityElement(children: .contain)
  }

  private var facts: some View {
    VStack(alignment: .leading, spacing: 8) {
      HStack(spacing: 6) {
        if let kind = task.kind {
          Image(systemName: kind.systemImage).accessibilityLabel(kind.title)
        }
        Text(projectName).lineLimit(1)
        Spacer(minLength: 8)
        if let usage = task.usage?.cardText { Text(usage).monospacedDigit() }
      }
      .font(.footnote)
      .foregroundStyle(.secondary)
      Text(task.title)
        .font(.headline)
        .multilineTextAlignment(.leading)
        .lineLimit(3)
      BoardTrailView(trail: trail)
      if let error = task.error {
        Text(error)
          .font(.footnote)
          .foregroundStyle(task.status == .failed ? .red : .secondary)
          .lineLimit(task.status == .failed ? 3 : 2)
      }
      if task.describe?.state == .running {
        Label("Writing the description", systemImage: "sparkles")
          .font(.footnote)
          .foregroundStyle(.secondary)
      }
      BoardPullRequestBadges(task: task)
      if let reference { Text(reference).font(.footnote).foregroundStyle(.secondary).lineLimit(2) }
    }
    .frame(maxWidth: .infinity, alignment: .leading)
    .contentShape(.rect)
  }

  /// Where the work is: the pull request or branch, and the issue it came from.
  private var reference: String? {
    let used = task.repositories.filter { $0.selected != false }
    var parts: [String] = []
    if task.repositories.count == 1 {
      if let reference = task.repositories.first?.reference { parts.append(reference) }
    } else if used.contains(where: { $0.reference != nil }) {
      parts += used.compactMap { repository in repository.reference.map { "\(repository.name) \($0)" } }
    } else {
      parts += used.map(\.name)
    }
    if let source = task.source { parts.append("Issue \(source.reference)") }
    return parts.isEmpty ? nil : parts.joined(separator: " · ")
  }
}

/// The trail's words over a bar for each stage.
struct BoardTrailView: View {
  let trail: BoardTrail
  @ScaledMetric(relativeTo: .caption) private var barHeight: CGFloat = 4

  var body: some View {
    VStack(alignment: .leading, spacing: 6) {
      Text(trail.text)
        .font(.subheadline.weight(.medium))
        .foregroundStyle(trail.tone.color)
        .lineLimit(2)
      if let stages = trail.stages {
        HStack(spacing: 4) {
          ForEach(Array(stages.enumerated()), id: \.offset) { _, stage in
            Capsule().fill(color(stage)).frame(height: barHeight)
          }
        }
      }
    }
    .accessibilityElement(children: .ignore)
    .accessibilityLabel(trail.text)
    .accessibilityValue(trail.stages.map { "\(trail.doneCount) of \($0.count) stages done" } ?? "")
  }

  private func color(_ stage: BoardTask.StageState) -> Color {
    switch stage {
    case .pending: Color(.tertiarySystemFill)
    case .running: .accentColor
    case .succeeded: .green
    case .failed: .red
    }
  }
}

/// What holds a task's pull requests back, or how they ended.
struct BoardPullRequestBadges: View {
  let task: BoardTask

  var body: some View {
    let badges = Self.badges(task)
    if !badges.isEmpty {
      WorkspaceFlow {
        ForEach(badges, id: \.title) { badge in
          WorkspaceBadge(title: badge.title, systemImage: badge.symbol, tone: badge.tone)
        }
      }
    }
  }

  nonisolated struct Badge: Equatable {
    var title: String
    var symbol: String
    var tone: BoardTone
  }

  nonisolated static func badges(_ task: BoardTask) -> [Badge] {
    var badges: [Badge] = []
    let open = task.pullRequests.filter(\.isOpen)
    switch task.openChecks {
    case .failing: badges.append(Badge(title: "Checks failing", symbol: "xmark.circle", tone: .danger))
    case .pending: badges.append(Badge(title: "Checks pending", symbol: "clock", tone: .attention))
    case .passing: badges.append(Badge(title: "Checks passing", symbol: "checkmark.circle", tone: .success))
    default: break
    }
    if open.contains(where: { $0.changesRequested == true }) {
      badges.append(Badge(title: "Changes requested", symbol: "arrow.uturn.backward", tone: .attention))
    }
    if open.contains(where: { $0.needsAttention == true }) {
      badges.append(Badge(title: "Needs attention", symbol: "exclamationmark.triangle", tone: .attention))
    }
    return badges
  }
}

/// The task's next step. Start asks how to run.
struct BoardActionButton: View {
  let action: BoardAction
  let isBusy: Bool
  let start: (BoardTask.Run) -> Void
  let act: () -> Void

  var body: some View {
    Group {
      if action == .start {
        Menu {
          Button { start(.orchestrated) } label: {
            Text("Orchestrated")
            Text("Plan, review and QA")
            Image(systemName: "list.bullet.rectangle")
          }
          Button { start(.direct) } label: {
            Text("Direct")
            Text("Implement only")
            Image(systemName: "arrow.right")
          }
        } label: { label }
          .openCodeSecondaryButton()
      } else if action == .approvePlan || action == .publish {
        Button(action: act) { label }.openCodePrimaryButton()
      } else {
        Button(action: act) { label }.openCodeSecondaryButton()
      }
    }
    .disabled(isBusy)
    .accessibilityIdentifier("board-action")
  }

  private var label: some View {
    HStack(spacing: 6) {
      if isBusy { ProgressView().controlSize(.small) }
      Text(action.title)
    }
    .frame(maxWidth: .infinity)
  }
}
