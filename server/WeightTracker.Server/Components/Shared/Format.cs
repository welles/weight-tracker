using System.Globalization;

namespace WeightTracker.Server.Components.Shared;

/// <summary>German formatting of the web app.</summary>
public static class Format
{
    public static readonly CultureInfo German = CultureInfo.GetCultureInfo("de-DE");

    /// <summary>"Mo, 8. Dez.", with the year if it is not the one of <paramref name="today"/>: "Mo, 8. Dez. 2025".</summary>
    public static string Day(DateOnly d, DateOnly today) =>
        d.ToString(d.Year == today.Year ? "ddd, d. MMM" : "ddd, d. MMM yyyy", German);

    /// <summary>"8.12.", with the year "8.12.25".</summary>
    public static string Short(DateOnly d, bool year = false) => d.ToString(year ? "d.M.yy" : "d.M.", German);

    /// <summary>"Montag, 8. Dezember 2026"</summary>
    public static string Long(DateOnly d) => d.ToString("dddd, d. MMMM yyyy", German);

    /// <summary>"+2 kg", "−1 kg", "±0 kg"</summary>
    public static string Delta(int kg, string unit = "kg") => kg switch
    {
        > 0 => $"+{kg} {unit}",
        < 0 => $"−{-kg} {unit}",
        _ => $"±0 {unit}",
    };

    public static string Number(double value, int decimals = 0) => value.ToString("N" + decimals, German);

    /// <summary>"10× Plätzchen"; a single piece without a count: "Cappuccino".</summary>
    public static string Pieces(int quantity, string title) => quantity > 1 ? $"{quantity}× {title}" : title;
}
