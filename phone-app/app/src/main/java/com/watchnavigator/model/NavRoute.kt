package com.watchnavigator.model

data class NavRoute(
    val origin: LatLng?,
    val destination: LatLng?,
    val destinationAddress: String,
    val totalDistanceMeters: Int,
    val totalDurationSeconds: Int,
    val travelMode: TravelMode,
    val overviewPolyline: List<LatLng>,
    val steps: List<NavStep>
) {
    /**
     * The step whose maneuver the rider reaches at the end of the step at [stepIndex].
     *
     * A maneuver happens at the start of its own step, so the turn ahead always belongs to the
     * following step. After the last step, the rider arrives.
     */
    fun upcomingStepAfter(stepIndex: Int): NavStep = steps.getOrNull(stepIndex + 1) ?: arrivalStep()

    private fun arrivalStep(): NavStep {
        val location = destination ?: steps.lastOrNull()?.endLocation ?: LatLng(0.0, 0.0)
        return NavStep(
            instruction = "Arrive at destination",
            streetName = destinationAddress,
            maneuver = ManeuverType.ARRIVE,
            distanceMeters = 0,
            durationSeconds = 0,
            startLocation = location,
            endLocation = location,
            polylinePoints = listOf(location)
        )
    }
}
