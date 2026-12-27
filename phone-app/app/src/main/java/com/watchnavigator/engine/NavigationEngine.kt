package com.watchnavigator.engine

import com.watchnavigator.model.LatLng
import com.watchnavigator.model.NavRoute
import com.watchnavigator.model.NavStep
import com.watchnavigator.util.GeoUtils

data class NavigationProgress(
    val currentStepIndex: Int,
    val currentStep: NavStep,
    /** The step whose maneuver comes next, [remainingDistanceToNextTurnMeters] ahead. */
    val upcomingStep: NavStep,
    val remainingDistanceToNextTurnMeters: Int,
    val totalRemainingDistanceMeters: Int,
    val isArrived: Boolean = false,
    val isOffRoute: Boolean = false,
    val offRouteDistanceMeters: Double = 0.0,
    /** True while the rider is close enough to the upcoming maneuver to be alerted. */
    val isAlertDue: Boolean = false
)

class NavigationEngine(
    val route: NavRoute,
    val stepAdvanceThresholdMeters: Double = DEFAULT_STEP_ADVANCE_THRESHOLD_METERS,
    val arrivalThresholdMeters: Double = 25.0,
    val offRouteThresholdMeters: Double = 50.0,
    val alertDistanceMeters: Double = DEFAULT_ALERT_DISTANCE_METERS
) {
    private var _currentStepIndex: Int = 0
    val currentStepIndex: Int
        get() = _currentStepIndex

    private var _isArrived: Boolean = false
    val isArrived: Boolean
        get() = _isArrived

    /**
     * Progress at the start of the route, before the first location arrives.
     */
    fun initialProgress(): NavigationProgress? {
        val firstStep = route.steps.firstOrNull() ?: return null
        return NavigationProgress(
            currentStepIndex = 0,
            currentStep = firstStep,
            upcomingStep = route.upcomingStepAfter(0),
            remainingDistanceToNextTurnMeters = firstStep.distanceMeters,
            totalRemainingDistanceMeters = route.totalDistanceMeters,
            isAlertDue = firstStep.distanceMeters <= alertDistanceMeters
        )
    }

    /**
     * Processes a new user GPS coordinate and returns the updated navigation progress.
     */
    fun processLocation(location: LatLng): NavigationProgress {
        if (route.steps.isEmpty()) {
            _isArrived = true
            val fallbackStep =
                NavStep(
                    instruction = "Arrived at destination",
                    streetName = route.destinationAddress,
                    maneuver = com.watchnavigator.model.ManeuverType.ARRIVE,
                    distanceMeters = 0,
                    durationSeconds = 0,
                    startLocation = location,
                    endLocation = location,
                    polylinePoints = listOf(location)
                )
            return NavigationProgress(
                currentStepIndex = 0,
                currentStep = fallbackStep,
                upcomingStep = fallbackStep,
                remainingDistanceToNextTurnMeters = 0,
                totalRemainingDistanceMeters = 0,
                isArrived = true
            )
        }

        if (_isArrived) {
            val lastStep = route.steps.last()
            return NavigationProgress(
                currentStepIndex = route.steps.lastIndex,
                currentStep = lastStep,
                upcomingStep = route.upcomingStepAfter(route.steps.lastIndex),
                remainingDistanceToNextTurnMeters = 0,
                totalRemainingDistanceMeters = 0,
                isArrived = true
            )
        }

        // 1. Check destination arrival
        val destination = route.destination ?: route.steps.last().endLocation
        val distToDestination = GeoUtils.distanceBetweenMeters(location, destination)
        val isAtLastStep = _currentStepIndex == route.steps.lastIndex

        if (distToDestination <= arrivalThresholdMeters && (isAtLastStep || distToDestination <= 15.0)) {
            _isArrived = true
            _currentStepIndex = route.steps.lastIndex
            return NavigationProgress(
                currentStepIndex = _currentStepIndex,
                currentStep = route.steps.last(),
                upcomingStep = route.upcomingStepAfter(route.steps.lastIndex),
                remainingDistanceToNextTurnMeters = 0,
                totalRemainingDistanceMeters = 0,
                isArrived = true
            )
        }

        // 2. Evaluate step progression
        evaluateStepProgression(location)

        // 3. Current active step calculations
        val currentStep = route.steps[_currentStepIndex]
        val remainingInStep = GeoUtils.remainingDistanceAlongStep(location, currentStep)

        // 4. Calculate total remaining distance across all subsequent steps
        var totalRemaining = remainingInStep
        for (i in (_currentStepIndex + 1) until route.steps.size) {
            totalRemaining += route.steps[i].distanceMeters
        }

        // 5. Check off-route status
        val distanceToRoute = calculateDistanceToRoute(location)
        val isOffRoute = distanceToRoute > offRouteThresholdMeters

        return NavigationProgress(
            currentStepIndex = _currentStepIndex,
            currentStep = currentStep,
            upcomingStep = route.upcomingStepAfter(_currentStepIndex),
            remainingDistanceToNextTurnMeters = remainingInStep,
            totalRemainingDistanceMeters = totalRemaining,
            isArrived = false,
            isOffRoute = isOffRoute,
            offRouteDistanceMeters = distanceToRoute,
            isAlertDue = remainingInStep <= alertDistanceMeters
        )
    }

    private fun evaluateStepProgression(location: LatLng) {
        while (_currentStepIndex < route.steps.lastIndex) {
            val currentStep = route.steps[_currentStepIndex]
            val nextStep = route.steps[_currentStepIndex + 1]

            val distToEndOfCurrent = GeoUtils.distanceBetweenMeters(location, currentStep.endLocation)
            val distToStartOfNext = GeoUtils.distanceBetweenMeters(location, nextStep.startLocation)

            // At the corner, move on only once the next step is at least as close as this one,
            // so the turn stays on screen until the rider has reached it.
            if (distToEndOfCurrent <= stepAdvanceThresholdMeters || distToStartOfNext <= stepAdvanceThresholdMeters) {
                val currentPolyDist = GeoUtils.distanceToStepPolyline(location, currentStep)
                val nextPolyDist = GeoUtils.distanceToStepPolyline(location, nextStep)

                if (nextPolyDist <= currentPolyDist) {
                    _currentStepIndex++
                    continue
                }
            }

            // Otherwise catch up if no location arrived near the corner: the rider has left this step
            // and is on one of the next two. Being near a later step is not enough, because the
            // route may cross the road the rider is still on.
            if (GeoUtils.distanceToStepPolyline(location, currentStep) < ON_STEP_DISTANCE_METERS) break
            val stepsAhead =
                (1..2).firstOrNull { ahead ->
                    val step = route.steps.getOrNull(_currentStepIndex + ahead) ?: return@firstOrNull false
                    GeoUtils.distanceToStepPolyline(location, step) < ON_STEP_DISTANCE_METERS
                } ?: break
            _currentStepIndex += stepsAhead
        }
    }

    /**
     * Calculates the shortest distance in meters from the user's location to the active route polyline/steps.
     */
    fun calculateDistanceToRoute(location: LatLng): Double {
        if (route.steps.isEmpty()) return 0.0

        var minDist = GeoUtils.distanceToStepPolyline(location, route.steps[_currentStepIndex])

        // Check upcoming steps within reach (up to 3 steps ahead: +1, +2, +3)
        val checkLimit = minOf(_currentStepIndex + 4, route.steps.size)
        for (i in (_currentStepIndex + 1) until checkLimit) {
            val stepDist = GeoUtils.distanceToStepPolyline(location, route.steps[i])
            if (stepDist < minDist) {
                minDist = stepDist
            }
        }

        // Cross-check against overviewPolyline if available
        if (route.overviewPolyline.size >= 2) {
            val polyDist = GeoUtils.findClosestPointOnPolyline(location, route.overviewPolyline).distanceToPolylineMeters
            if (polyDist < minDist) {
                minDist = polyDist
            }
        }

        return minDist
    }

    fun reset() {
        _currentStepIndex = 0
        _isArrived = false
    }

    companion object {
        const val DEFAULT_STEP_ADVANCE_THRESHOLD_METERS = 25.0
        const val DEFAULT_ALERT_DISTANCE_METERS = 150.0
        private const val ON_STEP_DISTANCE_METERS = 20.0
    }
}
