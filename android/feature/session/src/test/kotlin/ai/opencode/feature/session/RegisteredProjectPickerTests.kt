package ai.opencode.feature.session

import ai.opencode.core.experiments.ExperimentalFeature
import ai.opencode.core.experiments.ExperimentalFeatures
import ai.opencode.core.store.TestStore
import ai.opencode.core.testing.TestIsolationRule
import ai.opencode.server.OpenCodeClientError
import ai.opencode.server.OpenCodeServer
import ai.opencode.server.RegisteredProjectClient
import ai.opencode.server.model.RecordTime
import ai.opencode.server.model.RegisteredProject
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test

/** Registered projects in the Project sheet (Board, Wiki & Projects, experimental). */
class RegisteredProjectPickerTests {
    @get:Rule val isolation = TestIsolationRule()

    private val server = OpenCodeServer(url = "http://localhost:9", username = "", password = "")
    private val shop = RegisteredProject(
        "r", "Shop", repositories = listOf("web", "api").map { RegisteredProject.Repository("/$it", it, it) }, time = RecordTime(1.0, 1.0),
    )

    @Test fun theSheetListsRegisteredProjectsOnlyWithTheExperiment() = runTest {
        var isOn = false
        var fails = true
        val store = TestStore(FolderBrowserFeature.State(server), FolderBrowserFeature(), this) {
            this[ExperimentalFeatures] = ExperimentalFeatures { it == ExperimentalFeature.board && isOn }
            this[RegisteredProjectClient] = RegisteredProjectClient(
                projects = { listOf(shop) },
                folder = { _, _ -> if (fails) throw OpenCodeClientError("HTTP 500", statusCode = 500) else "/made/shop" },
            )
        }
        store.send(FolderBrowserFeature.Action.SheetAppeared)
        isOn = true
        store.send(FolderBrowserFeature.Action.SheetAppeared)
        store.receive(FolderBrowserFeature.Action.RegisteredLoaded(Result.success(listOf(shop)))) { it.copy(registered = listOf(shop)) }
        store.exhaustive = false
        store.send(FolderBrowserFeature.Action.RegisteredTapped(shop))
        store.receive({ it is FolderBrowserFeature.Action.RegisteredOpened })
        assertEquals("Couldn’t open the project", store.state.registeredError)
        assertNull(store.state.openingID)
        fails = false
        store.send(FolderBrowserFeature.Action.RegisteredTapped(shop))
        store.receive(FolderBrowserFeature.Action.Delegate(FolderBrowserFeature.Delegate.Selected("/made/shop")))
        store.finish()
    }
}
