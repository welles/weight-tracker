using System.Globalization;

namespace WeightTracker.Server.Services;

/// <summary>How much of a dish was eaten, in German: "10× Plätzchen", "0,5 l Mezzo Mix", "Cappuccino".</summary>
public static class Amount
{
    private static readonly CultureInfo German = CultureInfo.GetCultureInfo("de-DE");

    /// <summary>"0,5", "10", "0,125"; no trailing zeros, no thousands separator.</summary>
    public static string Number(double quantity) => Math.Round(quantity, Data.Limits.QuantityDecimals, MidpointRounding.AwayFromZero).ToString("0.###", German);

    /// <summary>"0,5" or "0.5" → 0.5 (a point is never a thousands separator), rounded to three decimals; null if it is no number.</summary>
    public static double? Parse(string? text)
    {
        var s = text?.Trim().Replace(',', '.');
        if (string.IsNullOrEmpty(s) || s.Count(c => c == '.') > 1) return null;
        return double.TryParse(s, NumberStyles.AllowDecimalPoint, CultureInfo.InvariantCulture, out var value)
            ? Math.Round(value, Data.Limits.QuantityDecimals, MidpointRounding.AwayFromZero) : null;
    }

    /// <summary>"0,5 l" or "10×"; empty for a single piece.</summary>
    public static string Of(double quantity, string? unit) =>
        !string.IsNullOrWhiteSpace(unit) ? $"{Number(quantity)} {unit.Trim()}"
        : quantity == 1 ? ""
        : $"{Number(quantity)}×";

    /// <summary>The title with the amount in front: "0,5 l Mezzo Mix", "10× Plätzchen", "Cappuccino".</summary>
    public static string Label(double quantity, string? unit, string title) => Of(quantity, unit) is { Length: > 0 } amount ? $"{amount} {title}" : title;
}
