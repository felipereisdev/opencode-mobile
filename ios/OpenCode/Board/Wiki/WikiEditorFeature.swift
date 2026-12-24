import ComposableArchitecture
import Foundation

/// A new wiki page, or an edit that a newer version can refuse.
@Reducer
struct WikiEditorFeature {
  static let summaryLimit = 240

  @ObservableState
  struct State: Equatable {
    var server: OpenCodeServer
    var projectID: String
    /// The page as it was opened; nil writes a new one.
    var page: WikiPage?
    var title: String
    var slug = ""
    var summary: String
    var content: String
    var isSaving = false
    /// The server refused an edit: the page may have changed since it was
    /// opened, which its words say.
    var offersReload = false
    var error: String?
    var saved: WikiPage?

    init(server: OpenCodeServer, projectID: String, page: WikiPage? = nil) {
      self.server = server
      self.projectID = projectID
      self.page = page
      title = page?.title ?? ""
      summary = page?.summary ?? ""
      content = page?.content ?? ""
    }

    var canSave: Bool {
      func isWritten(_ text: String) -> Bool { !text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty }
      return !isSaving && isWritten(title) && isWritten(summary) && summary.count <= WikiEditorFeature.summaryLimit
    }

    var hasChanges: Bool {
      title != page?.title ?? "" || summary != page?.summary ?? "" || content != page?.content ?? "" || !slug.isEmpty
    }
  }

  enum Action: BindableAction, Equatable, Sendable {
    case binding(BindingAction<State>)
    case saveTapped
    case saveFinished(Result<WikiPage, OpenCodeClientError>)
    /// Puts the latest version in the editor in place of the edit.
    case reloadTapped
    case reloaded(Result<WikiPage, OpenCodeClientError>)
  }

  @Dependency(\.wikiClient) var wiki
  @Dependency(\.haptics) var haptics

  var body: some Reducer<State, Action> {
    BindingReducer()
    Reduce { state, action in
      let (server, project) = (state.server, state.projectID)
      switch action {
      case .binding:
        return .none

      case .saveTapped:
        guard state.canSave else { return .none }
        state.isSaving = true
        state.error = nil
        haptics.play(.confirm)
        let title = state.title.trimmingCharacters(in: .whitespacesAndNewlines)
        let summary = state.summary.trimmingCharacters(in: .whitespacesAndNewlines)
        let content = state.content
        if let page = state.page {
          let change = WikiPageChange(title: title, summary: summary, content: content, baseVersion: page.version)
          return .request({ [wiki] () throws(OpenCodeClientError) in try await wiki.update(server, project, page.slug, change) }, Action.saveFinished)
        }
        let slug = state.slug.trimmingCharacters(in: .whitespacesAndNewlines)
        let page = NewWikiPage(slug: slug.isEmpty ? nil : slug, title: title, summary: summary, content: content)
        return .request({ [wiki] () throws(OpenCodeClientError) in try await wiki.create(server, project, page) }, Action.saveFinished)

      case let .saveFinished(result):
        state.isSaving = false
        switch result {
        case let .success(page):
          state.saved = page
        case let .failure(error):
          state.offersReload = state.page != nil && error.answer != nil
          state.error = error.summary("Couldn’t save the page")
          haptics.play(.error)
        }
        return .none

      case .reloadTapped:
        guard let slug = state.page?.slug, !state.isSaving else { return .none }
        state.isSaving = true
        return .request({ [wiki] () throws(OpenCodeClientError) in try await wiki.page(server, project, slug) }, Action.reloaded)

      case let .reloaded(result):
        switch result {
        case let .success(page):
          state = State(server: server, projectID: project, page: page)
        case let .failure(error):
          state.isSaving = false
          state.error = error.summary("Couldn’t load the page")
        }
        return .none
      }
    }
  }
}
