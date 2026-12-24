import ComposableArchitecture
import Foundation

/// New Task: a project, a title and notes, which an agent can turn into a
/// functional description.
@Reducer
struct NewTaskFeature {
  @ObservableState
  struct State: Equatable {
    var server: OpenCodeServer
    var choices: [ProjectChoice]
    var projectID: String?
    var title = ""
    var notes = ""
    var kind: BoardTask.Kind?
    var model: OpenCodeModelRef?
    /// An agent writes the functional description from the notes.
    var describes = true
    var models = ModelChoices()
    var files: [BoardUpload] = []
    var uploads = 0
    var insertion: MarkdownInsertion?
    var isCreating = false
    var error: String?
    /// The task exists; the form closes.
    var created: BoardTask?

    init(server: OpenCodeServer, choices: [ProjectChoice], projectID: String?) {
      self.server = server
      self.choices = choices
      self.projectID = projectID ?? choices.first?.id
    }

    var project: ProjectChoice? { choices.first { $0.id == projectID } }
    var canCreate: Bool {
      project != nil && !isCreating && uploads == 0 && !title.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
    }
    var hasContent: Bool { !title.isEmpty || !notes.isEmpty || !files.isEmpty }

    /// The files the notes still name: one whose reference was deleted stays off the task.
    var referencedFiles: [BoardUpload] { files.filter { notes.contains("attachments/\($0.blobID)/") } }
  }

  enum Action: BindableAction, Equatable, Sendable {
    case binding(BindingAction<State>)
    case appeared
    case modelsLoaded(Result<OpenCodeModelCatalog, OpenCodeClientError>)
    case filePicked(BoardFile)
    case fileUploaded(Result<BoardUpload, OpenCodeClientError>)
    case createTapped
    case createFinished(Result<Created, OpenCodeClientError>)
    case errorDismissed
  }

  nonisolated struct Created: Equatable, Sendable {
    var task: BoardTask
  }

  @Dependency(\.boardClient) var board
  @Dependency(\.openCodeClient) var openCodeClient
  @Dependency(\.haptics) var haptics

  var body: some Reducer<State, Action> {
    BindingReducer()
    Reduce { state, action in
      let server = state.server
      switch action {
      case .binding:
        return .none

      case .appeared:
        guard state.models.models.isEmpty else { return .none }
        return .request({ [openCodeClient] () throws(OpenCodeClientError) in try await openCodeClient.modelCatalog(server, nil) }, Action.modelsLoaded)

      case let .modelsLoaded(result):
        if case let .success(catalog) = result { state.models.models = catalog.models }
        return .none

      case let .filePicked(file):
        state.uploads += 1
        state.error = nil
        return .request({ [board] () throws(OpenCodeClientError) in
          try await board.upload(server, file.data, file.name, file.mime)
        }, Action.fileUploaded)

      case let .fileUploaded(result):
        state.uploads = max(0, state.uploads - 1)
        switch result {
        case let .success(upload):
          state.files.append(upload)
          state.insertion = MarkdownInsertion(id: (state.insertion?.id ?? 0) + 1, markdown: upload.markdown)
        case let .failure(error):
          state.error = error.summary("Couldn’t upload the file")
          haptics.play(.error)
        }
        return .none

      case .createTapped:
        guard state.canCreate, let project = state.project else { return .none }
        state.isCreating = true
        state.error = nil
        haptics.play(.confirm)
        let notes = state.notes.trimmingCharacters(in: .whitespacesAndNewlines)
        let files = state.referencedFiles
        let describes = state.describes
        let task = NewBoardTask(
          project: project.registeredID,
          directory: project.registeredID == nil ? project.directory : nil,
          title: state.title.trimmingCharacters(in: .whitespacesAndNewlines),
          description: notes.isEmpty ? nil : notes,
          kind: state.kind,
          model: state.model,
          // The agent reads the files too, so with some it's asked once
          // they're on the task.
          describe: describes && files.isEmpty ? true : nil
        )
        return .request({ [board] () throws(OpenCodeClientError) in
          let created = try await board.create(server, task)
          // The task is made: a file that fails is told on its page, never
          // by making the task again.
          for file in files {
            do throws(OpenCodeClientError) { try await board.attach(server, created.id, file) }
            catch { AppLog.network.notice("Task file not attached: \(error.logSummary)") }
          }
          if describes, !files.isEmpty {
            do throws(OpenCodeClientError) { try await board.describe(server, created.id) }
            catch { AppLog.network.notice("Task description not asked for: \(error.logSummary)") }
          }
          return Created(task: created)
        }, Action.createFinished)

      case let .createFinished(result):
        state.isCreating = false
        switch result {
        case let .success(created):
          state.created = created.task
        case let .failure(error):
          state.error = error.summary("Couldn’t create the task")
          haptics.play(.error)
        }
        return .none

      case .errorDismissed:
        state.error = nil
        return .none
      }
    }
  }
}
