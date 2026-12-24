package ai.opencode.feature.drawer.board

import ai.opencode.core.dependencies.dependency
import ai.opencode.core.dependencies.Clock
import ai.opencode.core.store.Effect
import ai.opencode.core.store.cancellable
import ai.opencode.core.strings.localized
import ai.opencode.feature.drawer.R
import ai.opencode.server.OpenCodeClientError
import kotlinx.coroutines.CancellationException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/** The workspace's three tabs. */
@Suppress("EnumEntryName")
enum class WorkspaceTab {
    board, wiki, projects;

    val title: String
        get() = when (this) {
            board -> localized(R.string.drawer_board_title)
            wiki -> localized(R.string.drawer_wiki_title)
            projects -> localized(R.string.drawer_projects_title)
        }
}

/**
 * The board, the wiki and the projects have no server events, so each page reads again after a
 * while, while it's on screen.
 */
object WorkspacePolling {
    val boardActive: Duration = 1_500.milliseconds
    val boardIdle: Duration = 5.seconds
    val taskThread: Duration = 4.seconds
    val wiki: Duration = 10.seconds
    val wikiScanning: Duration = 3.seconds
    val projects: Duration = 5.seconds
}

internal fun Throwable.workspaceError(): OpenCodeClientError =
    this as? OpenCodeClientError ?: OpenCodeClientError(localized(R.string.drawer_workspace_unknown_error))

/** One client call as an action, whichever way it ends. */
internal fun <T, A> request(action: (Result<T>) -> A, work: suspend () -> T): Effect<A> = Effect.run { send ->
    val result = try {
        Result.success(work())
    } catch (cancellation: CancellationException) {
        throw cancellation
    } catch (error: Exception) {
        Result.failure(error.workspaceError())
    }
    send(action(result))
}

/** [request] for a call whose answer isn't read. */
internal fun <A> attempt(action: (OpenCodeClientError?) -> A, work: suspend () -> Unit): Effect<A> =
    request({ action(it.exceptionOrNull() as? OpenCodeClientError) }, work)

/** Sends [action] after [interval], replacing the wait under [id]. */
internal fun <A> pollEffect(id: Any, interval: Duration, action: A): Effect<A> {
    val clock = dependency(Clock)
    return Effect.run<A> { send ->
        clock.sleep(interval)
        send(action)
    }.cancellable(id, cancelInFlight = true)
}

/** Why it failed in words worth showing, or null when the message only says that it did. */
internal val OpenCodeClientError.reason: String?
    get() {
        answer?.let { return it.message.trim().ifEmpty { null } }
        if (statusCode != null && statusCode != 401) return null
        return message.trim().takeIf { it.isNotEmpty() && it != OpenCodeClientError.UNREACHABLE_MESSAGE }
    }

/** “Couldn’t start the task. The branch already exists.”: what failed, and the server's reason when it gave one. */
internal fun OpenCodeClientError.summary(failure: String): String =
    reason?.let { localized(R.string.drawer_workspace_failure_reason, failure, it) } ?: failure
