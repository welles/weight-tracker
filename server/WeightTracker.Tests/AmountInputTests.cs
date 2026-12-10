using WeightTracker.Server.Services;

namespace WeightTracker.Tests;

/// <summary>The web app's amount logic; the same cases as the app's AmountInputTest.</summary>
public sealed class AmountInputTests
{
    private static AmountInput Drink() => AmountInput.Of(0.5, 210);

    private static AmountInput Typed(AmountInput input, params string[] texts)
    {
        foreach (var text in texts) input.SetText(text);
        return input;
    }

    [Fact]
    public void A_new_amount_scales_the_calories()
    {
        Assert.Equal(420, Typed(Drink(), "1").Calories);
        Assert.Equal(315, Typed(Drink(), "0,75").Calories);
        Assert.Equal(315, Typed(Drink(), "0.75").Calories);
        // Halves away from zero, as in the app: 85 × 2,5 = 212,5.
        Assert.Equal(213, Typed(AmountInput.Of(1, 85), "2,5").Calories);
        Assert.Equal(AmountInput.MaxScaledCalories, Typed(AmountInput.Of(1, 600), "2000").Calories);
    }

    [Fact]
    public void The_rate_survives_typing_through_zero()
    {
        var input = Typed(Drink(), "", "0", "0,", "0,25");
        Assert.Equal((0.25, 105, 420.0), (input.Quantity, input.Calories, input.Rate));
    }

    [Fact]
    public void New_calories_set_the_rate_of_a_dish_that_has_one()
    {
        var cookies = AmountInput.Of(10, 500);
        cookies.SetCalories(600);
        Assert.Equal(660, Typed(cookies, "11").Calories);
    }

    [Fact]
    public void In_a_new_dish_typed_calories_are_the_whole_amount()
    {
        var input = AmountInput.Of(1, null);
        input.SetCalories(300);
        Assert.Equal((200.0, 300, null as double?), (Typed(input, "200").Quantity, input.Calories, input.Rate));

        // A second cappuccino by hand: + takes the rate from what is there.
        var cappuccino = AmountInput.Of(1, null);
        cappuccino.SetCalories(85);
        cappuccino.More();
        Assert.Equal((2.0, 170), (cappuccino.Quantity, cappuccino.Calories));
    }

    [Fact]
    public void Calories_typed_without_an_amount_stay()
    {
        var input = Typed(Drink(), "");
        input.SetCalories(300);
        Assert.Equal((15.0, 300), (Typed(input, "1", "15").Quantity, input.Calories));
        Assert.Equal(300, Typed(input, "0", "0,", "0,2", "0,25").Calories);
        input.More();
        Assert.Equal((1.0, 1200), (input.Quantity, input.Calories));
    }

    [Fact]
    public void Plus_and_minus_step_by_whole_numbers()
    {
        var cappuccino = AmountInput.Of(1, 85);
        cappuccino.More();
        Assert.Equal((2.0, 170), (cappuccino.Quantity, cappuccino.Calories));
        var drink = Drink();
        drink.More();
        Assert.Equal("1", drink.Text);
        var many = Typed(Drink(), "20000");
        many.More();
        Assert.Equal("10000", many.Text);
        var less = Typed(Drink(), "20000");
        less.Less();
        Assert.Equal("10000", less.Text);
        var none = Typed(Drink(), "abc");
        none.More();
        Assert.Equal("1", none.Text);
        var one = AmountInput.Of(1, 85);
        one.Less();
        Assert.Equal("1", one.Text);
    }

    [Fact]
    public void Only_valid_amounts_count()
    {
        Assert.Null(Typed(Drink(), "0").Quantity);
        Assert.Null(Typed(Drink(), "10001").Quantity);
        Assert.Null(Typed(Drink(), "1,5,0").Quantity);
        Assert.Equal(0.125, Typed(Drink(), "0,1249").Quantity);
    }
}
