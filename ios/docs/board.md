# Board, Wiki & Projects

Experimental (`ExperimentalFeature.board`, off by default). A **Board** row at the top of the drawer
opens a sheet with three tabs over the server's `/api/experimental` routes. With the switch off, or
on a server without the routes, nothing else changes. Code: [`OpenCode/Board`](../OpenCode/Board/AGENTS.md).

## Board

- A task is work an agent carries to a pull request, in its own worktree and branch.
- **Columns:** To Do, In Progress, In Review, Done (`BoardTask.column`). An open pull request keeps a
  task in In Review. The first tasks choose the column shown: where the person is needed, else where
  work goes on. After that only a tap moves it.
- **Next action:** Start (Orchestrated: plan, review and QA; or Direct: implement only), Retry, Approve
  Plan, Publish PR, Stop. A task being worked on can't be deleted.
- **A task's page:** description, plan with its subtasks, comments and files; kind, model, what it
  waits for, repositories and usage; links to its sessions, pull requests and issue.
- **New Task:** files upload as they're chosen. With files, the task is made first, the files join it,
  and only then is an agent asked for the description, so it reads them.
- **Import Issues** (server flag `task_import`): open GitHub, GitLab or Jira issues, imported one at a
  time in the list's order. Those that fail are listed with the server's reason.
- **Settings:** a model per role, for every project or one; the autopilot (Jev key, autonomy, approve
  plans, publish, curate the wiki); connections to GitHub, GitLab and Jira.
- **Polling:** 1.5 s while a task is worked on, else 5 s; comments and files 4 s.

## Wiki

- Pages agents search and read, one wiki per project (or per checkout on a server that registers none). An edit sends the version it started from; the
  server refuses one the page has moved past, and Reload Page puts the latest text in the editor.
- **Proposals** are changes agents suggest: Accept, Reject, or Accept Anyway after a rejection.
- **Scan the Project** (server flag `wiki_proactive`) has an agent read the project and propose pages.
- Deleted pages and earlier versions can be restored. Polling: 10 s, 3 s during a scan.

## Projects

- A registered project is a name and its repositories, each with the branch tasks start from and the
  repository on a git host its issues are in, plus an optional task provider (a GitHub or GitLab
  repository, or a Jira project).
- A session on a project of several repositories opens in a folder the server makes to hold them all.
- A new session's Project sheet lists registered projects above the checkouts.
- On a server that registers none, each checkout with sessions counts as a project.

## Settle Sessions

A separate experiment (`ExperimentalFeature.settleSessions`): Settle in a session's hold menu moves it
off the drawer's list to the **Settled** page, unpins it, and offers Undo. It comes back when something
newer happens in it. A session idle for a week settles on its own, except one that is pinned or needs the person.
Marks are kept on this phone per server and session (`settle-marks.json`, `SettleMark`). Search finds
settled sessions. Delete All asks first and leaves running ones.
