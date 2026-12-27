package com.watchnavigator.model

import org.json.JSONObject

/**
 * @property step number of the shown maneuver, never reused within a trip, so that two turns with the
 * same arrow and street remain distinct on the watch.
 * @property alert true while the rider is within the alert distance of the shown maneuver.
 */
data class WatchNavMessage(
    val turn: String,
    val distanceMeters: Int,
    val street: String = "",
    val step: Int? = null,
    val alert: Boolean = false
) {
    fun toJsonString(): String {
        val escapedTurn = escapeJson(turn)
        val escapedStreet = escapeJson(street)
        val stepField = step?.let { ""","step":$it""" }.orEmpty()
        val alertField = if (alert) ""","alert":true""" else ""
        return """{"turn":"$escapedTurn","distanceMeters":$distanceMeters,"street":"$escapedStreet"$stepField$alertField}"""
    }

    private fun escapeJson(value: String): String {
        val builder = java.lang.StringBuilder()
        for (ch in value) {
            when (ch) {
                '"' -> builder.append("\\\"")
                '\\' -> builder.append("\\\\")
                '\b' -> builder.append("\\b")
                '\n' -> builder.append("\\n")
                '\r' -> builder.append("\\r")
                '\t' -> builder.append("\\t")
                else -> {
                    if (ch < ' ') {
                        builder.append(String.format("\\u%04x", ch.code))
                    } else {
                        builder.append(ch)
                    }
                }
            }
        }
        return builder.toString()
    }

    companion object {
        const val TERMINAL_TURN = "stop"

        fun fromJson(jsonStr: String): WatchNavMessage? {
            return try {
                val json = JSONObject(jsonStr)
                if (!json.has("turn")) return null
                val turn = json.getString("turn")
                if (turn.isBlank()) return null

                val distance =
                    when {
                        json.has("distanceMeters") -> json.getInt("distanceMeters")
                        json.has("distance_m") -> json.getInt("distance_m")
                        else -> 0
                    }

                val street =
                    when {
                        json.has("street") -> json.optString("street", "")
                        json.has("streetName") -> json.optString("streetName", "")
                        else -> ""
                    }

                WatchNavMessage(
                    turn = turn,
                    distanceMeters = distance,
                    street = street,
                    step = if (json.has("step")) json.getInt("step") else null,
                    alert = json.optBoolean("alert", false)
                )
            } catch (e: Exception) {
                null
            }
        }

        /**
         * Guidance towards [upcomingStep], whose maneuver is [distanceMeters] ahead of the rider.
         */
        fun guidance(
            upcomingStep: NavStep,
            distanceMeters: Int,
            step: Int? = null,
            alert: Boolean = false
        ): WatchNavMessage =
            WatchNavMessage(
                turn = upcomingStep.maneuver.watchValue,
                distanceMeters = distanceMeters,
                street = upcomingStep.streetName,
                step = step,
                alert = alert
            )

        fun arrival(destinationName: String = ""): WatchNavMessage =
            WatchNavMessage(
                turn = ManeuverType.ARRIVE.watchValue,
                distanceMeters = 0,
                street = destinationName
            )

        fun stop(): WatchNavMessage =
            WatchNavMessage(
                turn = TERMINAL_TURN,
                distanceMeters = 0,
                street = ""
            )
    }
}
