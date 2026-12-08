using Microsoft.EntityFrameworkCore;
using WeightTracker.Server.Data;

namespace WeightTracker.Server.Services;

/// <summary>Settings shared by the web app and the Android app.</summary>
/// <param name="DailyCalorieGoal">Calories per day; above it the day shows as exceeded.</param>
/// <param name="TargetWeightKg">Optional target weight, drawn into the weight chart.</param>
public sealed record SettingsDto(int DailyCalorieGoal, int? TargetWeightKg);

public sealed class SettingsService(IDbContextFactory<AppDbContext> db, ChangeNotifier changes)
{
    public async Task<SettingsDto> GetAsync(CancellationToken ct = default)
    {
        await using var ctx = await db.CreateDbContextAsync(ct);
        var s = await ctx.Settings.AsNoTracking().SingleAsync(ct);
        return new SettingsDto(s.DailyCalorieGoal, s.TargetWeightKg);
    }

    /// <exception cref="ValidationException">A value is out of range.</exception>
    public async Task<SettingsDto> UpdateAsync(SettingsDto settings, CancellationToken ct = default)
    {
        if (settings.DailyCalorieGoal is < Limits.MinCalorieGoal or > Limits.MaxCalorieGoal)
            throw new ValidationException($"Das Kalorienziel muss zwischen {Limits.MinCalorieGoal} und {Limits.MaxCalorieGoal} liegen.");
        if (settings.TargetWeightKg is < Limits.MinKg or > Limits.MaxKg)
            throw new ValidationException($"Das Zielgewicht muss zwischen {Limits.MinKg} und {Limits.MaxKg} kg liegen.");
        await using var ctx = await db.CreateDbContextAsync(ct);
        var s = await ctx.Settings.SingleAsync(ct);
        s.DailyCalorieGoal = settings.DailyCalorieGoal;
        s.TargetWeightKg = settings.TargetWeightKg;
        await ctx.SaveChangesAsync(ct);
        changes.Notify();
        return new SettingsDto(s.DailyCalorieGoal, s.TargetWeightKg);
    }
}
