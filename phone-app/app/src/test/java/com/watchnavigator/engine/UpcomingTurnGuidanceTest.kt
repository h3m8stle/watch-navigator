package com.watchnavigator.engine

import com.google.common.truth.Truth.assertThat
import com.watchnavigator.data.DirectionsService
import com.watchnavigator.data.WearEngineService
import com.watchnavigator.model.LatLng
import com.watchnavigator.model.ManeuverType
import com.watchnavigator.model.NavRoute
import com.watchnavigator.model.NavStep
import com.watchnavigator.model.TravelMode
import com.watchnavigator.model.WatchConnectionState
import com.watchnavigator.model.WatchNavMessage
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Before
import org.junit.Test

/**
 * Follows one repeatable trace: north on Street A, right onto Street B, left onto Street C, arrive.
 * Each leg is roughly 400 m.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class UpcomingTurnGuidanceTest {
    private val testDispatcher = StandardTestDispatcher()
    private val watch = RecordingWatch()
    private val directions = StubDirections()
    private lateinit var session: NavigationSessionManager

    private val start = LatLng(21.0000, 105.0000)
    private val rightTurn = LatLng(21.0036, 105.0000)
    private val leftTurn = LatLng(21.0036, 105.0039)
    private val destination = LatLng(21.0072, 105.0039)

    private val route =
        routeOf(
            step("Head north on Street A", "Street A", ManeuverType.DEPART, 400, start, rightTurn),
            step("Turn right onto Street B", "Street B", ManeuverType.TURN_RIGHT, 405, rightTurn, leftTurn),
            step("Turn left onto Street C", "Street C", ManeuverType.TURN_LEFT, 400, leftTurn, destination)
        )

    @Before
    fun setUp() {
        session = NavigationSessionManager(watch, directions, testDispatcher)
    }

    @Test
    fun beforeAnyLocation_showsTheFirstTurn() =
        runTest(testDispatcher) {
            startTrip()

            assertShown(turn = "right", street = "Street B", distance = 400..400)
        }

    @Test
    fun beforeTurn_showsThatTurnAndTheDistanceToIt() =
        runTest(testDispatcher) {
            startTrip()

            rideTo(LatLng(21.0018, 105.0000))

            assertShown(turn = "right", street = "Street B", distance = 190..210)
        }

    @Test
    fun justBeforeTheCorner_keepsShowingTheTurnNotTheOneAfterIt() =
        runTest(testDispatcher) {
            startTrip()

            rideTo(LatLng(21.00352, 105.0000))

            assertShown(turn = "right", street = "Street B", distance = 5..15)
        }

    @Test
    fun afterRightTurn_showsTheLeftTurnAhead() =
        runTest(testDispatcher) {
            startTrip()
            rideTo(LatLng(21.0035, 105.0000))

            rideTo(LatLng(21.0036, 105.0002))

            assertShown(turn = "left", street = "Street C", distance = 370..395)
        }

    @Test
    fun whenNoFixLandsNearTheCorner_stillMovesOnToTheNextTurn() =
        runTest(testDispatcher) {
            startTrip()
            rideTo(LatLng(21.0030, 105.0000))

            rideTo(LatLng(21.0036, 105.0010))

            assertShown(turn = "left", street = "Street C", distance = 290..315)
        }

    @Test
    fun whenALaterPartOfTheRouteCrossesThisRoad_keepsShowingTheTurnAhead() =
        runTest(testDispatcher) {
            val corner = LatLng(21.0040, 105.0000)
            val end = LatLng(21.0010, 104.9990)
            val loop = listOf(corner, LatLng(21.0040, 105.0020), LatLng(21.0010, 105.0020), end)
            startTrip(
                routeOf(
                    step("Head north on Street A", "Street A", ManeuverType.DEPART, 445, start, corner),
                    step("Turn right onto Loop", "Loop", ManeuverType.TURN_RIGHT, 853, corner, end).copy(polylinePoints = loop)
                )
            )

            rideTo(LatLng(21.0010, 105.00002))

            assertShown(turn = "right", street = "Loop", distance = 325..340)
        }

    @Test
    fun onLastStep_showsArrivalWithDistanceToDestination() =
        runTest(testDispatcher) {
            startTrip()
            rideTo(LatLng(21.0036, 105.0002))

            rideTo(LatLng(21.0045, 105.0039))

            assertShown(turn = "arrive", street = "Home", distance = 290..310)
            assertThat(session.isNavigating.value).isTrue()
        }

    @Test
    fun atDestination_reportsArrival() =
        runTest(testDispatcher) {
            startTrip()
            rideTo(LatLng(21.0036, 105.0002))
            rideTo(LatLng(21.0045, 105.0039))

            rideTo(destination)

            assertShown(turn = "arrive", street = "Home", distance = 0..0)
            assertThat(session.isNavigating.value).isFalse()
        }

    @Test
    fun phoneProgress_describesTheSameTurnAsTheWatch() =
        runTest(testDispatcher) {
            startTrip()

            rideTo(LatLng(21.0018, 105.0000))

            val progress = session.navigationProgress.value!!
            assertThat(progress.upcomingStep.instruction).isEqualTo("Turn right onto Street B")
            assertThat(progress.remainingDistanceToNextTurnMeters).isEqualTo(watch.lastShown.distanceMeters)
        }

    @Test
    fun afterReroute_showsTheFirstTurnOfTheNewRoute() =
        runTest(testDispatcher) {
            val offRoute = LatLng(21.0018, 105.0020)
            val newCorner = LatLng(21.0036, 105.0020)
            directions.route =
                routeOf(
                    step("Head north on Alley 1", "Alley 1", ManeuverType.DEPART, 200, offRoute, newCorner),
                    step("Turn right onto Street B", "Street B", ManeuverType.TURN_RIGHT, 197, newCorner, leftTurn)
                )
            startTrip()
            val stepBeforeReroute = watch.lastShown.step!!

            rideTo(offRoute)

            assertShown(turn = "right", street = "Street B", distance = 190..210)
            // Same arrow and street as before, but a different turn that needs its own alert
            assertThat(watch.lastShown.step).isGreaterThan(stepBeforeReroute)
        }

    @Test
    fun alert_startsWithinTheChosenDistanceOfTheShownTurn() =
        runTest(testDispatcher) {
            startTrip(alertDistance = 100.0)

            rideTo(LatLng(21.0018, 105.0000))
            assertThat(watch.lastShown.alert).isFalse()

            rideTo(LatLng(21.0029, 105.0000))
            assertThat(watch.lastShown.alert).isTrue()
            assertThat(watch.lastShown.turn).isEqualTo("right")

            rideTo(LatLng(21.0036, 105.0002))
            assertThat(watch.lastShown.turn).isEqualTo("left")
            assertThat(watch.lastShown.alert).isFalse()
        }

    @Test
    fun consecutiveTurnsWithTheSameArrowAndStreet_areDistinguishable() =
        runTest(testDispatcher) {
            val corner2 = LatLng(21.0036, 104.9995)
            startTrip(
                routeOf(
                    step("Head north", "", ManeuverType.DEPART, 400, start, rightTurn),
                    step("Turn left", "", ManeuverType.TURN_LEFT, 52, rightTurn, corner2),
                    step("Turn left", "", ManeuverType.TURN_LEFT, 400, corner2, LatLng(21.0000, 104.9995))
                )
            )

            rideTo(LatLng(21.0034, 105.0000))
            val first = watch.lastShown
            rideTo(LatLng(21.0036, 104.9998))
            val second = watch.lastShown

            assertThat(first.turn to first.street).isEqualTo(second.turn to second.street)
            assertThat(first.step).isNotEqualTo(second.step)
        }

    private fun TestScope.startTrip(
        route: NavRoute = this@UpcomingTurnGuidanceTest.route,
        alertDistance: Double = 150.0
    ) {
        session.startSession(route, TravelMode.DRIVING, "Home", alertDistance)
        advanceUntilIdle()
    }

    private fun TestScope.rideTo(location: LatLng) {
        session.onLocationUpdate(location)
        advanceUntilIdle()
    }

    private fun assertShown(
        turn: String,
        street: String,
        distance: IntRange
    ) {
        val shown = watch.lastShown
        assertThat(shown.turn).isEqualTo(turn)
        assertThat(shown.street).isEqualTo(street)
        assertThat(shown.distanceMeters).isIn(distance.toList())
    }

    private fun step(
        instruction: String,
        street: String,
        maneuver: ManeuverType,
        meters: Int,
        from: LatLng,
        to: LatLng
    ) = NavStep(instruction, street, maneuver, meters, meters / 8, from, to, listOf(from, to))

    private fun routeOf(vararg steps: NavStep) =
        NavRoute(
            origin = steps.first().startLocation,
            destination = steps.last().endLocation,
            destinationAddress = "Home",
            totalDistanceMeters = steps.sumOf { it.distanceMeters },
            totalDurationSeconds = steps.sumOf { it.durationSeconds },
            travelMode = TravelMode.DRIVING,
            overviewPolyline = steps.map { it.startLocation } + steps.last().endLocation,
            steps = steps.toList()
        )

    private class RecordingWatch : WearEngineService {
        private val shown = mutableListOf<WatchNavMessage>()
        val lastShown: WatchNavMessage get() = shown.last()

        override val connectionState: StateFlow<WatchConnectionState> =
            MutableStateFlow(WatchConnectionState.Connected("HUAWEI WATCH GT 5", "GT5"))

        override val isReconnecting: StateFlow<Boolean> = MutableStateFlow(false)

        override suspend fun checkPermissions(): Boolean = true

        override suspend fun requestPermission(): Boolean = true

        override suspend fun checkConnection(): WatchConnectionState = connectionState.value

        override suspend fun sendNavMessage(message: WatchNavMessage): Result<Unit> {
            shown.add(message)
            return Result.success(Unit)
        }

        override suspend fun pingWatch(): Result<Boolean> = Result.success(true)

        override fun startAutoReconnect(onReconnected: (suspend () -> Unit)?) = Unit

        override fun stopAutoReconnect() = Unit

        override fun release() = Unit
    }

    private class StubDirections : DirectionsService {
        var route: NavRoute? = null

        override suspend fun getDirections(
            origin: LatLng,
            destination: LatLng,
            mode: TravelMode
        ): Result<NavRoute> = result()

        override suspend fun getDirectionsByPlaceId(
            origin: LatLng,
            destinationPlaceId: String,
            mode: TravelMode
        ): Result<NavRoute> = result()

        private fun result() = route?.let { Result.success(it) } ?: Result.failure(IllegalStateException("No route"))
    }
}
