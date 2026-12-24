# `OpenCode/Board`: Board, Wiki & Projects

Spec: [docs/board.md](../../docs/board.md). Behind the **Board, Wiki & Projects** experiment.

## What lives here

- **The workspace:** `WorkspaceView.swift` (the sheet and its three tabs), `WorkspacePresentation.swift` (what Home does for it: open, close, open a session, start one in a folder).
- **`Tasks/`:** `BoardRules.swift` (a task's column, need, trail, next action and usage, with no UI), `BoardFeature` (the columns), `TaskFeature` (one task's page), `NewTaskFeature`, `IssueImportFeature`, `BoardSettingsFeature` (role models, autopilot, connections), and their views.
- **`Wiki/`:** `WikiFeature` (pages, proposals, the scan), `WikiPageFeature` (a page, its versions, deleted pages), `WikiEditorFeature`.
- **`Projects/`:** `ProjectsFeature` (the list), `ProjectFormFeature` (one project's repositories, branches and hosts).
- **`Shared/`:** `ProjectChoice.swift` (registered projects, or checkouts on a server without them), `MarkdownEditor.swift`, `WorkspaceMarkdown.swift`, `RoleModelPicker.swift`, `WorkspacePolling.swift` (the intervals and the request effect), `WorkspaceStyle.swift`.
- **Does not belong here:** the routes (`Server/OpenCodeClient+Board.swift`, `Server/OpenCodeClient+Wiki.swift`, `Server/OpenCodeClient+RegisteredProjects.swift`) or Settle Sessions (`Drawer/SessionSettling.swift`).

## Invariants & traps

- **Each page owns its store and polls only on screen:** `.appeared` starts, `.disappeared` cancels. These routes have no server events. Home holds only `isWorkspaceShown`.
- **Rules go in `BoardRules.swift`:** views and reducers read `task.column`, `task.trail`, `task.primaryAction`; they never switch on a status themselves.
- **A server without a route** answers its list with 404, read as `isUnsupported` (`OpenCodeClient.featureList`): the page says so and stops polling.
- **The server explains its refusals:** show `error.summary("Couldn’t …")`, which adds `OpenCodeClientError.answer`'s words. They can name folders and repositories: never log them.
- **A wiki page's `projectID` is the registered project's** (`ProjectChoice.wikiID`), or the checkout's `OpenCodeProject.id` only on a server that registers none.
- **Tokens and keys** leave state once saved and hide from screenshots (`hidesFromScreenshots(while:)`).

## Verification

- Unit: `BoardRulesTests`, `BoardFeatureTests`, `WikiAndProjectsTests`, `SessionSettlingTests`.
