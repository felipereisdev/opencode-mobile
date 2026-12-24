import ComposableArchitecture
import SwiftUI

/// The Wiki tab: a project's pages and the changes agents propose.
struct WikiView: View {
  let openSession: (String) -> Void
  let openProjects: () -> Void
  @State private var store: StoreOf<WikiFeature>
  @State private var isWriting = false
  @State private var showsDeleted = false

  init(server: OpenCodeServer, projects: [OpenCodeProject], openSession: @escaping (String) -> Void, openProjects: @escaping () -> Void) {
    self.openSession = openSession
    self.openProjects = openProjects
    _store = State(initialValue: Store(initialState: WikiFeature.State(server: server, usedProjects: projects)) { WikiFeature() })
  }

  var body: some View {
    List {
      if let error = store.error { WorkspaceErrorRow(message: error) { store.send(.errorDismissed) } }
      if store.contents != nil, !store.isUnsupported {
        Picker("Section", selection: $store.tab) {
          Text("Pages").tag(WikiFeature.Tab.pages)
          Text(store.pendingCount > 0 ? "Proposals \(store.pendingCount)" : "Proposals").tag(WikiFeature.Tab.proposals)
        }
        .pickerStyle(.segmented)
        .listRowBackground(Color.clear)
        .listRowInsets(EdgeInsets())
        if store.offersScan, let scan = store.shownScan { scanSection(scan) }
        if store.tab == .pages { pages } else { proposals }
      }
    }
    .overlay { placeholder }
    .searchable(text: $store.query, prompt: "Search the Wiki")
    .navigationTitle(store.project?.name ?? "Wiki")
    .navigationBarTitleDisplayMode(.inline)
    .screenName("Wiki")
    .toolbar { toolbar }
    .refreshable { await store.send(.polled).finish() }
    .task { store.send(.appeared) }
    .onDisappear { store.send(.disappeared) }
    .sheet(isPresented: $isWriting) {
      if let projectID = store.projectID {
        WikiEditorView(server: store.server, projectID: projectID, page: nil) { _ in store.send(.polled) }
      }
    }
    .sheet(isPresented: $showsDeleted, onDismiss: { store.send(.polled) }) {
      if let projectID = store.projectID { WikiDeletedView(server: store.server, projectID: projectID) }
    }
  }

  @ViewBuilder private var pages: some View {
    if store.isSearching {
      Section {
        if let hits = store.hits {
          if hits.isEmpty { Text("No page matches.").foregroundStyle(.secondary) }
          ForEach(hits) { hit in
            link(hit.slug, hit.title) {
              Text(hit.section.map { "\(hit.title) › \($0)" } ?? hit.title)
              Text(hit.snippet).font(.footnote).foregroundStyle(.secondary).lineLimit(3)
            }
          }
        } else {
          Text("Searching…").foregroundStyle(.secondary)
        }
      }
    } else {
      Section {
        ForEach(store.contents?.pages ?? []) { page in
          link(page.slug, page.title) {
            Text(page.title)
            Text(page.summary).font(.footnote).foregroundStyle(.secondary).lineLimit(2)
          }
        }
      }
    }
  }

  private func link(_ slug: String, _ title: String, @ViewBuilder label: () -> some View) -> some View {
    NavigationLink {
      WikiPageView(server: store.server, projectID: store.projectID ?? "", slug: slug, title: title)
    } label: {
      VStack(alignment: .leading, spacing: 3, content: label)
    }
  }

  @ViewBuilder private var proposals: some View {
    Picker("Filter", selection: $store.filter) {
      Text("Pending").tag(WikiFeature.Filter.pending)
      Text("Decided").tag(WikiFeature.Filter.decided)
    }
    if store.state.shownProposals.isEmpty {
      Text(store.filter == .pending
        ? "No proposals waiting. Agents propose changes when they learn something durable."
        : "No decided proposals yet.")
        .foregroundStyle(.secondary)
    }
    ForEach(store.state.shownProposals) { proposal in
      WikiProposalCard(
        proposal: proposal, preview: store.previews[proposal.id], server: store.server,
        isBusy: store.busyIDs.contains(proposal.id), openSession: openSession,
        openChanges: { store.send(.previewOpened(proposal.id)) },
        accept: { store.send(.acceptTapped(proposal.id)) }, reject: { store.send(.rejectTapped(proposal.id)) }
      )
    }
  }

  private func scanSection(_ scan: WikiScan) -> some View {
    Section {
      HStack(alignment: .firstTextBaseline, spacing: 10) {
        if scan.state == .running { ProgressView() }
        Text(scan.message).frame(maxWidth: .infinity, alignment: .leading)
        if scan.state != .running {
          Button { store.send(.scanDismissed) } label: { Image(systemName: "xmark").openCodeTapTarget() }
            .buttonStyle(.plain).foregroundStyle(.secondary).accessibilityLabel("Dismiss")
        }
      }
      if scan.proposals > 0, store.tab == .pages {
        Button("See Proposals") { $store.tab.wrappedValue = .proposals }
      }
      Button("Open Session") { openSession(scan.sessionID) }
    }
  }

  @ViewBuilder private var placeholder: some View {
    if store.isUnsupported {
      ContentUnavailableView("No Wiki", systemImage: "book.closed", description: Text("This server has no wiki."))
    } else if store.directory.registry != .unread, store.directory.wikis.isEmpty {
      ContentUnavailableView {
        Label("No Projects Yet", systemImage: "folder")
      } description: {
        Text("Add a project to see its wiki.")
      } actions: {
        Button("Open Projects", action: openProjects).openCodeSecondaryButton()
      }
    } else if let error = store.loadError {
      ContentUnavailableView {
        Label("Couldn’t Load the Wiki", systemImage: "wifi.exclamationmark")
      } description: {
        Text(error)
      } actions: {
        Button("Try Again") { store.send(.appeared) }.openCodeSecondaryButton()
      }
    } else if let contents = store.contents {
      if contents.pages.isEmpty, store.tab == .pages, !store.isSearching, store.shownScan == nil {
        ContentUnavailableView {
          Label("The Wiki Is Empty", systemImage: "book.closed")
        } description: {
          Text("Agents propose pages as they learn the project: architecture, commands, pitfalls. You can write one too.")
        } actions: {
          if store.offersScan {
            Button("Scan the Project") { store.send(.scanTapped) }.openCodePrimaryButton().disabled(store.isStartingScan)
          }
          Button("New Page") { isWriting = true }.openCodeSecondaryButton()
        }
      }
    } else {
      ProgressView("Loading the wiki…")
    }
  }

  @ToolbarContentBuilder private var toolbar: some ToolbarContent {
    ToolbarItem(placement: .primaryAction) {
      Button("New Page", systemImage: "plus") { isWriting = true }.disabled(store.contents == nil)
    }
    if store.directory.wikis.count > 1 {
      ToolbarItem(placement: .secondaryAction) {
        Picker("Project", selection: Binding(get: { store.projectID ?? "" }, set: { store.send(.projectPicked($0)) })) {
          ForEach(store.directory.wikis, id: \.wikiID) { Text($0.name).tag($0.wikiID) }
        }
      }
    }
    if store.offersScan {
      ToolbarItem(placement: .secondaryAction) {
        Button("Scan the Project", systemImage: "doc.text.magnifyingglass") { store.send(.scanTapped) }
          .disabled(store.isStartingScan || store.isScanning)
      }
    }
    ToolbarItem(placement: .secondaryAction) {
      Button("Deleted Pages", systemImage: "trash") { showsDeleted = true }.disabled(store.contents == nil)
    }
  }
}

nonisolated extension WikiScan {
  var message: String {
    let count = proposals == 1 ? "1 proposal." : "\(proposals) proposals."
    return switch state {
    case .running: proposals == 0 ? "Reading the project…" : "Reading the project… \(count)"
    case .done where proposals == 0: ["The scan found nothing to record.", summary].compactMap(\.self).joined(separator: " ")
    case .done: "Scan finished: \(count)"
    case .failed: ["The scan stopped.", error].compactMap(\.self).joined(separator: " ")
    }
  }
}

private struct WikiProposalCard: View {
  let proposal: WikiProposal
  let preview: WikiFeature.Preview?
  let server: OpenCodeServer
  let isBusy: Bool
  let openSession: (String) -> Void
  let openChanges: () -> Void
  let accept: () -> Void
  let reject: () -> Void
  @State private var showsChanges = false

  var body: some View {
    Section {
      VStack(alignment: .leading, spacing: 8) {
        HStack {
          WorkspaceBadge(title: kind.title, tone: kind.tone)
          Spacer()
          Text(proposal.time.createdAt, format: .relative(presentation: .named)).font(.footnote).foregroundStyle(.secondary)
        }
        Text(proposal.title).font(.headline)
        Text(proposal.slug).font(.footnote.monospaced()).foregroundStyle(.secondary)
        Text(proposal.rationale)
        Text(origin).font(.footnote).foregroundStyle(.secondary)
        if let decision { Text(decision).font(.footnote).foregroundStyle(.secondary) }
      }
      .padding(.vertical, 4)
      if let session = proposal.sessionID { Button("Open Session") { openSession(session) } }
      DisclosureGroup("Show Changes", isExpanded: $showsChanges) { changes }
      if proposal.status != .accepted {
        HStack(spacing: 12) {
          if proposal.status == .pending {
            Button(action: reject) { Text("Reject").frame(maxWidth: .infinity) }.openCodeSecondaryButton()
          }
          Button(action: accept) {
            HStack {
              if isBusy { ProgressView() }
              Text(proposal.status == .rejected ? "Accept Anyway" : "Accept")
            }
            .frame(maxWidth: .infinity)
          }
          .openCodePrimaryButton()
        }
        .disabled(isBusy)
      }
    }
    .onChange(of: showsChanges) { _, shown in if shown { openChanges() } }
  }

  @ViewBuilder private var changes: some View {
    if proposal.kind == .delete { Text("Accepting removes this page.").foregroundStyle(.secondary) }
    if proposal.kind != .create {
      Text("Current Page").font(.subheadline.weight(.semibold))
      if case let .loaded(current) = preview {
        WorkspaceMarkdown(source: current.content, server: server)
      } else {
        Text(preview == .failed ? "Couldn’t load the current page" : "Loading the current page…").foregroundStyle(.secondary)
      }
    }
    if proposal.kind != .delete {
      Text("Proposed").font(.subheadline.weight(.semibold))
      Text(proposal.summary).foregroundStyle(.secondary)
      WorkspaceMarkdown(source: proposal.content, server: server)
    }
  }

  private var kind: (title: String, tone: BoardTone) {
    switch proposal.kind {
    case .create: ("Create", .success)
    case .update: ("Update", .active)
    case .delete: ("Delete", .danger)
    }
  }

  private var origin: String { proposal.author == .agent ? "Proposed by an agent" : "Proposed by you" }

  private var decision: String? {
    guard let decision = proposal.decision else { return nil }
    let by = decision.by == .jev ? "Jev" : "you"
    let detail = decision.detail.map { ": \($0)" } ?? ""
    return switch proposal.status {
    case .pending: decision.detail.map { "Jev left it to you: \($0)" }
    case .accepted: "Accepted by \(by)\(detail)"
    case .rejected: "Rejected by \(by)\(detail)"
    }
  }
}
