using Microsoft.EntityFrameworkCore;
using WeightTracker.Server.Data;

namespace WeightTracker.Server.Services;

public sealed record WeightDto(DateOnly Date, int Kg);

/// <param name="Trend">Mean of the weights of the seven days up to and including <paramref name="Date"/>.</param>
public sealed record WeightPointDto(DateOnly Date, int Kg, double Trend);

/// <summary>Weight statistics over a range of days ending at <see cref="To"/>.</summary>
/// <param name="Latest">The newest weight up to <see cref="To"/>, also before the range.</param>
/// <param name="ChangeWeek">
/// Latest minus the newest weight 7 to 14 days older; null if there is none or the latest is more than 7 days before
/// <see cref="To"/>, since the figure would no longer be current.
/// </param>
/// <param name="ChangeMonth">The same for 30 to 60 days.</param>
/// <param name="Min">Lowest weight in the range.</param>
/// <param name="Max">Highest weight in the range.</param>
/// <param name="Average">Mean weight in the range.</param>
/// <param name="TargetKg">The target weight from the settings.</param>
/// <param name="ToTarget">Latest minus target (positive: still above it).</param>
/// <param name="Points">The weights in the range, oldest first, with their 7-day trend.</param>
public sealed record WeightStatsDto(
    DateOnly From,
    DateOnly To,
    WeightDto? Latest,
    int? ChangeWeek,
    int? ChangeMonth,
    int? Min,
    int? Max,
    double? Average,
    int? TargetKg,
    int? ToTarget,
    IReadOnlyList<WeightPointDto> Points);

/// <summary>One weight per day in whole kilograms; entering a day again replaces its weight.</summary>
public sealed class WeightService(IDbContextFactory<AppDbContext> db, Clock clock, ChangeNotifier changes)
{
    public const int TrendDays = 7;

    /// <exception cref="ValidationException">Invalid range.</exception>
    public async Task<IReadOnlyList<WeightDto>> ListAsync(DateOnly from, DateOnly to, CancellationToken ct = default)
    {
        clock.EnsureValidDay(from);
        clock.EnsureValidDay(to);
        if (from > to) throw new ValidationException("Ungültiger Zeitraum.");
        await using var ctx = await db.CreateDbContextAsync(ct);
        return await ctx.Weights.AsNoTracking()
            .Where(w => w.Date >= from && w.Date <= to)
            .OrderBy(w => w.Date)
            .Select(w => new WeightDto(w.Date, w.Kg))
            .ToListAsync(ct);
    }

    public async Task<WeightDto?> GetAsync(DateOnly date, CancellationToken ct = default)
    {
        await using var ctx = await db.CreateDbContextAsync(ct);
        return await ctx.Weights.AsNoTracking().Where(w => w.Date == date).Select(w => new WeightDto(w.Date, w.Kg)).SingleOrDefaultAsync(ct);
    }

    /// <exception cref="ValidationException">Weight out of range or the day lies in the future.</exception>
    public async Task<WeightDto> SetAsync(DateOnly date, int kg, CancellationToken ct = default)
    {
        if (kg is < Limits.MinKg or > Limits.MaxKg)
            throw new ValidationException($"Das Gewicht muss zwischen {Limits.MinKg} und {Limits.MaxKg} kg liegen.");
        clock.EnsureValidDay(date);
        // Upsert in one statement: two first entries of the same day at once (web and phone) must not collide.
        await using var ctx = await db.CreateDbContextAsync(ct);
        await ctx.Database.ExecuteSqlAsync(
            $"INSERT INTO Weights (Date, Kg) VALUES ({date}, {kg}) ON CONFLICT (Date) DO UPDATE SET Kg = excluded.Kg", ct);
        changes.Notify();
        return new WeightDto(date, kg);
    }

    /// <returns>False if the day had no weight.</returns>
    public async Task<bool> DeleteAsync(DateOnly date, CancellationToken ct = default)
    {
        await using var ctx = await db.CreateDbContextAsync(ct);
        var deleted = await ctx.Weights.Where(w => w.Date == date).ExecuteDeleteAsync(ct) > 0;
        if (deleted) changes.Notify();
        return deleted;
    }

    /// <param name="days">Length of the range in days; 0 for everything up to <paramref name="to"/>.</param>
    /// <param name="to">Last day of the range; default today.</param>
    /// <exception cref="ValidationException">Invalid range.</exception>
    public async Task<WeightStatsDto> StatsAsync(int days, DateOnly? to, int? targetKg, CancellationToken ct = default)
    {
        if (days is < 0 or > Limits.MaxRangeDays) throw new ValidationException("Ungültiger Zeitraum.");
        var end = to ?? clock.Today;
        clock.EnsureValidDay(end);
        await using var ctx = await db.CreateDbContextAsync(ct);
        var upToEnd = ctx.Weights.AsNoTracking().Where(w => w.Date <= end);
        var first = await upToEnd.OrderBy(w => w.Date).Select(w => (DateOnly?)w.Date).FirstOrDefaultAsync(ct);
        var start = days > 0 ? end.AddDays(1 - days) : first ?? end;

        // The range plus the days its first trend values reach back to.
        var weights = await upToEnd.Where(w => w.Date >= start.AddDays(1 - TrendDays)).OrderBy(w => w.Date).ToListAsync(ct);
        // Trend as a sliding window over the sorted weights: linear also for years of data.
        var points = new List<WeightPointDto>();
        var (lo, sum) = (0, 0);
        for (var i = 0; i < weights.Count; i++)
        {
            sum += weights[i].Kg;
            while (weights[lo].Date <= weights[i].Date.AddDays(-TrendDays)) sum -= weights[lo++].Kg;
            if (weights[i].Date >= start)
                points.Add(new WeightPointDto(weights[i].Date, weights[i].Kg, (double)sum / (i - lo + 1)));
        }

        var latest = await upToEnd.OrderByDescending(w => w.Date).FirstOrDefaultAsync(ct);
        async Task<int?> ChangeSince(int daysBack)
        {
            if (latest is null || latest.Date < end.AddDays(-daysBack)) return null;
            var newest = latest.Date.AddDays(-daysBack);
            var oldest = newest.AddDays(-daysBack);
            var before = await upToEnd.Where(w => w.Date <= newest && w.Date >= oldest).OrderByDescending(w => w.Date).FirstOrDefaultAsync(ct);
            return before is null ? null : latest.Kg - before.Kg;
        }

        return new WeightStatsDto(
            start,
            end,
            latest is null ? null : new WeightDto(latest.Date, latest.Kg),
            await ChangeSince(7),
            await ChangeSince(30),
            points.Count > 0 ? points.Min(p => p.Kg) : null,
            points.Count > 0 ? points.Max(p => p.Kg) : null,
            points.Count > 0 ? points.Average(p => p.Kg) : null,
            targetKg,
            latest is not null && targetKg is { } t ? latest.Kg - t : null,
            points);
    }
}
