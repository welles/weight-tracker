using System.Globalization;

namespace WeightTracker.Server.Components.Shared;

/// <summary>German formatting of the web app.</summary>
public static class Format
{
    public static readonly CultureInfo German = CultureInfo.GetCultureInfo("de-DE");

    /// <summary>"Mo, 8. Dez." </summary>
    public static string Day(DateOnly d) => d.ToString("ddd, d. MMM", German);

    /// <summary>"8.12."</summary>
    public static string Short(DateOnly d) => d.ToString("d.M.", German);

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
}
