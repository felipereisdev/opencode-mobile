import ComposableArchitecture
import SwiftUI

struct IssueImportView: View {
  let openProjects: () -> Void
  /// The board reads its tasks again.
  let added: () -> Void
  @State private var store: StoreOf<IssueImportFeature>
  @Environment(\.dismiss) private var dismiss

  init(server: OpenCodeServer, choices: [ProjectChoice], project: ProjectChoice, openProjects: @escaping () -> Void, added: @escaping () -> Void) {
    self.openProjects = openProjects
    self.added = added
    _store = State(initialValue: Store(initialState: IssueImportFeature.State(server: server, choices: choices, project: project)) { IssueImportFeature() })
  }

  var body: some View {
    NavigationStack {
      List {
        if store.isBrowsing { filters }
        content
      }
      .overlay { placeholder }
      .searchable(
        text: Binding(get: { store.search }, set: { store.send(.searchChanged($0)) }),
        placement: .navigationBarDrawer(displayMode: .always), prompt: "Words or a number"
      )
      .autocorrectionDisabled()
      .navigationTitle("Import Issues")
      .navigationBarTitleDisplayMode(.inline)
      .screenName("Board › Import Issues")
      .toolbar {
        ToolbarItem(placement: .cancellationAction) {
          Button(isImporting ? "Stop" : "Close") { store.send(.closed) }
        }
        ToolbarItem(placement: .confirmationAction) {
          if store.isBrowsing {
            Button(store.pickedCount > 0 ? "Import \(store.pickedCount)" : "Import") { store.send(.importTapped) }
              .disabled(store.pickedCount == 0)
              .accessibilityIdentifier("import-submit")
          }
        }
      }
    }
    .interactiveDismissDisabled(isImporting)
    .task { store.send(.appeared) }
    .onChange(of: store.isDone) { _, isDone in if isDone { dismiss() } }
    .onDisappear { if store.addedTasks { added() } }
  }

  private var isImporting: Bool {
    if case .importing = store.phase { return true }
    return false
  }

  private var filters: some View {
    Section {
      if store.choices.count > 1 {
        Picker("Project", selection: Binding(get: { store.project }, set: { store.send(.projectPicked($0)) })) {
          ForEach(store.choices) { Text($0.name).tag($0) }
        }
      }
      if store.project.repositories.count + (store.project.tracker == nil ? 0 : 1) > 1 {
        Picker("Import From", selection: Binding(get: { store.origin }, set: { store.send(.originPicked($0)) })) {
          if let trackerTitle = store.trackerTitle { Text(trackerTitle).tag(IssueImportFeature.Origin.tracker) }
          ForEach(store.project.repositories, id: \.directory) { Text($0.name).tag(IssueImportFeature.Origin.repository($0.directory)) }
        }
      }
      if !store.labels.isEmpty {
        Picker("Label", selection: Binding(get: { store.label }, set: { store.send(.labelPicked($0)) })) {
          Text("Any Label").tag(String?.none)
          ForEach(store.labels, id: \.self) { Text($0).tag(Optional($0)) }
        }
      }
      Toggle("Assigned to Me", isOn: Binding(get: { store.assigned }, set: { store.send(.assignedChanged($0)) }))
    }
  }

  @ViewBuilder private var content: some View {
    switch store.phase {
    case let .listed(list) where !list.issues.isEmpty:
      Section {
        ForEach(list.issues, id: \.number) { issue in row(issue, in: list) }
        switch list.more {
        case .none: EmptyView()
        case .loading: ProgressView().frame(maxWidth: .infinity)
        case .next: Button("Load More") { store.send(.moreRequested) }
        }
      } header: {
        if list.importable.count > 1 {
          Button(list.allPicked ? "Deselect All" : "Select All") { store.send(.allToggled) }
            .font(.subheadline)
            .frame(minHeight: 44)
            .textCase(nil)
        }
      }
    case let .finished(imported, failures):
      Section {
        ForEach(failures) { failure in
          VStack(alignment: .leading, spacing: 4) {
            Text("\(store.state.reference(failure.number)) \(failure.title)")
            Text(failure.reason).font(.footnote).foregroundStyle(.red)
          }
        }
        Button("Back to the List") { store.send(.retryTapped) }
      } header: {
        Text("\(imported) of \(imported + failures.count) issues imported. These weren’t:").textCase(nil)
      }
    default: EmptyView()
    }
  }

  private func row(_ issue: BoardIssue, in list: IssueImportFeature.Listed) -> some View {
    let isImported = issue.taskID != nil
    let isPicked = list.picked.contains(issue.number)
    return Button { store.send(.toggled(issue.number)) } label: {
      HStack(alignment: .firstTextBaseline, spacing: 12) {
        Image(systemName: isImported || isPicked ? "checkmark.circle.fill" : "circle")
          .foregroundStyle(isPicked ? AnyShapeStyle(.tint) : AnyShapeStyle(.tertiary))
          .accessibilityHidden(true)
        VStack(alignment: .leading, spacing: 4) {
          Text(issue.title).foregroundStyle(isImported ? .secondary : .primary)
          Text(detail(issue)).font(.footnote).foregroundStyle(.secondary)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
      }
      .frame(minHeight: 44)
      .contentShape(.rect)
    }
    .buttonStyle(.plain)
    .disabled(isImported)
    .accessibilityAddTraits(isPicked ? .isSelected : [])
  }

  private func detail(_ issue: BoardIssue) -> String {
    var parts = [store.state.reference(issue.number)]
    if issue.taskID != nil { parts.append("Already on the board") }
    if let comments = issue.comments, comments > 0 { parts.append(comments == 1 ? "1 comment" : "\(comments) comments") }
    parts += issue.labels.prefix(3)
    return parts.joined(separator: " · ")
  }

  @ViewBuilder private var placeholder: some View {
    switch store.phase {
    case .loading:
      ProgressView("Loading issues…")
    case let .listed(list) where list.issues.isEmpty:
      if store.search.isEmpty, store.label == nil, !store.assigned {
        ContentUnavailableView("No Open Issues", systemImage: "checkmark.circle", description: Text("There are no open issues to import here."))
      } else {
        ContentUnavailableView("No Issues Match", systemImage: "magnifyingglass", description: Text("Try other words, another label, or issues assigned to anyone."))
      }
    case let .noRepository(message):
      ContentUnavailableView {
        Label("Choose Where the Issues Are", systemImage: "folder.badge.questionmark")
      } description: {
        Text(message)
      } actions: {
        Button("Open Projects") {
          store.send(.closed)
          openProjects()
        }
        .openCodeSecondaryButton()
      }
    case let .failed(message):
      ContentUnavailableView {
        Label("Couldn’t Load the Issues", systemImage: "exclamationmark.triangle")
      } description: {
        Text(message)
      } actions: {
        Button("Try Again") { store.send(.retryTapped) }.openCodeSecondaryButton()
      }
    case let .importing(run):
      VStack(spacing: 12) {
        ProgressView(value: Double(run.done), total: Double(run.total)).frame(maxWidth: 240)
        Text("Importing \(run.done + 1) of \(run.total)").font(.headline)
        Text(run.current.title).foregroundStyle(.secondary).multilineTextAlignment(.center)
        Text("Comments, images and files are copied too, so this can take a while. Tasks land in To Do and wait for you to start them.")
          .font(.footnote).foregroundStyle(.secondary).multilineTextAlignment(.center)
      }
      .padding(32)
      .accessibilityElement(children: .combine)
    default: EmptyView()
    }
  }
}
