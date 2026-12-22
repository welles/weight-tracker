using System.Net;
using System.Net.Http.Json;
using WeightTracker.Server.Services;

namespace WeightTracker.Tests;

public sealed class MealTests : IAsyncLifetime
{
    private static readonly DateOnly Today = TestServer.Today;
    private readonly TestServer _server = new();
    private HttpClient _http = null!;

    public ValueTask InitializeAsync()
    {
        _http = _server.CreateClient();
        return ValueTask.CompletedTask;
    }

    public async ValueTask DisposeAsync() => await _server.DisposeAsync();

    private static string D(DateOnly d) => d.ToString("yyyy-MM-dd");

    private async Task<MealDto> AddAsync(DateOnly date, string title, int calories, int? score = null, string? reason = null)
    {
        var response = await _http.PostAsJsonAsync("/api/v1/meals", new MealInput(date, title, calories, score, reason));
        Assert.Equal(HttpStatusCode.Created, response.StatusCode);
        return await response.ReadAsync<MealDto>();
    }

    private async Task<DayDto> DayAsync(DateOnly date) => await (await _http.GetAsync($"/api/v1/days/{D(date)}")).ReadAsync<DayDto>();

    [Fact]
    public async Task The_dishes_of_a_proposal_are_saved_together_in_their_order()
    {
        await AddAsync(Today, "Müsli", 450);
        var response = await _http.PostAsJsonAsync("/api/v1/meals/batch", new[]
        {
            new MealInput(Today, "Käsebrot", 280, 3, "Ok", 1),
            new MealInput(Today, "Schinkenbrot", 300, 2, "Wurst", 1),
            new MealInput(Today, "Kaffee", 5, 4, "Schwarz", 0.25, "l"),
        });
        Assert.Equal(HttpStatusCode.OK, response.StatusCode);
        var saved = await response.ReadAsync<List<MealDto>>();
        Assert.Equal(["Käsebrot", "Schinkenbrot", "Kaffee"], saved.Select(m => m.Title));
        var day = await DayAsync(Today);
        Assert.Equal(["Müsli", "Käsebrot", "Schinkenbrot", "Kaffee"], day.Meals.Select(m => m.Title));
        Assert.Equal(1035, day.TotalCalories);
        Assert.Equal((0.25, "l", 4), (day.Meals[3].Quantity, day.Meals[3].Unit, day.Meals[3].HealthScore));
    }

    public static TheoryData<string> InvalidBatches => new()
    {
        "[]",
        "null",
        "[null]",
        // One invalid dish: none is saved.
        $$"""[{"date":"{{D(Today)}}","title":"Käsebrot","calories":280},{"date":"{{D(Today)}}","title":"","calories":300}]""",
        $$"""[{{string.Join(",", Enumerable.Repeat($$"""{"date":"{{D(Today)}}","title":"Keks","calories":50}""", MealService.MaxBatch + 1))}}]""",
    };

    [Theory]
    [MemberData(nameof(InvalidBatches))]
    public async Task An_invalid_batch_saves_nothing(string json)
    {
        var response = await _http.PostAsync("/api/v1/meals/batch", new StringContent(json, System.Text.Encoding.UTF8, "application/json"));
        Assert.Equal(HttpStatusCode.BadRequest, response.StatusCode);
        Assert.Empty((await DayAsync(Today)).Meals);
    }

    [Fact]
    public async Task A_day_lists_its_dishes_in_entry_order_with_sum_and_mean_score()
    {
        await AddAsync(Today, "Müsli", 450, 4, "Viele Ballaststoffe");
        await AddAsync(Today, "  Pizza  ", 900, 1, "Viel Fett");
        await AddAsync(Today, "Apfel", 80);
        await AddAsync(Today.AddDays(-1), "Gestern", 300, 5);

        var day = await DayAsync(Today);
        Assert.Equal(["Müsli", "Pizza", "Apfel"], day.Meals.Select(m => m.Title));
        Assert.Equal(1430, day.TotalCalories);
        Assert.Equal(2.5, day.AverageScore);
        Assert.Equal(1500, day.Goal);
        Assert.False(day.Exceeded);
        Assert.Null(day.WeightKg);
    }

    [Fact]
    public async Task Exceeding_the_goal_is_flagged()
    {
        await _http.PutAsJsonAsync("/api/v1/settings", new SettingsDto(1000, null));
        await AddAsync(Today, "Burger", 1001, 2);
        (await _http.PutAsJsonAsync($"/api/v1/weights/{D(Today)}", new { kg = 81 })).EnsureSuccessStatusCode();

        var day = await DayAsync(Today);
        Assert.True(day.Exceeded);
        Assert.Equal(1000, day.Goal);
        Assert.Equal(81, day.WeightKg);
    }

    [Fact]
    public async Task An_empty_day()
    {
        var day = await DayAsync(Today);
        Assert.Empty(day.Meals);
        Assert.Equal(0, day.TotalCalories);
        Assert.Null(day.AverageScore);
        Assert.False(day.Exceeded);
    }

    [Fact]
    public async Task A_dish_can_be_edited_and_deleted()
    {
        var meal = await AddAsync(Today, "Nudeln", 700, 3, "Ok");
        var updated = await (await _http.PutAsJsonAsync($"/api/v1/meals/{meal.Id}", new MealInput(Today.AddDays(-1), "Nudeln mit Pesto", 750, 3, "Ok")))
            .ReadAsync<MealDto>();
        Assert.Equal(new MealDto(meal.Id, Today.AddDays(-1), "Nudeln mit Pesto", 750, 3, "Ok"), updated);
        Assert.Equal(updated, await (await _http.GetAsync($"/api/v1/meals/{meal.Id}")).ReadAsync<MealDto>());

        Assert.Equal(HttpStatusCode.NoContent, (await _http.DeleteAsync($"/api/v1/meals/{meal.Id}")).StatusCode);
        Assert.Equal(HttpStatusCode.NotFound, (await _http.DeleteAsync($"/api/v1/meals/{meal.Id}")).StatusCode);
        Assert.Equal(HttpStatusCode.NotFound, (await _http.GetAsync($"/api/v1/meals/{meal.Id}")).StatusCode);
        Assert.Equal(HttpStatusCode.NotFound,
            (await _http.PutAsJsonAsync($"/api/v1/meals/{meal.Id}", new MealInput(Today, "x", 1))).StatusCode);
    }

    [Fact]
    public async Task A_dish_has_an_amount_with_a_free_unit()
    {
        var cookies = await (await _http.PostAsJsonAsync("/api/v1/meals", new MealInput(Today, "Plätzchen", 500, 3, "Zucker", 10))).ReadAsync<MealDto>();
        Assert.Equal(new MealDto(cookies.Id, Today, "Plätzchen", 500, 3, "Zucker", Quantity: 10), cookies);
        var drink = await (await _http.PostAsJsonAsync("/api/v1/meals", new MealInput(Today, "Mezzo Mix", 210, Quantity: 0.5, Unit: " l "))).ReadAsync<MealDto>();
        Assert.Equal((0.5, "l", 210), (drink.Quantity, drink.Unit, drink.Calories));
        var cappuccino = await AddAsync(Today, "Cappuccino", 85, 3, "Milch");
        Assert.Equal((1.0, null as string), (cappuccino.Quantity, cappuccino.Unit));

        // A second one: the amount and the calories of the whole dish.
        var two = await (await _http.PutAsJsonAsync($"/api/v1/meals/{cappuccino.Id}", new MealInput(Today, "Cappuccino", 170, Quantity: 2, Unit: "")))
            .ReadAsync<MealDto>();
        Assert.Equal(new MealDto(cappuccino.Id, Today, "Cappuccino", 170, 3, "Milch", Quantity: 2), two);
        // Kept to three decimals.
        var third = await (await _http.PutAsJsonAsync($"/api/v1/meals/{drink.Id}", new MealInput(Today, "Mezzo Mix", 53, Quantity: 0.12549, Unit: "l")))
            .ReadAsync<MealDto>();
        Assert.Equal(0.125, third.Quantity);

        Assert.Equal(723, (await DayAsync(Today)).TotalCalories);
    }

    [Fact]
    public async Task A_client_without_amounts_keeps_them()
    {
        // An app from before amounts sends none: a new dish is one piece, an edited one keeps its amount and unit.
        var meal = await (await _http.PostAsJsonAsync("/api/v1/meals", new { date = D(Today), title = "Kekse", calories = 300 })).ReadAsync<MealDto>();
        Assert.Equal((1.0, null as string), (meal.Quantity, meal.Unit));

        var drink = await (await _http.PostAsJsonAsync("/api/v1/meals", new MealInput(Today, "Mezzo Mix", 210, Quantity: 0.5, Unit: "l"))).ReadAsync<MealDto>();
        var edited = await (await _http.PutAsJsonAsync($"/api/v1/meals/{drink.Id}", new { date = D(Today), title = "Mezzo Mix", calories = 220 }))
            .ReadAsync<MealDto>();
        Assert.Equal((0.5, "l", 220), (edited.Quantity, edited.Unit, edited.Calories));
    }

    [Theory]
    [InlineData(0, null)]
    [InlineData(-1, null)]
    [InlineData(0.0004, null)]
    [InlineData(10001, null)]
    [InlineData(1, "abcdefghijklmnopqrstu")]
    [InlineData(1, "l\u0000")]
    public async Task Invalid_amounts_are_refused(double quantity, string? unit) =>
        Assert.Equal(HttpStatusCode.BadRequest,
            (await _http.PostAsJsonAsync("/api/v1/meals", new { date = D(Today), title = "Plätzchen", calories = 100, quantity, unit })).StatusCode);

    [Fact]
    public async Task A_reason_without_a_score_is_dropped()
    {
        var meal = await AddAsync(Today, "Brot", 200, null, "Begründung");
        Assert.Null(meal.HealthReason);
    }

    public static TheoryData<string?, int, int?> InvalidMeals => new()
    {
        { "", 100, null },
        { "   ", 100, null },
        { null, 100, null },
        { new string('x', 201), 100, null },
        { "Suppe", -1, null },
        { "Suppe", 20001, null },
        { "Suppe", 100, 0 },
        { "Suppe", 100, 6 },
    };

    [Theory]
    [MemberData(nameof(InvalidMeals))]
    public async Task Invalid_dishes_are_refused(string? title, int calories, int? score) =>
        Assert.Equal(HttpStatusCode.BadRequest,
            (await _http.PostAsJsonAsync("/api/v1/meals", new { date = D(Today), title, calories, healthScore = score })).StatusCode);

    [Fact]
    public async Task Dishes_in_the_future_are_refused() =>
        Assert.Equal(HttpStatusCode.BadRequest,
            (await _http.PostAsJsonAsync("/api/v1/meals", new MealInput(Today.AddDays(2), "Suppe", 100))).StatusCode);

    [Fact]
    public async Task The_calendar_sums_each_day_of_the_month()
    {
        var first = new DateOnly(2026, 3, 1);
        await AddAsync(first, "A", 1000, 5);
        await AddAsync(first, "B", 600, 2);
        await AddAsync(first.AddDays(4), "C", 300);
        await AddAsync(first.AddDays(-1), "Februar", 100);
        await AddAsync(first.AddMonths(1), "April", 100);
        (await _http.PutAsJsonAsync($"/api/v1/weights/{D(first.AddDays(9))}", new { kg = 80 })).EnsureSuccessStatusCode();

        var calendar = await (await _http.GetAsync("/api/v1/calendar/2026/3")).ReadAsync<CalendarDto>();
        Assert.Equal(1500, calendar.Goal);
        Assert.Equal(
        [
            new CalendarDayDto(first, 1600, 2, 3.5, true, null),
            new CalendarDayDto(first.AddDays(4), 300, 1, null, false, null),
            new CalendarDayDto(first.AddDays(9), 0, 0, null, false, 80),
        ], calendar.Days);
    }

    [Theory]
    [InlineData(2026, 13)]
    [InlineData(2026, 0)]
    [InlineData(1999, 5)]
    public async Task Invalid_months_are_refused(int year, int month) =>
        Assert.Equal(HttpStatusCode.BadRequest, (await _http.GetAsync($"/api/v1/calendar/{year}/{month}")).StatusCode);

    [Fact]
    public async Task Weeks_average_calories_over_days_with_dishes_and_the_weights()
    {
        var sunday = new DateOnly(2026, 3, 15);
        await AddAsync(sunday, "A", 2000);
        await AddAsync(sunday.AddDays(-1), "B", 1000);
        await AddAsync(sunday.AddDays(-1), "C", 500);
        await AddAsync(sunday.AddDays(-7), "Vorwoche", 1800);
        await AddAsync(sunday.AddDays(-14), "Zu alt", 1800);
        (await _http.PutAsJsonAsync($"/api/v1/weights/{D(sunday.AddDays(-6))}", new { kg = 80 })).EnsureSuccessStatusCode();
        (await _http.PutAsJsonAsync($"/api/v1/weights/{D(sunday)}", new { kg = 79 })).EnsureSuccessStatusCode();

        var weeks = await (await _http.GetAsync($"/api/v1/weeks?count=2&to={D(sunday)}")).ReadAsync<List<WeekDto>>();
        Assert.Equal(
        [
            new WeekDto(new DateOnly(2026, 3, 2), 1800, 1, null),
            new WeekDto(new DateOnly(2026, 3, 9), 1750, 2, 79.5),
        ], weeks);
    }

    [Theory]
    [InlineData(0)]
    [InlineData(261)]
    public async Task Invalid_week_counts_are_refused(int count) =>
        Assert.Equal(HttpStatusCode.BadRequest, (await _http.GetAsync($"/api/v1/weeks?count={count}")).StatusCode);

    [Theory]
    [InlineData("{\"date\":\"2026-06-15\",\"title\":\"Ohne Kalorien\"}")]
    [InlineData("{\"title\":\"Ohne Tag\",\"calories\":100}")]
    [InlineData("{\"date\":\"2026-06-15\",\"title\":\"A\\u0000B\",\"calories\":100}")]
    public async Task Incomplete_or_broken_dishes_are_refused(string json)
    {
        var response = await _http.PostAsync("/api/v1/meals", new StringContent(json, System.Text.Encoding.UTF8, "application/json"));
        Assert.Equal(HttpStatusCode.BadRequest, response.StatusCode);
    }

    [Fact]
    public async Task An_edit_without_a_score_keeps_the_rating()
    {
        var meal = await AddAsync(Today, "Pizza", 900, 2, "Viel Fett");
        var updated = await (await _http.PutAsJsonAsync($"/api/v1/meals/{meal.Id}", new { date = D(Today), title = "Pizza groß", calories = 1300 }))
            .ReadAsync<MealDto>();
        Assert.Equal(new MealDto(meal.Id, Today, "Pizza groß", 1300, 2, "Viel Fett"), updated);
    }

    [Fact]
    public async Task A_blank_reason_is_stored_as_none()
    {
        var meal = await AddAsync(Today, "Apfel", 80, 5, "   ");
        Assert.Null(meal.HealthReason);
    }

    [Theory]
    [InlineData("1999-12-31")]
    [InlineData("2026-06-17")]
    public async Task Days_outside_the_range_are_refused(string day) =>
        Assert.Equal(HttpStatusCode.BadRequest, (await _http.GetAsync($"/api/v1/days/{day}")).StatusCode);

    [Fact]
    public async Task The_running_week_ignores_dishes_after_today()
    {
        await AddAsync(Today, "Heute", 1000);
        await AddAsync(Today.AddDays(1), "Morgen", 100);
        var weeks = await (await _http.GetAsync($"/api/v1/weeks?count=1&to={D(Today)}")).ReadAsync<List<WeekDto>>();
        Assert.Equal(1000, weeks.Single().AverageCalories);
    }
}
