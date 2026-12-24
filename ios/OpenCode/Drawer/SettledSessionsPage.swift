import ComposableArchitecture
import SwiftUI

/// “Session settled” and Undo, for a few seconds.
struct SettleUndoRow: View {
  let undo: () -> Void

  var body: some View {
    HStack {
      Label("Session settled", systemImage: "checkmark.circle").foregroundStyle(.secondary)
      Spacer()
      Button("Undo", action: undo)
        .fontWeight(.semibold)
        .buttonStyle(.borderless)
        .frame(minWidth: 44, minHeight: 44)
        .accessibilityIdentifier("settle-undo")
    }
    .font(.subheadline)
  }
}

/// The Settled page: tap to open, swipe to reopen or delete, and Delete All.
struct SettledSessionsPage: View {
  let store: StoreOf<HomeFeature>
  let selectedSessionID: String?
  let select: (String) -> Void
  @State private var isConfirmingDeleteAll = false

  var body: some View {
    let rows = store.state.settledRows()
    TimelineView(.everyMinute) { context in
      List {
        if let error = store.deletionError {
          Text(error).font(.footnote).foregroundStyle(.red).listRowBackground(Color.clear)
        }
        ForEach(rows) { row in
          Button { select(row.id) } label: { InboxSidebarRowView(row: row, now: context.date, server: store.server) }
            .listRowBackground(row.id == selectedSessionID ? Color.primary.opacity(0.08) : Color.clear)
            .swipeActions(edge: .trailing) {
              Button("Reopen", systemImage: "arrow.uturn.backward") { store.send(.settling(.reopenTapped(row.id))) }.tint(.indigo)
              Button("Delete", systemImage: "trash") { store.send(.deleteSessionTapped(row.id)) }.tint(.red)
            }
            .accessibilityIdentifier("settled-row-\(row.id)")
        }
        if let footer = store.state.settledPageFooter() {
          SettledPageFooterRow(footer: footer, pagesRead: store.sessionPages.pagesRead) { store.send(.sessionPages($0)) }
            .listRowBackground(Color.clear)
        }
      }
      .listStyle(.plain)
      .scrollContentBackground(.hidden)
      .overlay {
        if rows.isEmpty, store.state.settledPageFooter() == nil { ContentUnavailableView("No Settled Sessions", systemImage: "checkmark.circle") }
      }
    }
    .background(ThemePalette.canvas)
    .navigationTitle("Settled")
    .navigationBarTitleDisplayMode(.inline)
    .toolbar(.visible, for: .navigationBar)
    .toolbar {
      ToolbarItem(placement: .primaryAction) {
        Button("Delete All", systemImage: "trash") { isConfirmingDeleteAll = true }
          .disabled(store.state.deletableSettledSessions().isEmpty)
          .accessibilityIdentifier("settled-delete-all")
      }
    }
    .alert("Delete All Settled Sessions?", isPresented: $isConfirmingDeleteAll) {
      Button("Cancel", role: .cancel) {}
      Button("Delete All", role: .destructive) { store.send(.settling(.deleteAllConfirmed)) }
    } message: {
      Text("Every settled session is deleted from the server, with its subagents, including those that settled by themselves after a week without activity. Sessions still running stay.")
    }
  }
}

/// Reads the next page of older sessions as it comes on screen.
private struct SettledPageFooterRow: View {
  let footer: DrawerListFooter
  let pagesRead: Int
  let send: (HomeFeature.SessionPagesAction) -> Void

  var body: some View {
    switch footer {
    case .loading:
      ProgressView()
        .frame(maxWidth: .infinity)
        .task(id: pagesRead) { send(.loadMoreRequested) }
    case .failed:
      HStack {
        Text("Couldn’t load more sessions").font(.footnote).foregroundStyle(.secondary)
        Spacer(minLength: 8)
        Button("Try Again") { send(.retryTapped) }
      }
    }
  }
}
