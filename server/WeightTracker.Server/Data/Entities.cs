namespace WeightTracker.Server.Data;

/// <summary>The weight of one day, in whole kilograms. One entry per day, no time of day.</summary>
public sealed class WeightEntry
{
    public DateOnly Date { get; set; }

    public int Kg { get; set; }
}

/// <summary>
/// A dish eaten on a day: title, calories and the AI's health score (1 bad … 5 optimal) with its reason. No time of day, no
/// meal type, no macronutrients. The dishes of a day are shown in the order they were entered (<see cref="Id"/>).
/// </summary>
public sealed class Meal
{
    public int Id { get; set; }

    public DateOnly Date { get; set; }

    public string Title { get; set; } = "";

    /// <summary>Calories of one piece; the whole dish has <see cref="Quantity"/> times as many.</summary>
    public int Calories { get; set; }

    /// <summary>How many equal pieces were eaten ("10× Plätzchen", "2× Cappuccino"); 1 for a dish that is not counted.</summary>
    public int Quantity { get; set; } = 1;

    /// <summary>1 (bad) … 5 (optimal); null for a dish entered by hand without the AI's rating.</summary>
    public int? HealthScore { get; set; }

    /// <summary>Why the dish got its score; null without a score.</summary>
    public string? HealthReason { get; set; }

    /// <summary>Drawn by the AI from the title (<see cref="Ai.MealIconPainter"/>), sanitised SVG (<see cref="Ai.IconSvg"/>); null = none (yet).</summary>
    public string? Icon { get; set; }
}

/// <summary>The user's settings; a single row.</summary>
public sealed class UserSettings
{
    public const int SingletonId = 1;
    public const int DefaultDailyCalorieGoal = 1500;

    public int Id { get; set; } = SingletonId;

    public int DailyCalorieGoal { get; set; } = DefaultDailyCalorieGoal;

    /// <summary>Optional target weight in kg, drawn into the weight chart.</summary>
    public int? TargetWeightKg { get; set; }
}
