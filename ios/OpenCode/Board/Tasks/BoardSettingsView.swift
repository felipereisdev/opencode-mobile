import ComposableArchitecture
import SwiftUI

struct BoardSettingsView: View {
  @State private var store: StoreOf<BoardSettingsFeature>
  @State private var tab = Tab.models
  @Environment(\.dismiss) private var dismiss

  private enum Tab: Hashable { case models, autopilot, connections }

  init(server: OpenCodeServer, projects: [RegisteredProject], flags: Set<ServerFlag>) {
    _store = State(initialValue: Store(initialState: BoardSettingsFeature.State(server: server, projects: projects, flags: flags)) { BoardSettingsFeature() })
  }

  var body: some View {
    NavigationStack {
      Form {
        Picker("Section", selection: $tab) {
          Text("Models").tag(Tab.models)
          Text("Autopilot").tag(Tab.autopilot)
          Text("Connections").tag(Tab.connections)
        }
        .pickerStyle(.segmented)
        .listRowBackground(Color.clear)
        .listRowInsets(EdgeInsets())
        if let error = store.error { WorkspaceErrorRow(message: error) { store.send(.errorDismissed) } }
        if tab == .connections {
          connections
        } else if store.settings != nil {
          if tab == .models { models } else { BoardAutopilotSections(store: store) }
        } else if let error = store.loadError {
          retry(error)
        } else {
          ProgressView().frame(maxWidth: .infinity)
        }
      }
      .navigationTitle("Board Settings")
      .navigationBarTitleDisplayMode(.inline)
      .screenName("Board › Settings")
      .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Done") { dismiss() } } }
    }
    .task { store.send(.appeared) }
    .sheet(isPresented: Binding(get: { store.form != nil }, set: { if !$0, store.form != nil { store.send(.connectionCancelled) } })) {
      ConnectionFormView(store: store)
    }
    .alert(
      "Remove Connection?",
      isPresented: Binding(get: { store.pendingRemoval != nil }, set: { if !$0 { store.send(.removeConnectionCancelled) } }),
      presenting: store.pendingRemoval
    ) { _ in
      Button("Cancel", role: .cancel) { store.send(.removeConnectionCancelled) }
      Button("Remove", role: .destructive) { store.send(.removeConnectionConfirmed) }
    } message: { connection in
      Text("“\(connection.name)” and its token are removed from the server.")
    }
  }

  private func retry(_ error: String) -> some View {
    Section {
      Text(error).foregroundStyle(.red)
      Button("Try Again") { store.send(.retryTapped) }
    }
  }

  @ViewBuilder private var models: some View {
    if !store.projects.isEmpty {
      Section {
        Picker("Applies To", selection: Binding(get: { store.scopeID }, set: { store.send(.scopePicked($0)) })) {
          Text("All Projects").tag(String?.none)
          ForEach(store.projects) { Text($0.name).tag(Optional($0.id)) }
        }
      } footer: {
        Text("Pick a project to give it its own models. In a project, an empty role inherits the setting for all projects.")
      }
    }
    Section {
      ForEach(store.state.roles) { role in
        RoleModelRow(
          title: role.title, hint: store.scopeID == nil ? role.hint : nil, emptyTitle: store.state.emptyTitle(role),
          selection: store.state.model(role), choices: store.models, isDisabled: store.saving.contains(role.rawValue)
        ) { store.send(.modelPicked(role, $0)) }
      }
    }
  }

  @ViewBuilder private var connections: some View {
    Section {
      if let connections = store.connections {
        if connections.isEmpty { Text("Nothing connected yet.").foregroundStyle(.secondary) }
        ForEach(connections) { connection in
          HStack {
            VStack(alignment: .leading, spacing: 2) {
              Text(connection.name)
              Text("\(connection.provider.title) · \(connection.username) · \(connection.url)")
                .font(.footnote).foregroundStyle(.secondary).lineLimit(2)
            }
            Spacer(minLength: 8)
            if store.saving.contains(connection.id) {
              ProgressView()
            } else {
              Menu {
                Button("Rename or Replace Token", systemImage: "pencil") { store.send(.editConnectionTapped(connection)) }
                Button("Remove", systemImage: "trash", role: .destructive) { store.send(.removeConnectionTapped(connection)) }
              } label: {
                Image(systemName: "ellipsis").openCodeTapTarget()
              }
              .accessibilityLabel("Actions for \(connection.name)")
            }
          }
        }
        Button("Add Connection", systemImage: "plus") { store.send(.addConnectionTapped) }
      } else if let error = store.connectionsError {
        Text(error).foregroundStyle(.red)
        Button("Try Again") { store.send(.retryTapped) }
      } else {
        ProgressView().frame(maxWidth: .infinity)
      }
    } footer: {
      Text("Each project’s origin remote is matched to a saved GitHub or GitLab host automatically. A project’s task provider is chosen in Projects. Tokens are tested before saving.")
    }
  }
}

private struct BoardAutopilotSections: View {
  @Bindable var store: StoreOf<BoardSettingsFeature>

  var body: some View {
    let settings = store.settings ?? BoardSettings()
    Section {
      if settings.hasJevKey {
        LabeledContent("Jev Key", value: "Saved")
        Button("Remove Key", role: .destructive) { store.send(.keyRemoved) }.disabled(isSaving(BoardSettingsFeature.keySetting))
      }
      SecureField(settings.hasJevKey ? "Paste a new key" : "Paste the key", text: $store.jevKey)
        .textInputAutocapitalization(.never)
        .autocorrectionDisabled()
        .hidesFromScreenshots(while: !store.jevKey.isEmpty)
      if !store.jevKey.isEmpty {
        Button(store.isTestingKey ? "Testing…" : "Save Key") { store.send(.keySaved) }.disabled(isSaving(BoardSettingsFeature.keySetting))
      }
    } footer: {
      Text("Optional. With a key, Jev answers the agents’ questions, sizes tasks and checks plans and pull requests on the way. The key is tested before it is saved.")
    }
    Section {
      Picker("Autonomy", selection: Binding(get: { settings.autonomy }, set: { store.send(.autonomyPicked($0)) })) {
        ForEach(BoardSettings.Autonomy.allCases) { Text($0.title).tag($0) }
      }
      .disabled(isSaving("autonomy"))
    } footer: {
      Text("How sure Jev must be to answer or approve. Off turns Jev off.")
    }
    Section {
      Toggle("Approve Plans", isOn: Binding(get: { settings.autoApprovePlan }, set: { store.send(.approvesPlansChanged($0)) }))
        .disabled(isSaving("autoApprovePlan"))
    } footer: {
      Text("Plans go ahead without you. With Jev on, a plan Jev doubts goes back to the planner once.")
    }
    Section {
      Toggle("Publish Pull Requests", isOn: Binding(get: { settings.autoPublish }, set: { store.send(.publishesChanged($0)) }))
        .disabled(isSaving("autoPublish"))
    } footer: {
      Text("Pull requests open without you: as a draft when QA reported a blocker or Jev doubted it.")
    }
    if let wiki = store.wiki {
      Section {
        Toggle("Jev Curates Wiki Proposals", isOn: Binding(get: { wiki.autoCurate && settings.hasJevKey }, set: { store.send(.curatesChanged($0)) }))
          .disabled(!settings.hasJevKey || isSaving(BoardSettingsFeature.curateSetting))
      } footer: {
        Text(settings.hasJevKey
          ? "Jev accepts or rejects the changes agents propose to the wiki. Only pages over 8 KB and proposals it fails to answer wait for you."
          : "Save a Jev key first. Without it, every wiki proposal waits for you.")
      }
    }
  }

  private func isSaving(_ key: String) -> Bool { store.saving.contains(key) }
}

private struct ConnectionFormView: View {
  let store: StoreOf<BoardSettingsFeature>

  var body: some View {
    let form = store.form ?? .init()
    NavigationStack {
      Form {
        if let error = form.error { Text(error).foregroundStyle(.red) }
        Section {
          if form.id == nil {
            Picker("Provider", selection: Binding(get: { form.provider }, set: { store.send(.providerPicked($0)) })) {
              ForEach(IssueHost.allCases) { Text($0.title).tag($0) }
            }
          }
          field("Name", prompt: form.provider.title, \.name)
          if form.id == nil {
            field("Address", prompt: form.provider.addressPrompt, \.url).keyboardType(.URL).textContentType(.URL)
            if form.provider == .jira {
              field("Email", prompt: "Your Atlassian account’s email", \.email).keyboardType(.emailAddress)
            }
          }
        } footer: {
          if form.isInsecure {
            Label("This address uses http://. Your token will be sent unencrypted.", systemImage: "lock.open").foregroundStyle(.orange)
          }
        }
        Section {
          SecureField("Access token", text: binding(\.token), prompt: Text(form.id == nil ? form.provider.tokenPrompt : "Keep the saved token"))
            .textInputAutocapitalization(.never)
            .autocorrectionDisabled()
        } footer: {
          Text(form.provider.tokenHint)
        }
      }
      .disabled(form.isSaving)
      .navigationTitle(form.id == nil ? "Add Connection" : "Edit Connection")
      .navigationBarTitleDisplayMode(.inline)
      .screenName("Board › Connection")
      .toolbar {
        ToolbarItem(placement: .cancellationAction) { Button("Cancel") { store.send(.connectionCancelled) }.disabled(form.isSaving) }
        ToolbarItem(placement: .confirmationAction) {
          if form.isSaving { ProgressView() } else {
            Button("Save") { store.send(.connectionSubmitted) }.disabled(!form.canSave)
          }
        }
      }
    }
    .hidesFromScreenshots(while: !form.token.isEmpty)
    .interactiveDismissDisabled(form.isSaving)
  }

  private func field(_ title: String, prompt: String, _ path: WritableKeyPath<BoardSettingsFeature.ConnectionForm, String>) -> some View {
    TextField(title, text: binding(path), prompt: Text(prompt))
      .textInputAutocapitalization(path == \.name ? .words : .never)
      .autocorrectionDisabled()
      .accessibilityLabel(title)
  }

  private func binding(_ path: WritableKeyPath<BoardSettingsFeature.ConnectionForm, String>) -> Binding<String> {
    Binding(get: { store.form?[keyPath: path] ?? "" }, set: { text in
      guard var form = store.form else { return }
      form[keyPath: path] = text
      store.send(.connectionEdited(form))
    })
  }
}

extension BoardRole {
  var title: String {
    switch self {
    case .orchestrator: "Orchestrator"
    case .plan: "Plan"
    case .implement: "Implement"
    case .review: "Review"
    case .qa: "QA"
    case .describe: "Functional Description"
    case .wiki: "Wiki Agent"
    }
  }

  var hint: String {
    switch self {
    case .orchestrator: "Runs the task’s session and delegates each role to its subagent. Empty uses the plan’s model."
    case .plan: "Reads the task and the repository and writes the plan. Empty uses the server’s default."
    case .implement: "Writes the code the plan describes. Empty keeps the plan’s model."
    case .review: "Reviews the change. In a split task it sends what it finds back to the implementer. Empty keeps the previous stage’s model."
    case .qa: "Checks the acceptance criteria and reports blockers. Empty keeps the previous stage’s model."
    case .describe: "Writes the functional description from the task’s notes. Empty uses the plan’s model."
    case .wiki: "Reads each finished task and proposes what the wiki should keep or correct. Empty uses the plan’s model."
    }
  }
}
