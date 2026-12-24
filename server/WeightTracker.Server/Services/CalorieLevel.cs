namespace WeightTracker.Server.Services;

/// <summary>A day's calories against the goal (the app has the same rule in ui/CalorieLevel.kt).</summary>
public enum CalorieLevel
{
    /// <summary>Up to the goal.</summary>
    Green,

    /// <summary>Above the goal by at most <see cref="CalorieLevels.Tolerance"/>.</summary>
    Yellow,

    /// <summary>Further above it.</summary>
    Red,
}

public static class CalorieLevels
{
    /// <summary>Calories above the goal that are still yellow.</summary>
    public const int Tolerance = 500;

    public static CalorieLevel Of(int total, int goal) =>
        total <= goal ? CalorieLevel.Green : total <= goal + Tolerance ? CalorieLevel.Yellow : CalorieLevel.Red;
}
