package top.ghhccghk.yadea.ui

import kotlin.test.Test
import kotlin.test.assertEquals

class MainNavigationTest {
    @Test
    fun explicitStartDestinationsResolveToTheirRootOrRequestedPage() {
        assertEquals(listOf(MainRoute.VehicleHome), initialMainStack(MainScreenStartDestination.Vehicle))
        assertEquals(listOf(MainRoute.ConnectionDevices), initialMainStack(MainScreenStartDestination.Connection))
        val settingsStack = initialMainStack(MainScreenStartDestination.Settings)
        assertEquals(MainRoute.AppSettings, settingsStack.last())
        assertEquals(listOf(MainRoute.MoreMenu), popMainRoute(settingsStack))
    }

    @Test
    fun selectingTopLevelTabClearsChildRouteHistory() {
        val stack = navigateToMainRoute(selectMainTab(MainTab.More), MainRoute.VehicleDiagnostics)

        assertEquals(MainTab.More, stack.last().tab)
        assertEquals(listOf(MainRoute.VehicleHome), selectMainTab(MainTab.Vehicle))
        assertEquals(listOf(MainRoute.MoreMenu), selectMainTab(MainTab.More))
        assertEquals(listOf(MainRoute.ConnectionDevices), selectMainTab(MainTab.Connection))
    }

    @Test
    fun backReturnsToPreviousChildAndLeavesRootForHost() {
        val moreToVehicle = navigateToMainRoute(selectMainTab(MainTab.More), MainRoute.VehicleSettings)
        val connectionToMirror = navigateToMainRoute(selectMainTab(MainTab.Connection), ConnectionSection.Mirror.toMainRoute())
        val vehicleToDetails = navigateToMainRoute(selectMainTab(MainTab.Vehicle), VehicleSection.Details.toMainRoute())

        assertEquals(listOf(MainRoute.MoreMenu), popMainRoute(moreToVehicle))
        assertEquals(listOf(MainRoute.ConnectionDevices), popMainRoute(connectionToMirror))
        assertEquals(listOf(MainRoute.VehicleHome), popMainRoute(vehicleToDetails))
        for (tab in MainTab.entries) {
            assertEquals(selectMainTab(tab), popMainRoute(selectMainTab(tab)))
        }
    }

    @Test
    fun routeTransitionsAvoidDuplicateCurrentDestination() {
        val stack = navigateToMainRoute(selectMainTab(MainTab.Connection), MainRoute.ConnectionMirror)

        assertEquals(stack, navigateToMainRoute(stack, MainRoute.ConnectionMirror))
        assertEquals(selectMainTab(MainTab.Connection), navigateToMainRoute(stack, ConnectionSection.Device.toMainRoute()))
    }

    @Test
    fun backFromDiagnosticsOpenedInSettingsReturnsToSettings() {
        val settings = navigateToMainRoute(selectMainTab(MainTab.More), MainRoute.VehicleSettings)
        val diagnostics = navigateToMainRoute(settings, VehicleSection.Diagnostics.toMainRoute())

        assertEquals(settings, popMainRoute(diagnostics))
    }

    @Test
    fun aboutBelongsToMoreAndReturnsToItsMenu() {
        val more = selectMainTab(MainTab.More)
        val about = navigateToMainRoute(more, MainRoute.About)

        assertEquals(MainTab.More, about.last().tab)
        assertEquals(more, popMainRoute(about))
    }
}
