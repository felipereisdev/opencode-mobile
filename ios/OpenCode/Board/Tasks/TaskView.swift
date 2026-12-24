import ComposableArchitecture
import QuickLook
import SwiftUI

/// One task's page.
struct TaskView: View {
  let openSession: (String) -> Void
  @State private var store: StoreOf<TaskFeature>
  @State private var deletingComment: BoardComment?
  @State private var isDiscarding = false
  @Environment(\.dismiss) private var dismiss

  init(server: OpenCodeServer, task: BoardTask, projectName: String, tasks: [BoardTask], openSession: @escaping (String) -> Void) {
    self.openSession = openSession
    _store = State(initialValue: Store(initialState: TaskFeature.State(server: server, task: task, projectName: projectName, tasks: tasks)) { TaskFeature() })
  }

  var body: some View {
    List {
      if let error = store.error {
        WorkspaceErrorRow(message: error) { store.send(.errorDismissed) }
      }
      if store.draft != nil {
        editing
      } else {
        header
        tabPicker
        switch store.tab {
        case .description: description
        case .plan: TaskPlanSection(task: store.task, server: store.server, openSession: openSession)
        case .comments: comments
        case .attachments: attachments
        }
        if store.tab == .description { TaskDetailsSections(store: store) }
      }
    }
    .overlay {
      if store.isGone { ContentUnavailableView("This Task No Longer Exists", systemImage: "trash").background(Color(.systemGroupedBackground)) }
    }
    .navigationTitle(store.projectName)
    .navigationBarTitleDisplayMode(.inline)
    .navigationBarBackButtonHidden(store.draft != nil)
    .screenName("Board › Task")
    .toolbar { toolbar }
    .task { store.send(.appeared) }
    .onDisappear { store.send(.disappeared) }
    .onChange(of: store.isGone) { _, isGone in if isGone { dismiss() } }
    .quickLookPreview(Binding(get: { store.openedFile?.url }, set: { if $0 == nil { $store.openedFile.wrappedValue = nil } }))
    .alert("Delete Task?", isPresented: $store.isConfirmingDelete) {
      Button("Cancel", role: .cancel) {}
      Button("Delete", role: .destructive) { store.send(.deleteConfirmed) }
    } message: {
      Text("“\(store.task.title)” leaves the board, with its comments and files.")
    }
    .alert(
      "Delete Comment?",
      isPresented: Binding(get: { deletingComment != nil }, set: { if !$0 { deletingComment = nil } }),
      presenting: deletingComment
    ) { comment in
      Button("Cancel", role: .cancel) {}
      Button("Delete", role: .destructive) { store.send(.commentDeleted(comment.id)) }
    }
  }

  @ToolbarContentBuilder private var toolbar: some ToolbarContent {
    if store.draft != nil {
      ToolbarItem(placement: .cancellationAction) {
        Button("Cancel") {
          if store.draft == .init(title: store.task.title, description: store.task.description ?? "") {
            store.send(.editCancelled)
          } else {
            isDiscarding = true
          }
        }
        .disabled(store.isSaving)
        .confirmationDialog("Discard your changes?", isPresented: $isDiscarding, titleVisibility: .visible) {
          Button("Discard", role: .destructive) { store.send(.editCancelled) }
        }
      }
      ToolbarItem(placement: .confirmationAction) {
        if store.isSaving { ProgressView() } else {
          Button("Save") { store.send(.editSaved) }.disabled(!store.canSaveDraft)
        }
      }
    } else {
      ToolbarItem(placement: .primaryAction) {
        Menu {
          Button("Edit", systemImage: "pencil") { store.send(.editTapped) }
          Button("Write Description", systemImage: "sparkles") { store.send(.describeTapped) }
            .disabled(store.task.describe?.state == .running || store.isBusy)
          Button("Delete Task", systemImage: "trash", role: .destructive) { store.send(.deleteTapped) }
            .disabled(!store.task.canDelete || store.isBusy)
        } label: {
          Label("More", systemImage: "ellipsis")
        }
        .accessibilityIdentifier("task-more")
      }
    }
  }

  private var header: some View {
    Section {
      VStack(alignment: .leading, spacing: 12) {
        if let kind = store.task.kind { WorkspaceBadge(title: kind.title, systemImage: kind.systemImage) }
        Text(store.task.title).font(.title2.weight(.semibold)).textSelection(.enabled)
        BoardTrailView(trail: store.trail)
        if let error = store.task.error {
          Text(error).font(.footnote).foregroundStyle(store.task.status == .failed ? .red : .secondary).textSelection(.enabled)
        }
        BoardPullRequestBadges(task: store.task)
        if let action = store.task.primaryAction {
          BoardActionButton(
            action: action, isBusy: store.isBusy, start: { store.send(.startTapped($0)) }, act: { store.send(.primaryTapped) }
          )
        }
      }
      .padding(.vertical, 6)
      if let session = store.task.sessionID {
        Button("Open Session", systemImage: "bubble.left.and.text.bubble.right") { openSession(session) }
          .accessibilityIdentifier("task-open-session")
      }
      TaskPullRequestLinks(task: store.task)
      if let source = store.task.source, let url = URL(string: source.url) {
        Link(destination: url) { Label("Issue \(source.reference)", systemImage: "smallcircle.filled.circle") }
      }
    }
  }

  private var tabPicker: some View {
    Picker("Section", selection: $store.tab) {
      ForEach(TaskFeature.Tab.allCases) { tab in Text(title(tab)).tag(tab) }
    }
    .pickerStyle(.segmented)
    .listRowBackground(Color.clear)
    .listRowInsets(EdgeInsets())
  }

  private func title(_ tab: TaskFeature.Tab) -> String {
    switch tab {
    case .description: "Description"
    case .plan: "Plan"
    case .comments: store.task.comments > 0 ? "Comments \(store.task.comments)" : "Comments"
    case .attachments: store.task.attachments > 0 ? "Files \(store.task.attachments)" : "Files"
    }
  }

  @ViewBuilder private var editing: some View {
    Section {
      TextField("Task title", text: Binding(get: { store.draft?.title ?? "" }, set: { $store.draft.wrappedValue = draft(title: $0) }), axis: .vertical)
    }
    Section("Description") {
      MarkdownEditor(
        title: "Description", prompt: "What should the agent do?",
        text: Binding(get: { store.draft?.description ?? "" }, set: { $store.draft.wrappedValue = draft(description: $0) }),
        server: store.server, minHeight: 320, isUploading: store.uploads > 0,
        attach: { store.send(.filePicked($0)) }, insertion: store.insertion
      )
    }
  }

  private func draft(title: String? = nil, description: String? = nil) -> TaskFeature.Draft? {
    guard var draft = store.draft else { return nil }
    if let title { draft.title = title }
    if let description { draft.description = description }
    return draft
  }

  private var description: some View {
    Section {
      switch store.task.describe?.state {
      case .running:
        Label { Text("An agent is writing the functional description…") } icon: { ProgressView() }
          .foregroundStyle(.secondary)
      case .failed:
        Label("Couldn’t write the description. \(store.task.describe?.error ?? "")", systemImage: "exclamationmark.triangle")
          .foregroundStyle(.red)
      case nil: EmptyView()
      }
      if let text = store.task.description, !text.isEmpty {
        WorkspaceMarkdown(source: text, server: store.server).padding(.vertical, 6)
      } else {
        Text("No description yet.").foregroundStyle(.secondary)
      }
    }
  }

  @ViewBuilder private var comments: some View {
    Section {
      if store.comments.isEmpty {
        Text(store.threadLoaded ? "No comments yet." : "Loading comments…").foregroundStyle(.secondary)
      }
      ForEach(store.comments) { comment in
        VStack(alignment: .leading, spacing: 8) {
          HStack {
            Text(comment.authorTitle).font(.subheadline.weight(.semibold))
            Spacer()
            Text(comment.time.createdAt, format: .relative(presentation: .named)).font(.footnote).foregroundStyle(.secondary)
          }
          WorkspaceMarkdown(source: comment.body, server: store.server)
          if let session = comment.sessionID {
            Button("Open Session") { openSession(session) }.font(.footnote).buttonStyle(.borderless).frame(minHeight: 44)
          }
        }
        .padding(.vertical, 4)
        .swipeActions {
          Button("Delete", systemImage: "trash") { deletingComment = comment }
            .tint(.red)
            .disabled(store.busyItemIDs.contains(comment.id))
        }
      }
    }
    Section {
      MarkdownEditor(title: "Comment", prompt: "Write a comment in Markdown", text: $store.commentText, server: store.server, minHeight: 100)
      Button { store.send(.commentSent) } label: {
        HStack {
          if store.isCommenting { ProgressView() }
          Text("Comment")
        }
      }
      .disabled(!store.canComment)
      .accessibilityIdentifier("task-comment-send")
    }
  }

  private var attachments: some View {
    Section {
      if store.attachments.isEmpty {
        Text(store.threadLoaded ? "No attachments yet. The plan stage receives them with the task." : "Loading attachments…")
          .foregroundStyle(.secondary)
      }
      ForEach(store.attachments) { file in
        Button { store.send(.attachmentTapped(file.id)) } label: {
          HStack(spacing: 12) {
            Image(systemName: AttachmentFileType.symbolName(name: file.name, mime: file.mime)).foregroundStyle(.secondary).accessibilityHidden(true)
            VStack(alignment: .leading, spacing: 2) {
              Text(file.name).lineLimit(2)
              Text(AttachmentFileType.subtitle(name: file.name, mime: file.mime, size: Int64(file.size))).font(.footnote).foregroundStyle(.secondary)
            }
            Spacer(minLength: 0)
            if store.busyItemIDs.contains(file.id) { ProgressView() }
          }
          .frame(minHeight: 44)
          .contentShape(.rect)
        }
        .buttonStyle(.plain)
        .swipeActions {
          Button("Remove", systemImage: "trash") { store.send(.attachmentDeleted(file.id)) }.tint(.red)
        }
      }
      HStack {
        Text(store.uploads > 0 ? "Uploading…" : "Add File").foregroundStyle(.secondary)
        Spacer()
        BoardFileButton(isUploading: store.uploads > 0) { store.send(.filePicked($0)) }
      }
    }
  }
}

private extension BoardComment {
  var authorTitle: String {
    switch author {
    case .user: "You"
    case .agent: "Agent"
    case .jev: "Jev"
    case .external: authorName ?? "Issue author"
    }
  }
}

/// One link, or a menu when the task opened several.
private struct TaskPullRequestLinks: View {
  let task: BoardTask

  var body: some View {
    let links = task.repositories.compactMap { repository in
      repository.pullRequest.flatMap { pull in URL(string: pull.url).map { (repository.name, pull, $0) } }
    }
    if links.count == 1, let (_, pull, url) = links.first {
      Link(destination: url) {
        Label(pull.isMergeRequest ? "Open Merge Request" : "Open Pull Request", systemImage: "arrow.triangle.pull")
      }
    } else if links.count > 1 {
      Menu {
        ForEach(links, id: \.2) { name, pull, url in
          Link("\(name) \(pull.reference ?? "")", destination: url)
        }
      } label: {
        Label("Open Pull Requests", systemImage: "arrow.triangle.pull")
      }
    }
  }
}

/// Model, kind, dependencies, repositories and what the task cost.
private struct TaskDetailsSections: View {
  @Bindable var store: StoreOf<TaskFeature>

  var body: some View {
    Section("Details") {
      Picker("Kind", selection: Binding(get: { store.task.kind }, set: { store.send(.kindPicked($0)) })) {
        Text("None").tag(BoardTask.Kind?.none)
        ForEach(BoardTask.Kind.allCases) { Text($0.title).tag(Optional($0)) }
      }
      RoleModelRow(title: "Model", emptyTitle: "Board Default", selection: store.task.model, choices: store.models) {
        store.send(.modelPicked($0))
      }
      if !store.state.dependencyChoices.isEmpty {
        Menu {
          ForEach(store.state.dependencyChoices) { other in
            Toggle(other.title, isOn: Binding(
              get: { store.task.dependsOn.contains(other.id) }, set: { _ in store.send(.dependencyToggled(other.id)) }
            ))
          }
        } label: {
          LabeledContent("Depends On", value: store.state.dependencies.isEmpty ? "None" : store.state.dependencies.joined(separator: ", "))
        }
        .buttonStyle(.plain)
      }
    }
    Section("Repositories") {
      ForEach(store.task.repositories) { repository in
        VStack(alignment: .leading, spacing: 2) {
          Text(repository.name)
          Text(detail(repository)).font(.footnote).foregroundStyle(.secondary).textSelection(.enabled)
        }
      }
    }
    if let usage = store.task.usage, let total = usage.cardText {
      Section("Usage") {
        LabeledContent("Total", value: total)
        ForEach(usage.breakdown.filter { $0.count > 0 }, id: \.title) { part in
          LabeledContent(part.title, value: part.count.formatted(.number.notation(.compactName)))
        }
      }
      .monospacedDigit()
    }
  }

  private func detail(_ repository: BoardTask.Repository) -> String {
    if repository.selected == false { return "No changes needed here" }
    guard let branch = repository.branch else { return repository.selected == nil ? "Not decided yet" : "No branch yet" }
    return repository.pullRequest?.reference.map { "\(branch) · \($0)" } ?? branch
  }
}

/// The plan, and the subtasks it was split into.
private struct TaskPlanSection: View {
  let task: BoardTask
  let server: OpenCodeServer
  let openSession: (String) -> Void

  var body: some View {
    Section { Text(task.planText).foregroundStyle(.secondary) }
    if !task.subtasks.isEmpty {
      Section("Subtasks \(task.subtasks.count { $0.state == .succeeded })/\(task.subtasks.count)") {
        ForEach(task.subtasks) { subtask in
          VStack(alignment: .leading, spacing: 4) {
            Text(subtask.title)
            Text(status(subtask)).font(.footnote).foregroundStyle(subtask.state.tone.color)
            if subtask.sessionID != nil || subtask.reviewSessionID != nil {
              HStack(spacing: 20) {
                if let id = subtask.sessionID { Button("Open Session") { openSession(id) } }
                if let id = subtask.reviewSessionID { Button("Open Review") { openSession(id) } }
              }
              .font(.footnote)
              .buttonStyle(.borderless)
              .frame(minHeight: 44)
            }
          }
        }
      }
    }
    if task.run != .direct {
      Section("Plan") {
        if let plan = task.plan, !plan.isEmpty {
          WorkspaceMarkdown(source: plan, server: server).padding(.vertical, 6)
        } else {
          Text("The plan shows here once the plan stage finishes.").foregroundStyle(.secondary)
        }
      }
    }
    if let report = task.report, !report.isEmpty {
      Section("Report") { WorkspaceMarkdown(source: report, server: server).padding(.vertical, 6) }
    }
  }

  private func status(_ subtask: BoardTask.Subtask) -> String {
    var parts = [subtask.state.title]
    if let rounds = subtask.rounds, rounds > 1 { parts.append("round \(rounds)") }
    if let commit = subtask.commit { parts.append(String(commit.prefix(7))) }
    return parts.joined(separator: " · ")
  }
}
