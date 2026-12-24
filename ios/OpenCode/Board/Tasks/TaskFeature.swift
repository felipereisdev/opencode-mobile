import ComposableArchitecture
import Foundation

/// One task's page: what it's doing, its description, plan, comments and
/// files, and the actions on it. It reads the board's list, which also has
/// the tasks this one waits for.
@Reducer
struct TaskFeature {
  nonisolated enum Tab: String, CaseIterable, Identifiable, Sendable {
    case description, plan, comments, attachments
    var id: String { rawValue }
  }

  nonisolated struct Draft: Equatable, Sendable {
    var title: String
    var description: String
  }

  /// A file saved to the phone to open.
  nonisolated struct OpenedFile: Equatable, Sendable {
    var attachmentID: String
    var url: URL
  }

  @ObservableState
  struct State: Equatable {
    var server: OpenCodeServer
    var task: BoardTask
    var projectName: String
    /// The board's tasks, for the ones this one waits for.
    var tasks: [BoardTask]
    var tab = Tab.description
    var comments: [BoardComment] = []
    var attachments: [BoardAttachment] = []
    var threadLoaded = false
    var models = ModelChoices()
    var draft: Draft?
    var isSaving = false
    var commentText = ""
    var isCommenting = false
    var uploads = 0
    var insertion: MarkdownInsertion?
    var isBusy = false
    var busyItemIDs: Set<String> = []
    var error: String?
    var isGone = false
    var isConfirmingDelete = false
    var openedFile: OpenedFile?

    init(server: OpenCodeServer, task: BoardTask, projectName: String, tasks: [BoardTask] = []) {
      self.server = server
      self.task = task
      self.projectName = projectName
      self.tasks = tasks
    }

    var trail: BoardTrail { task.trail(in: tasks) }
    /// The titles of the tasks it waits for.
    var dependencies: [String] { task.dependsOn.compactMap { id in tasks.first { $0.id == id }?.title } }
    /// The project's other tasks, which this one can wait for.
    var dependencyChoices: [BoardTask] {
      tasks.filter { $0.id != task.id && $0.project == task.project && ($0.project != nil || $0.projectID == task.projectID) }
        .filter { task.dependsOn.contains($0.id) || $0.status != .done }
    }

    var canSaveDraft: Bool {
      guard let draft, !isSaving, uploads == 0 else { return false }
      return !draft.title.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
    }

    var canComment: Bool { !isCommenting && !commentText.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty }
  }

  enum Action: BindableAction, Equatable, Sendable {
    case binding(BindingAction<State>)
    case appeared
    case disappeared
    case polled
    case threadPolled
    case tasksLoaded(Result<[BoardTask], OpenCodeClientError>)
    case threadLoaded(Result<Thread, OpenCodeClientError>)
    case modelsLoaded(Result<OpenCodeModelCatalog, OpenCodeClientError>)
    case startTapped(BoardTask.Run)
    case primaryTapped
    case describeTapped
    case kindPicked(BoardTask.Kind?)
    case modelPicked(OpenCodeModelRef?)
    case dependencyToggled(String)
    case editTapped
    case editCancelled
    case editSaved
    case taskUpdated(failure: String, Result<BoardTask, OpenCodeClientError>)
    case actionFinished(failure: String, OpenCodeClientError?)
    case commentSent
    case commentFinished(OpenCodeClientError?)
    case commentDeleted(String)
    case filePicked(BoardFile)
    case fileUploaded(Result<BoardUpload, OpenCodeClientError>)
    case attachmentTapped(String)
    case attachmentOpened(Result<OpenedFile, OpenCodeClientError>)
    case attachmentDeleted(String)
    case itemFinished(id: String, failure: String, OpenCodeClientError?)
    case deleteTapped
    case deleteConfirmed
    case deleteFinished(OpenCodeClientError?)
    case errorDismissed
  }

  nonisolated struct Thread: Equatable, Sendable {
    var comments: [BoardComment]
    var attachments: [BoardAttachment]
  }

  @Dependency(\.boardClient) var board
  @Dependency(\.openCodeClient) var openCodeClient
  @Dependency(\.boardFiles) var files
  @Dependency(\.continuousClock) var clock
  @Dependency(\.haptics) var haptics

  nonisolated private enum CancelID { case tasks, thread, poll, threadPoll, models }

  var body: some Reducer<State, Action> {
    BindingReducer()
    Reduce { state, action in
      let server = state.server
      let id = state.task.id
      switch action {
      case .binding:
        return .none

      case .appeared:
        return .merge(
          readTasks(state), readThread(state),
          state.models.models.isEmpty
            ? .request({ [openCodeClient] () throws(OpenCodeClientError) in try await openCodeClient.modelCatalog(server, nil) }, Action.modelsLoaded)
              .cancellable(id: CancelID.models, cancelInFlight: true)
            : .none
        )

      case .disappeared:
        return .merge(
          .cancel(id: CancelID.tasks), .cancel(id: CancelID.thread), .cancel(id: CancelID.models),
          .cancel(id: CancelID.poll), .cancel(id: CancelID.threadPoll)
        )

      case .polled:
        return readTasks(state)

      case .threadPolled:
        return readThread(state)

      case let .tasksLoaded(.success(tasks)):
        state.tasks = tasks
        guard let task = tasks.first(where: { $0.id == id }) else {
          state.isGone = true
          return .merge(.cancel(id: CancelID.poll), .cancel(id: CancelID.threadPoll))
        }
        let counts = (state.task.comments, state.task.attachments)
        state.task = task
        let poll = poll(CancelID.poll, after: task.status.isActive || task.describe?.state == .running ? WorkspacePolling.boardActive : WorkspacePolling.boardIdle, .polled)
        return counts == (task.comments, task.attachments) ? poll : .merge(poll, readThread(state))

      case .tasksLoaded(.failure):
        return poll(CancelID.poll, after: WorkspacePolling.boardIdle, .polled)

      case let .threadLoaded(result):
        if case let .success(thread) = result {
          state.comments = thread.comments
          state.attachments = thread.attachments
          state.threadLoaded = true
        }
        return poll(CancelID.threadPoll, after: WorkspacePolling.taskThread, .threadPolled)

      case let .modelsLoaded(result):
        if case let .success(catalog) = result { state.models.models = catalog.models }
        return .none

      case let .startTapped(run):
        return act(&state, failure: "Couldn’t start the task", haptic: .confirm) { [board] () throws(OpenCodeClientError) in
          try await board.start(server, id, run)
        }

      case .primaryTapped:
        switch state.task.primaryAction {
        case .start, nil: return .none
        case .retry:
          return act(&state, failure: "Couldn’t retry the task", haptic: .confirm) { [board] () throws(OpenCodeClientError) in
            try await board.start(server, id, nil)
          }
        case .approvePlan:
          return act(&state, failure: "Couldn’t approve the plan", haptic: .confirm) { [board] () throws(OpenCodeClientError) in
            try await board.approve(server, id)
          }
        case .publish:
          return act(&state, failure: "Couldn’t publish the task", haptic: .confirm) { [board] () throws(OpenCodeClientError) in
            try await board.approve(server, id)
          }
        case .stop:
          return act(&state, failure: "Couldn’t stop the task", haptic: .cancel) { [board] () throws(OpenCodeClientError) in
            try await board.stop(server, id)
          }
        }

      case .describeTapped:
        guard state.task.describe?.state != .running else { return .none }
        return act(&state, failure: "Couldn’t write the description", haptic: .tap) { [board] () throws(OpenCodeClientError) in
          try await board.describe(server, id)
        }

      case let .actionFinished(failure, error):
        state.isBusy = false
        if let error { fail(&state, error.summary(failure)) }
        return readTasks(state)

      case let .kindPicked(kind):
        guard kind != state.task.kind else { return .none }
        haptics.play(.selection)
        return update(state, BoardTaskChange(kind: FieldChange(kind)), failure: "Couldn’t change the kind")

      case let .modelPicked(model):
        guard model != state.task.model else { return .none }
        haptics.play(.selection)
        return update(state, BoardTaskChange(model: FieldChange(model)), failure: "Couldn’t change the model")

      case let .dependencyToggled(other):
        haptics.play(.selection)
        var dependsOn = state.task.dependsOn
        if let index = dependsOn.firstIndex(of: other) { dependsOn.remove(at: index) } else { dependsOn.append(other) }
        return update(state, BoardTaskChange(dependsOn: dependsOn), failure: "Couldn’t change what the task waits for")

      case .editTapped:
        state.draft = Draft(title: state.task.title, description: state.task.description ?? "")
        state.insertion = nil
        state.error = nil
        return .none

      case .editCancelled:
        state.draft = nil
        return .none

      case .editSaved:
        guard state.canSaveDraft, let draft = state.draft else { return .none }
        state.isSaving = true
        return update(
          state,
          BoardTaskChange(title: draft.title.trimmingCharacters(in: .whitespacesAndNewlines), description: draft.description),
          failure: "Couldn’t save the task"
        )

      case let .taskUpdated(failure, result):
        let wasSaving = state.isSaving
        state.isSaving = false
        switch result {
        case let .success(task):
          state.task = task
          if wasSaving { state.draft = nil }
        // A failed save keeps the words being written.
        case let .failure(error):
          fail(&state, error.summary(failure))
        }
        return readTasks(state)

      case .commentSent:
        guard state.canComment else { return .none }
        state.isCommenting = true
        haptics.play(.tap)
        let body = state.commentText.trimmingCharacters(in: .whitespacesAndNewlines)
        return finish(Action.commentFinished) { [board] () throws(OpenCodeClientError) in try await board.addComment(server, id, body) }

      case let .commentFinished(error):
        state.isCommenting = false
        if let error {
          fail(&state, error.summary("Couldn’t send the comment"))
          return .none
        }
        state.commentText = ""
        return readThread(state)

      case let .commentDeleted(comment):
        return actOnItem(comment, &state, failure: "Couldn’t delete the comment") { [board] () throws(OpenCodeClientError) in
          try await board.deleteComment(server, id, comment)
        }

      case let .filePicked(file):
        state.uploads += 1
        // Attached as it arrives: the task exists, whatever happens to an edit.
        return .request({ [board] () throws(OpenCodeClientError) in
          let upload = try await board.upload(server, file.data, file.name, file.mime)
          try await board.attach(server, id, upload)
          return upload
        }, Action.fileUploaded)

      case let .fileUploaded(result):
        state.uploads = max(0, state.uploads - 1)
        switch result {
        case let .success(upload):
          if state.draft != nil { state.insertion = MarkdownInsertion(id: (state.insertion?.id ?? 0) + 1, markdown: upload.markdown) }
          return readThread(state)
        case let .failure(error):
          fail(&state, error.summary("Couldn’t attach the file"))
          return .none
        }

      case let .attachmentTapped(attachmentID):
        guard let attachment = state.attachments.first(where: { $0.id == attachmentID }),
              state.busyItemIDs.insert(attachmentID).inserted else { return .none }
        return .request({ [board, files] () throws(OpenCodeClientError) in
          let data = try await board.blob(server, attachment.blobID)
          return OpenedFile(attachmentID: attachmentID, url: try files.save(data, attachment))
        }, Action.attachmentOpened)

      case let .attachmentOpened(result):
        switch result {
        case let .success(file):
          state.busyItemIDs.remove(file.attachmentID)
          state.openedFile = file
        case let .failure(error):
          state.busyItemIDs.subtract(state.attachments.map(\.id))
          fail(&state, error.summary("Couldn’t open the file"))
        }
        return .none

      case let .attachmentDeleted(attachment):
        return actOnItem(attachment, &state, failure: "Couldn’t remove the attachment") { [board] () throws(OpenCodeClientError) in
          try await board.deleteAttachment(server, id, attachment)
        }

      case let .itemFinished(item, failure, error):
        state.busyItemIDs.remove(item)
        if let error { fail(&state, error.summary(failure)) }
        return readThread(state)

      case .deleteTapped:
        guard state.task.canDelete, !state.isBusy else { return .none }
        state.isConfirmingDelete = true
        return .none

      case .deleteConfirmed:
        guard !state.isBusy else { return .none }
        state.isConfirmingDelete = false
        state.isBusy = true
        haptics.play(.confirm)
        return finish(Action.deleteFinished) { [board] () throws(OpenCodeClientError) in try await board.delete(server, id) }

      case let .deleteFinished(error):
        state.isBusy = false
        guard let error else {
          state.isGone = true
          return .merge(.cancel(id: CancelID.poll), .cancel(id: CancelID.threadPoll))
        }
        fail(&state, error.summary("Couldn’t delete the task"))
        return readTasks(state)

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

  private func act(
    _ state: inout State, failure: String, haptic: Haptic,
    _ work: @escaping @Sendable () async throws(OpenCodeClientError) -> Void
  ) -> Effect<Action> {
    guard !state.isBusy else { return .none }
    state.isBusy = true
    state.error = nil
    haptics.play(haptic)
    return finish({ .actionFinished(failure: failure, $0) }, work)
  }

  private func actOnItem(
    _ item: String, _ state: inout State, failure: String,
    _ work: @escaping @Sendable () async throws(OpenCodeClientError) -> Void
  ) -> Effect<Action> {
    guard state.busyItemIDs.insert(item).inserted else { return .none }
    haptics.play(.tap)
    return finish({ .itemFinished(id: item, failure: failure, $0) }, work)
  }

  private func update(_ state: State, _ change: BoardTaskChange, failure: String) -> Effect<Action> {
    let server = state.server
    let id = state.task.id
    return .request({ [board] () throws(OpenCodeClientError) in try await board.update(server, id, change) }) {
      .taskUpdated(failure: failure, $0)
    }
  }

  private func readTasks(_ state: State) -> Effect<Action> {
    let server = state.server
    return .merge(
      .cancel(id: CancelID.poll),
      .request({ [board] () throws(OpenCodeClientError) in try await board.tasks(server) }, Action.tasksLoaded)
        .cancellable(id: CancelID.tasks, cancelInFlight: true)
    )
  }

  private func readThread(_ state: State) -> Effect<Action> {
    let server = state.server
    let id = state.task.id
    return .merge(
      .cancel(id: CancelID.threadPoll),
      .request({ [board] () throws(OpenCodeClientError) in
        Thread(comments: try await board.comments(server, id), attachments: try await board.attachments(server, id))
      }, Action.threadLoaded)
      .cancellable(id: CancelID.thread, cancelInFlight: true)
    )
  }

  private func poll(_ id: CancelID, after interval: Duration, _ action: Action) -> Effect<Action> {
    .run { [clock] send in
      try await clock.sleep(for: interval)
      await send(action)
    }
    .cancellable(id: id, cancelInFlight: true)
  }
}

/// Puts a task's file where the system viewer can open it.
nonisolated struct BoardFilesClient: Sendable {
  var save: @Sendable (_ data: Data, _ attachment: BoardAttachment) throws(OpenCodeClientError) -> URL
}

nonisolated extension BoardFilesClient: DependencyKey {
  static let liveValue = Self { data, attachment throws(OpenCodeClientError) in
    let folder = FileManager.default.temporaryDirectory.appending(path: "board-files/\(attachment.id)", directoryHint: .isDirectory)
    let url = folder.appending(path: AttachmentFileType.sanitizedName(attachment.name))
    do {
      try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
      try data.write(to: url, options: .atomic)
    } catch {
      throw OpenCodeClientError(message: "The file couldn’t be saved on this iPhone")
    }
    return url
  }

  static let testValue = Self { _, attachment throws(OpenCodeClientError) in URL(filePath: "/board/\(attachment.name)") }
}

nonisolated extension DependencyValues {
  var boardFiles: BoardFilesClient {
    get { self[BoardFilesClient.self] }
    set { self[BoardFilesClient.self] = newValue }
  }
}
