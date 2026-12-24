package ai.opencode.server.model

import kotlinx.serialization.Serializable
import java.time.Instant

/** A page of a project's wiki, which agents search and read (`/api/experimental/wiki`). */
@Serializable
data class WikiPageSummary(
    val id: String,
    val projectID: String,
    val slug: String,
    val title: String,
    val summary: String,
    val version: Int,
    val time: RecordTime,
)

@Serializable
data class WikiPage(
    val id: String,
    val projectID: String,
    val slug: String,
    val title: String,
    val summary: String,
    val version: Int,
    val time: RecordTime,
    val content: String,
)

/** What a page said before a change replaced it or a deletion removed it. */
@Serializable
data class WikiVersion(
    val id: String,
    val pageID: String,
    val slug: String,
    val title: String,
    val summary: String,
    val content: String,
    val version: Int,
    val time: Time,
) {
    @Serializable
    data class Time(val replaced: Double)

    val replacedAt: Instant get() = Instant.ofEpochMilli(time.replaced.toLong())
}

@Serializable
data class WikiSearchHit(
    val slug: String,
    val title: String,
    val summary: String,
    val section: String? = null,
    val snippet: String,
)

@Suppress("EnumEntryName")
@Serializable
data class WikiProposal(
    val id: String,
    val kind: Kind,
    val pageID: String? = null,
    val slug: String,
    val title: String,
    val summary: String,
    val content: String,
    val baseVersion: Int? = null,
    val rationale: String,
    val status: Status,
    val author: Author,
    val sessionID: String? = null,
    val taskID: String? = null,
    val decision: Decision? = null,
    val time: RecordTime,
) {
    enum class Kind { create, update, delete }
    enum class Status { pending, accepted, rejected }
    enum class Author { agent, user }

    @Serializable
    data class Decision(
        val by: Author,
        /** On a pending proposal, why Jev left it to the person. */
        val detail: String? = null,
    ) {
        enum class Author { user, jev }
    }
}

/** The last reading of a whole project for its wiki. */
@Suppress("EnumEntryName")
@Serializable
data class WikiScan(
    val state: State,
    val sessionID: String,
    val proposals: Int,
    val summary: String? = null,
    val error: String? = null,
) {
    enum class State { running, done, failed }
}

@Serializable
data class WikiSettings(
    /** Jev accepts or rejects proposals while the board's key is saved. */
    val autoCurate: Boolean,
)

@Serializable
data class NewWikiPage(
    /** Made from the title when null. */
    val slug: String? = null,
    val title: String,
    val summary: String,
    val content: String,
)

@Serializable
data class WikiPageChange(
    val title: String,
    val summary: String,
    val content: String,
    /** The version the edit started from; a page changed since is refused. */
    val baseVersion: Int,
)
