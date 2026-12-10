using Microsoft.EntityFrameworkCore;

namespace WeightTracker.Server.Data;

public sealed class AppDbContext(DbContextOptions<AppDbContext> options) : DbContext(options)
{
    public DbSet<WeightEntry> Weights => Set<WeightEntry>();

    public DbSet<Meal> Meals => Set<Meal>();

    public DbSet<UserSettings> Settings => Set<UserSettings>();

    protected override void OnModelCreating(ModelBuilder b)
    {
        b.Entity<WeightEntry>(e =>
        {
            e.ToTable("Weights");
            e.HasKey(w => w.Date);
        });
        b.Entity<Meal>(e =>
        {
            e.ToTable("Meals");
            e.Property(m => m.Title).HasMaxLength(Limits.TitleLength);
            e.Property(m => m.HealthReason).HasMaxLength(Limits.ReasonLength);
            e.Property(m => m.Unit).HasMaxLength(Limits.UnitLength);
            e.HasIndex(m => m.Date);
        });
        b.Entity<UserSettings>(e =>
        {
            e.ToTable("Settings");
            e.Property(s => s.Id).ValueGeneratedNever();
            e.HasData(new UserSettings());
        });
    }
}

/// <summary>Bounds of the stored values, checked by the services before anything is written.</summary>
public static class Limits
{
    public const int TitleLength = 200;
    public const int ReasonLength = 2000;
    /// <summary>The earliest day an entry may have.</summary>
    public static readonly DateOnly MinDate = new(2000, 1, 1);
    /// <summary>The longest range of the statistics in days, about ten years.</summary>
    public const int MaxRangeDays = 3660;
    public const int MinKg = 20;
    public const int MaxKg = 400;
    /// <summary>The most calories of one dish, its whole amount.</summary>
    public const int MaxCalories = 20_000;
    /// <summary>The largest amount of a dish (e.g. 5000 g).</summary>
    public const double MaxQuantity = 10_000;
    /// <summary>Amounts are kept to three decimals (0,125 l).</summary>
    public const int QuantityDecimals = 3;
    public const int UnitLength = 20;
    public const int MinCalorieGoal = 500;
    public const int MaxCalorieGoal = 10_000;
}
