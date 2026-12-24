import ComposableArchitecture
import SwiftUI

struct NewTaskView: View {
  let created: (BoardTask) -> Void
  @State private var store: StoreOf<NewTaskFeature>
  @State private var isConfirmingDiscard = false
  @FocusState private var isTitleFocused: Bool
  @Environment(\.dismiss) private var dismiss

  init(server: OpenCodeServer, choices: [ProjectChoice], projectID: String?, created: @escaping (BoardTask) -> Void) {
    self.created = created
    _store = State(initialValue: Store(initialState: NewTaskFeature.State(server: server, choices: choices, projectID: projectID)) { NewTaskFeature() })
  }

  var body: some View {
    NavigationStack {
      Form {
        if let error = store.error {
          WorkspaceErrorRow(message: error) { store.send(.errorDismissed) }
        }
        Section {
          TextField("Task title", text: $store.title, axis: .vertical)
            .focused($isTitleFocused)
            .accessibilityIdentifier("new-task-title")
          Picker("Project", selection: $store.projectID) {
            ForEach(store.choices) { Text($0.name).tag(Optional($0.id)) }
          }
        } footer: {
          if let names = store.project?.repositories.map(\.name), names.count > 1 {
            Text("Repositories: \(names.formatted(.list(type: .and))). The agents choose which ones to change.")
          }
        }
        Section("Description or Notes") {
          MarkdownEditor(
            title: "Description or notes", prompt: "What should the agent do?", text: $store.notes, server: store.server,
            isUploading: store.uploads > 0, attach: { store.send(.filePicked($0)) }, insertion: store.insertion
          )
        }
        Section {
          Toggle("Write the Description with an Agent", isOn: $store.describes)
        } footer: {
          Text("An agent reads the repository and turns your notes into goal, context, expected behavior and acceptance criteria.")
        }
        Section {
          Picker("Kind", selection: $store.kind) {
            Text("None").tag(BoardTask.Kind?.none)
            ForEach(BoardTask.Kind.allCases, id: \.self) { Label($0.title, systemImage: $0.systemImage).tag(Optional($0)) }
          }
          RoleModelRow(title: "Model", emptyTitle: "Board Default", selection: store.model, choices: store.models) {
            $store.model.wrappedValue = $0
          }
        }
      }
      .disabled(store.isCreating)
      .navigationTitle("New Task")
      .navigationBarTitleDisplayMode(.inline)
      .screenName("Board › New Task")
      .toolbar {
        ToolbarItem(placement: .cancellationAction) {
          Button("Cancel") { if store.hasContent { isConfirmingDiscard = true } else { dismiss() } }
            .confirmationDialog("Discard this task?", isPresented: $isConfirmingDiscard, titleVisibility: .visible) {
              Button("Discard", role: .destructive) { dismiss() }
            }
        }
        ToolbarItem(placement: .confirmationAction) {
          if store.isCreating {
            ProgressView()
          } else {
            Button("Create") { store.send(.createTapped) }
              .disabled(!store.canCreate)
              .accessibilityIdentifier("new-task-create")
          }
        }
      }
    }
    .interactiveDismissDisabled(store.hasContent || store.isCreating)
    .task {
      store.send(.appeared)
      isTitleFocused = true
    }
    .onChange(of: store.created) { _, task in
      guard let task else { return }
      created(task)
      dismiss()
    }
  }
}
