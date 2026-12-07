package com.openauto.dash.roadwatch

/**
 * The round red signs other than a limit that Road watch reads (the
 * companion's SignClassifier, whose [label]s these are), sent to the car in
 * RoadScene.sign. The car shows the ones it holds beside the speed limit: a
 * ban on overtaking for [holdM] metres or until the sign that ends it, a road
 * closed to the car just at the turn it stands on.
 */
enum class RoadSign(val label: String, val holdM: Float) {
    NO_OVERTAKING("no_overtaking", 2_000f),
    NO_OVERTAKING_TRUCKS("no_overtaking_trucks", 2_000f),
    /** Ends both bans on overtaking; it is never held itself. */
    END_NO_OVERTAKING("end_no_overtaking", 0f),
    NO_ENTRY("no_entry", 150f),
    NO_VEHICLES("no_vehicles", 150f),
    NO_TRUCKS("no_trucks", 150f);

    companion object {
        /** The sign a label stands for; null for a limit, "end", "other", "nothing" or a label a newer phone knows. */
        fun of(label: String?): RoadSign? = entries.firstOrNull { it.label == label }

        /** The signs [held] once [seen] is passed. */
        fun after(held: Set<RoadSign>, seen: RoadSign): Set<RoadSign> =
            if (seen == END_NO_OVERTAKING) held - NO_OVERTAKING - NO_OVERTAKING_TRUCKS else held + seen
    }
}
