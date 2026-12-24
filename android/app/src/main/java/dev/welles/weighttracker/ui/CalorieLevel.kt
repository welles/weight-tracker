package dev.welles.weighttracker.ui

/** Calories above the goal that are still yellow. */
const val CALORIE_TOLERANCE = 500

/**
 * A day's calories against the goal: green up to it, yellow up to [CALORIE_TOLERANCE] above it, red beyond (the web app
 * has the same rule in Services/CalorieLevel.cs).
 */
enum class CalorieLevel { Green, Yellow, Red }

fun calorieLevel(total: Int, goal: Int): CalorieLevel = when {
    total <= goal -> CalorieLevel.Green
    total <= goal + CALORIE_TOLERANCE -> CalorieLevel.Yellow
    else -> CalorieLevel.Red
}
