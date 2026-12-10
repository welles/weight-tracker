using WeightTracker.Server.Data;

namespace WeightTracker.Server.Services;

/// <summary>
/// How much of a dish, as typed in the web app (the app's AmountInput, kept the same): the amount as <see cref="Text"/>
/// ("0,5"), and the <see cref="Calories"/> of the whole of it. <see cref="Rate"/> (calories per unit) is kept while the
/// amount is typed, so that changing it scales the calories (0,5 l → 1 l: 210 → 420 kcal) and "0" on the way to "0,5"
/// does not lose it. Calories typed without a rate (a new dish) or without a valid amount leave no rate: they stay as
/// typed until − / + is used, which takes the rate from what is there.
/// </summary>
public sealed class AmountInput
{
    /// <summary>The most a scaled value gets: the calories field stays readable, and the service explains its limit.</summary>
    public const int MaxScaledCalories = 999_999;

    public string Text { get; private set; } = "";

    public int? Calories { get; private set; }

    public double? Rate { get; private set; }

    /// <summary>The amount if it is valid: more than 0, at most <see cref="Limits.MaxQuantity"/>, three decimals.</summary>
    public double? Quantity => Number is { } q && q > 0 && q <= Limits.MaxQuantity ? q : null;

    /// <summary>The number typed, valid or not (e.g. too large); null if it is no number.</summary>
    public double? Number => Amount.Parse(Text);

    /// <summary>A saved dish or a proposal (with its rate), or a new dish (no calories, no rate).</summary>
    public static AmountInput Of(double? quantity, int? calories) => new()
    {
        Text = quantity is { } q ? Amount.Number(q) : "",
        Calories = calories,
        Rate = quantity > 0 && calories is { } c ? c / quantity.Value : null,
    };

    public void SetText(string? text)
    {
        Text = text ?? "";
        if (Quantity is { } q && Rate is { } rate)
            Calories = (int)Math.Round(Math.Min(rate * q, MaxScaledCalories), MidpointRounding.AwayFromZero);
    }

    public void SetCalories(int? calories)
    {
        Calories = calories;
        // Typed calories rescale the rate only if the dish had one (a saved dish, a proposal): in a new dish they are the
        // whole amount however it is typed afterwards ("300" kcal, then "200" g is not 60.000 kcal). Typed without a
        // valid amount, they drop it: the next amount must not overwrite them with it.
        if (calories is { } c) Rate = Rate is not null && Quantity is { } q ? c / q : null;
    }

    /// <summary>One more (a second cappuccino): the next whole number, from what is typed, within 1 … the limit.</summary>
    public void More() => Step(Math.Clamp(Math.Floor(Number ?? 0) + 1, 1, Limits.MaxQuantity));

    /// <summary>One less, down to 1; from a too large number to the limit.</summary>
    public void Less() => Step(Math.Clamp(Math.Ceiling(Number ?? 2) - 1, 1, Limits.MaxQuantity));

    /// <summary>− and + scale from what is there now, also in a new dish or after calories typed without an amount.</summary>
    private void Step(double quantity)
    {
        if (Rate is null && Quantity is { } q && Calories is { } c) Rate = c / q;
        SetText(Amount.Number(quantity));
    }
}
