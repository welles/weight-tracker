using WeightTracker.Server.Services;

namespace WeightTracker.Tests;

public sealed class AmountTests
{
    [Theory]
    [InlineData("0,5", 0.5)]
    [InlineData("0.5", 0.5)]
    [InlineData(" 200 ", 200.0)]
    [InlineData("1.000", 1.0)]
    [InlineData("0,1249", 0.125)]
    [InlineData(",5", 0.5)]
    [InlineData("0,0005", 0.001)]
    [InlineData("", null)]
    [InlineData("1,5,0", null)]
    [InlineData("-1", null)]
    [InlineData("abc", null)]
    public void Amounts_take_comma_or_point_as_the_decimal_separator(string text, double? expected) =>
        Assert.Equal(expected, Amount.Parse(text));

    [Theory]
    [InlineData(10, null, "Plätzchen", "10× Plätzchen")]
    [InlineData(0.5, " l ", "Mezzo Mix", "0,5 l Mezzo Mix")]
    [InlineData(1, "Packung", "Gummibärchen", "1 Packung Gummibärchen")]
    [InlineData(1, "", "Cappuccino", "Cappuccino")]
    [InlineData(1500, "g", "Nudeln", "1500 g Nudeln")]
    public void The_amount_goes_before_the_title(double quantity, string? unit, string title, string expected) =>
        Assert.Equal(expected, Amount.Label(quantity, unit, title));

    [Theory]
    [InlineData(85.0, null, "85 kcal je Stück")]
    [InlineData(420.0, " l ", "420 kcal je l")]
    [InlineData(3.5, "g", "3,5 kcal je g")]
    [InlineData(105.0, "Scheiben", "105 kcal je Einheit")]
    [InlineData(1234.0, "kg", "1.234 kcal je kg")]
    public void The_rate_names_its_unit_only_where_it_reads_right(double rate, string? unit, string expected) =>
        Assert.Equal(expected, Amount.PerUnit(rate, unit));
}
