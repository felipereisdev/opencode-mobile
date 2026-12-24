package ai.opencode.feature.drawer

import ai.opencode.core.dependencies.Clock
import ai.opencode.core.dependencies.DateClient
import ai.opencode.core.dependencies.DependencyValues
import ai.opencode.core.dependencies.TestClock
import ai.opencode.core.experiments.ExperimentalFeature
import ai.opencode.core.experiments.ExperimentalFeatures
import ai.opencode.core.sharing.SettleMark
import ai.opencode.core.store.TestStore
import ai.opencode.core.testing.TestIsolationRule
import ai.opencode.feature.drawer.HomeFeature.Action
import ai.opencode.feature.drawer.HomeFeatureTestSupport.Harness
import ai.opencode.feature.drawer.HomeFeatureTestSupport.session
import ai.opencode.feature.drawer.HomeFeatureTestSupport.snapshot
import ai.opencode.feature.drawer.board.WorkspaceTab
import ai.opencode.server.OpenCodeClient
import ai.opencode.server.OpenCodeServer
import ai.opencode.server.model.OpenCodeProject
import java.time.Duration
import java.time.Instant
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** Settle Sessions and the workspace's part of Home (both experimental). */
class SessionSettlingTests {
    @get:Rule val isolation = TestIsolationRule()

    private val server = OpenCodeServer(url = "http://localhost:9", username = "", password = "")
    private val now = Instant.parse("2026-12-24T12:00:00Z")
    private val ms = now.toEpochMilli()
    private val week = SettleRules.settlesAfterMilliseconds

    private fun aged(id: String, ago: Duration) = session(id, updatedAt = now.minus(ago), idle = 2_000, viewed = 2_000)

    private fun DependencyValues.Builder.world(on: Set<ExperimentalFeature>) {
        this[ExperimentalFeatures] = ExperimentalFeatures { it in on }
        this[DateClient] = DateClient.constant(now)
        this[Clock] = TestClock()
    }

    private inner class World(scope: CoroutineScope, on: Set<ExperimentalFeature>, active: Set<String> = emptySet(), change: (HomeFeature.State) -> HomeFeature.State = { it }) {
        private val harness = Harness(scope)
        val deleted = CopyOnWriteArrayList<String>()
        val store: TestStore<HomeFeature.State, Action> = harness.store(
            harness.state {
                HomeFeature.State(
                    server = server,
                    snapshot = snapshot(
                        listOf(aged("fresh", Duration.ofMinutes(1)), aged("second", Duration.ofMinutes(2)), aged("old", Duration.ofDays(8))),
                        active = active,
                        projects = listOf(OpenCodeProject(id = "p", name = "opencode", directory = "/p")),
                    ),
                )
            }.let(change),
        ) {
            world(on)
            this[OpenCodeClient] = HomeFeatureTestSupport.client { copy(deleteSession = { _, id -> deleted += id }) }
        }.also { it.exhaustive = false }

        fun <T> read(block: HomeFeature.State.() -> T): T = store.withDependencies { store.state.block() }
        val recents: List<String> get() = read { drawerSessions.recents.map { it.id } }
        val pinned: List<String> get() = read { drawerSessions.pinned.map { it.id } }
        val settled: List<String> get() = read { settledRows().map { it.id } }
        suspend fun settle(action: SettleAction) = store.send(Action.Settle(action))
    }

    private val settling = setOf(ExperimentalFeature.settleSessions)

    private fun mark(action: SettleMark.Action, ago: Long, duringRun: Boolean = false, idleAt: Long? = null) = SettleMark(action, ms - ago, duringRun, idleAt)

    @Test fun theRulesOfAMark() {
        fun settled(mark: SettleMark?, activity: Long, running: Boolean = false, idle: Long? = null, needsInput: Boolean = false) = SettleRules.isSettled(
            mark, session("s", updatedAt = Instant.ofEpochMilli(ms - activity), idle = idle), running, needsInput, ms,
        )
        assertFalse(settled(null, week - 1))
        assertTrue(settled(null, week))
        assertFalse(settled(null, week, running = true))
        assertFalse(settled(null, week, needsInput = true))
        val mark = mark(SettleMark.Action.settled, 100)
        assertTrue(settled(mark, 100))
        assertFalse(settled(mark, 99))
        val midRun = mark(SettleMark.Action.settled, 100, duringRun = true, idleAt = ms - 200)
        assertTrue("its own run doesn't bring it back", settled(midRun, 1, running = true, idle = ms - 200))
        assertFalse("the end of the run does", settled(midRun, 1, idle = ms - 1))
        assertFalse("nor does it hide a later run", settled(midRun, 1, running = true, idle = ms - 50))
        assertFalse(settled(mark(SettleMark.Action.reopened, 0), week * 2))
    }

    @Test fun offChangesNothing() = runTest {
        val world = World(this, on = emptySet())
        assertEquals(listOf("fresh", "second", "old"), world.recents)
        assertTrue(world.settled.isEmpty())
        world.store.skipInFlightEffects()
    }

    @Test fun aWeekWithoutActivitySettlesASessionButSearchFindsIt() = runTest {
        val world = World(this, on = settling)
        assertEquals(listOf("fresh", "second"), world.recents)
        assertEquals(listOf("old"), world.settled)
        val searching = World(this, on = settling) { it.copy(search = "old") }
        assertTrue("old" in searching.recents)
    }

    @Test fun settlingUnpinsAndUndoPutsItBack() = runTest {
        val world = World(this, on = settling)
        world.store.send(Action.TogglePin("fresh"))
        world.store.send(Action.TogglePin("second"))
        val pinned = world.pinned
        assertEquals(setOf("fresh", "second"), pinned.toSet())
        world.settle(SettleAction.SettleTapped(listOf("second")))
        assertEquals(listOf("fresh"), world.pinned)
        assertEquals(listOf("second", "old"), world.settled)
        world.settle(SettleAction.UndoTapped)
        assertEquals(pinned, world.pinned)
        assertNull(world.store.state.settleUndo)
        world.store.skipInFlightEffects()
    }

    @Test fun reopeningKeepsAnOldSession() = runTest {
        val world = World(this, on = settling)
        world.settle(SettleAction.ReopenTapped(listOf("old")))
        assertTrue(world.settled.isEmpty())
        assertTrue("old" in world.recents)
        world.store.skipInFlightEffects()
    }

    @Test fun deleteAllAsksAndLeavesASessionThatRuns() = runTest {
        val world = World(this, on = settling, active = setOf("fresh"))
        world.settle(SettleAction.SettleTapped(listOf("fresh")))
        assertEquals(listOf("fresh", "old"), world.settled)
        world.settle(SettleAction.DeleteAllTapped)
        assertEquals(listOf("old"), world.store.state.pendingSettledDeletion)
        world.settle(SettleAction.DeleteAllCancelled)
        assertNull(world.store.state.pendingSettledDeletion)
        assertTrue(world.store.state.sessions.any { it.id == "old" })
        world.settle(SettleAction.DeleteAllTapped)
        world.settle(SettleAction.DeleteAllConfirmed)
        world.store.skipReceivedActions()
        HomeFeatureTestSupport.settle()
        assertEquals(listOf("fresh"), world.settled)
        assertEquals(listOf("old"), world.deleted.toList())
        world.store.skipInFlightEffects()
    }

    @Test fun theWorkspaceOpensOnlyWithItsExperiment() = runTest {
        val off = World(this, on = emptySet())
        off.store.send(Action.Workspace(WorkspaceAction.Opened(WorkspaceTab.board)))
        assertNull(off.store.state.workspace)
        val on = World(this, on = setOf(ExperimentalFeature.board))
        on.store.send(Action.Workspace(WorkspaceAction.Opened(WorkspaceTab.board)))
        on.store.send(Action.Workspace(WorkspaceAction.TabPicked(WorkspaceTab.wiki)))
        assertEquals(WorkspaceTab.wiki, on.store.state.workspace)
        on.store.send(Action.Workspace(WorkspaceAction.NewSessionTapped("/made")))
        on.store.skipReceivedActions()
        assertNull(on.store.state.workspace)
        assertEquals("/made", on.store.state.sessionDetail?.draftProject?.directory)
        on.store.skipInFlightEffects()
    }
}
