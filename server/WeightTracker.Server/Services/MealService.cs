using Microsoft.EntityFrameworkCore;
using WeightTracker.Server.Data;

namespace WeightTracker.Server.Services;

/// <summary>A dish of a day.</summary>
/// <param name="Calories">The whole dish, all of <paramref name="Quantity"/> together.</param>
/// <param name="HealthScore">1 (bad) … 5 (optimal); null for a dish entered by hand.</param>
/// <param name="Icon">The AI's icon of the dish, a sanitised SVG on a 64×64 canvas; null until it is drawn (a few seconds to minutes after the dish is entered or renamed).</param>
/// <param name="IconPending">No icon yet, and the AI is about to draw it: the clients show a placeholder that breathes. False when
/// there is no AI, today's drawings are used up or the AI gave up on the title (then the icon's place stays empty).</param>
public sealed record MealDto(
    int Id, DateOnly Date, string Title, int Calories, int? HealthScore, string? HealthReason, string? Icon = null, bool IconPending = false,
    double Quantity = 1, string? Unit = null);

/// <summary>
/// What is written for a new dish or an edited one. Day and calories are required (a missing one is refused, not 0).
/// The health score comes from the AI only: on an edit without a score the dish keeps its rating.
/// </summary>
/// <param name="Calories">The whole dish, as in <see cref="MealDto.Calories"/>.</param>
/// <param name="Quantity">
/// How much was eaten in <paramref name="Unit"/>, more than 0 and up to <see cref="Limits.MaxQuantity"/>. Null (an app from before
/// amounts): a new dish is 1 piece, an edited one keeps its amount and unit.
/// </param>
/// <param name="Unit">Free text ("l", "g", "Packung"); null or blank = pieces. Only read with <paramref name="Quantity"/>.</param>
public sealed record MealInput(
    [property: System.Text.Json.Serialization.JsonRequired] DateOnly Date,
    string Title,
    [property: System.Text.Json.Serialization.JsonRequired] int Calories,
    int? HealthScore = null,
    string? HealthReason = null,
    double? Quantity = null,
    string? Unit = null);

/// <summary>A day: its dishes in the order they were entered, their sum, the mean health score and the weight.</summary>
/// <param name="AverageScore">Mean of the dishes' scores; null without a scored dish.</param>
/// <param name="Exceeded">The sum is above the goal.</param>
public sealed record DayDto(
    DateOnly Date, IReadOnlyList<MealDto> Meals, int TotalCalories, double? AverageScore, int Goal, bool Exceeded, int? WeightKg);

/// <summary>A day of the calendar; only days with a dish or a weight.</summary>
public sealed record CalendarDayDto(DateOnly Date, int TotalCalories, int MealCount, double? AverageScore, bool Exceeded, int? WeightKg);

public sealed record CalendarDto(int Year, int Month, int Goal, IReadOnlyList<CalendarDayDto> Days);

/// <summary>A calendar week (Monday to Sunday) with its mean calories and weight (only for older apps, see /weeks).</summary>
/// <param name="AverageCalories">Mean calories per day over the days with at least one dish; null without one.</param>
/// <param name="AverageWeight">Mean of the week's weights; null without one.</param>
public sealed record WeekDto(DateOnly Start, double? AverageCalories, int DaysWithMeals, double? AverageWeight);

public sealed class MealService(
    IDbContextFactory<AppDbContext> db, Clock clock, SettingsService settings, ChangeNotifier changes, Ai.MealIconPainter icons)
{
    /// <exception cref="ValidationException">The day lies outside the allowed range.</exception>
    public async Task<DayDto> DayAsync(DateOnly date, CancellationToken ct = default)
    {
        clock.EnsureValidDay(date);
        var goal = (await settings.GetAsync(ct)).DailyCalorieGoal;
        await using var ctx = await db.CreateDbContextAsync(ct);
        var meals = (await ctx.Meals.AsNoTracking().Where(m => m.Date == date).OrderBy(m => m.Id).ToListAsync(ct)).Select(ToDto).ToList();
        var weight = await ctx.Weights.AsNoTracking().Where(w => w.Date == date).Select(w => (int?)w.Kg).SingleOrDefaultAsync(ct);
        var total = meals.Sum(m => m.Calories);
        return new DayDto(date, meals, total, Average(meals.Select(m => m.HealthScore)), goal, total > goal, weight);
    }

    public async Task<MealDto?> GetAsync(int id, CancellationToken ct = default)
    {
        await using var ctx = await db.CreateDbContextAsync(ct);
        return await ctx.Meals.AsNoTracking().SingleOrDefaultAsync(m => m.Id == id, ct) is { } meal ? ToDto(meal) : null;
    }

    /// <exception cref="ValidationException">Invalid title, calories, score or day.</exception>
    public async Task<MealDto> AddAsync(MealInput input, CancellationToken ct = default) => (await AddRangeAsync([input], ct)).Single();

    /// <summary>The most dishes saved together (the dishes of one AI proposal).</summary>
    public const int MaxBatch = 10;

    /// <summary>Saves several dishes at once (an AI proposal of several dishes): all or none, in the given order.</summary>
    /// <exception cref="ValidationException">None or too many dishes, or one is invalid; then none is saved.</exception>
    public async Task<IReadOnlyList<MealDto>> AddRangeAsync(IReadOnlyList<MealInput>? inputs, CancellationToken ct = default)
    {
        if (inputs is not { Count: > 0 and <= MaxBatch } || inputs.Any(i => i is null))
            throw new ValidationException($"Bitte 1 bis {MaxBatch} Gerichte auf einmal eintragen.");
        var meals = inputs.Select(input =>
        {
            var meal = new Meal();
            Apply(Validate(input), meal);
            return meal;
        }).ToList();
        await using var ctx = await db.CreateDbContextAsync(ct);
        foreach (var meal in meals)
        {
            // Eaten before: the icon of that dish right away (the painter also finds titles that differ in case or spaces).
            var known = await ctx.Meals.AsNoTracking().Where(m => m.Title == meal.Title && m.Icon != null).OrderByDescending(m => m.Id)
                .Select(m => m.Icon).FirstOrDefaultAsync(ct);
            if (Ai.IconSvg.IsCurrent(known)) meal.Icon = known;
            // One by one: the ids keep the given order, which is the order of the day.
            ctx.Meals.Add(meal);
        }
        // One SaveChanges is one transaction: a failure leaves no half of the proposal behind.
        await ctx.SaveChangesAsync(ct);
        changes.Notify();
        return meals.Select(ToDto).ToList();
    }

    /// <returns>Null if there is no such dish.</returns>
    /// <exception cref="ValidationException">Invalid title, calories, score or day.</exception>
    public async Task<MealDto?> UpdateAsync(int id, MealInput input, CancellationToken ct = default)
    {
        Validate(input);
        await using var ctx = await db.CreateDbContextAsync(ct);
        var meal = await ctx.Meals.FindAsync([id], ct);
        if (meal is null) return null;
        // A new title gets a new icon (drawn by the painter); a corrected spelling or case keeps it.
        // Written even if it reads null: the painter may have stored the old title's icon since the dish was read.
        if (Ai.MealIconPainter.Key(input.Title) != Ai.MealIconPainter.Key(meal.Title))
        {
            meal.Icon = null;
            ctx.Entry(meal).Property(m => m.Icon).IsModified = true;
        }
        // Keep the AI's rating when the edit carries none (e.g. only the title or calories were corrected).
        Apply(input.HealthScore is null ? input with { HealthScore = meal.HealthScore, HealthReason = meal.HealthReason } : input, meal);
        await ctx.SaveChangesAsync(ct);
        changes.Notify();
        return ToDto(meal);
    }

    public async Task<bool> DeleteAsync(int id, CancellationToken ct = default)
    {
        await using var ctx = await db.CreateDbContextAsync(ct);
        var deleted = await ctx.Meals.Where(m => m.Id == id).ExecuteDeleteAsync(ct) > 0;
        if (deleted) changes.Notify();
        return deleted;
    }

    /// <exception cref="ValidationException">No valid month.</exception>
    public async Task<CalendarDto> MonthAsync(int year, int month, CancellationToken ct = default)
    {
        if (year is < 2000 or > 2200 || month is < 1 or > 12) throw new ValidationException("Ungültiger Monat.");
        var first = new DateOnly(year, month, 1);
        var last = first.AddMonths(1).AddDays(-1);
        var goal = (await settings.GetAsync(ct)).DailyCalorieGoal;
        await using var ctx = await db.CreateDbContextAsync(ct);
        var meals = await ctx.Meals.AsNoTracking().Where(m => m.Date >= first && m.Date <= last)
            .Select(m => new { m.Date, m.Calories, m.HealthScore }).ToListAsync(ct);
        var weights = await ctx.Weights.AsNoTracking().Where(w => w.Date >= first && w.Date <= last).ToDictionaryAsync(w => w.Date, w => w.Kg, ct);
        var byDay = meals.GroupBy(m => m.Date).ToDictionary(g => g.Key, g => g.ToList());
        var days = byDay.Keys.Union(weights.Keys).Order().Select(d =>
        {
            var dayMeals = byDay.GetValueOrDefault(d) ?? [];
            var total = dayMeals.Sum(m => m.Calories);
            return new CalendarDayDto(d, total, dayMeals.Count, Average(dayMeals.Select(m => m.HealthScore)), total > goal,
                weights.TryGetValue(d, out var kg) ? kg : null);
        }).ToList();
        return new CalendarDto(year, month, goal, days);
    }

    /// <summary>The last <paramref name="count"/> calendar weeks up to the one of <paramref name="to"/>, oldest first.</summary>
    public async Task<IReadOnlyList<WeekDto>> WeeksAsync(int count, DateOnly? to, CancellationToken ct = default)
    {
        if (count is < 1 or > 260) throw new ValidationException("Ungültige Anzahl Wochen.");
        var end = to ?? clock.Today;
        clock.EnsureValidDay(end);
        var lastMonday = end.AddDays(-(((int)end.DayOfWeek + 6) % 7));
        var start = lastMonday.AddDays(-7 * (count - 1));
        // Up to the given day only: dishes already entered for tomorrow do not lower the running week's mean.
        var until = end;
        await using var ctx = await db.CreateDbContextAsync(ct);
        var calories = await ctx.Meals.AsNoTracking().Where(m => m.Date >= start && m.Date <= until)
            .GroupBy(m => m.Date).Select(g => new { Date = g.Key, Total = g.Sum(m => m.Calories) }).ToListAsync(ct);
        var weights = await ctx.Weights.AsNoTracking().Where(w => w.Date >= start && w.Date <= until).ToListAsync(ct);
        return Enumerable.Range(0, count).Select(i =>
        {
            var from = start.AddDays(7 * i);
            var to7 = from.AddDays(6);
            var days = calories.Where(c => c.Date >= from && c.Date <= to7).ToList();
            var kgs = weights.Where(w => w.Date >= from && w.Date <= to7).ToList();
            return new WeekDto(from, days.Count > 0 ? days.Average(d => d.Total) : null, days.Count, kgs.Count > 0 ? kgs.Average(w => w.Kg) : null);
        }).ToList();
    }

    private MealInput Validate(MealInput input)
    {
        if (string.IsNullOrWhiteSpace(input.Title)) throw new ValidationException("Der Titel fehlt.");
        if (input.Title.Any(char.IsControl)) throw new ValidationException("Der Titel enthält ungültige Zeichen.");
        if (input.Title.Trim().Length > Limits.TitleLength) throw new ValidationException($"Der Titel darf höchstens {Limits.TitleLength} Zeichen haben.");
        if (input.Calories is < 0 or > Limits.MaxCalories)
            throw new ValidationException($"Die Kalorien müssen zwischen 0 und {Limits.MaxCalories} liegen.");
        if (input.Quantity is { } q && (double.IsNaN(q) || Math.Round(q, Limits.QuantityDecimals, MidpointRounding.AwayFromZero) <= 0 || q > Limits.MaxQuantity))
            throw new ValidationException($"Die Menge muss größer als 0 und höchstens {Limits.MaxQuantity.ToString("N0", System.Globalization.CultureInfo.GetCultureInfo("de-DE"))} sein.");
        if (input.Quantity is not null && input.Unit?.Trim() is { } unit)
        {
            if (unit.Length > Limits.UnitLength) throw new ValidationException($"Die Einheit darf höchstens {Limits.UnitLength} Zeichen haben.");
            if (unit.Any(char.IsControl)) throw new ValidationException("Die Einheit enthält ungültige Zeichen.");
        }
        if (input.HealthScore is < 1 or > 5) throw new ValidationException("Die Bewertung muss zwischen 1 und 5 liegen.");
        if (input.HealthReason?.Trim().Length > Limits.ReasonLength) throw new ValidationException("Die Begründung ist zu lang.");
        clock.EnsureValidDay(input.Date);
        return input;
    }

    private static void Apply(MealInput input, Meal meal)
    {
        meal.Date = input.Date;
        meal.Title = input.Title.Trim();
        meal.Calories = input.Calories;
        // Without an amount (an app from before amounts) a dish keeps its own; a new one is 1 piece.
        if (input.Quantity is { } quantity)
        {
            meal.Quantity = Math.Round(quantity, Limits.QuantityDecimals, MidpointRounding.AwayFromZero);
            meal.Unit = string.IsNullOrWhiteSpace(input.Unit) ? null : input.Unit.Trim();
        }
        meal.HealthScore = input.HealthScore;
        meal.HealthReason = input.HealthScore is null || string.IsNullOrWhiteSpace(input.HealthReason) ? null : input.HealthReason.Trim();
    }

    private static double? Average(IEnumerable<int?> scores)
    {
        var values = scores.OfType<int>().ToList();
        return values.Count > 0 ? values.Average() : null;
    }

    private MealDto ToDto(Meal m) =>
        new(m.Id, m.Date, m.Title, m.Calories, m.HealthScore, m.HealthReason, m.Icon, m.Icon is null && icons.WillDraw(m.Title), m.Quantity, m.Unit);
}
