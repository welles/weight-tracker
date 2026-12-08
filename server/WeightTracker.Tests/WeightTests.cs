using System.Net;
using System.Net.Http.Json;
using WeightTracker.Server.Services;

namespace WeightTracker.Tests;

public sealed class WeightTests : IAsyncLifetime
{
    private static readonly DateOnly Today = DateOnly.FromDateTime(DateTime.Now);
    private readonly TestServer _server = new();
    private HttpClient _http = null!;

    public ValueTask InitializeAsync()
    {
        _http = _server.CreateClient();
        return ValueTask.CompletedTask;
    }

    public async ValueTask DisposeAsync() => await _server.DisposeAsync();

    private static string D(DateOnly d) => d.ToString("yyyy-MM-dd");

    private async Task SetAsync(DateOnly date, int kg) =>
        (await _http.PutAsJsonAsync($"/api/v1/weights/{D(date)}", new { kg })).EnsureSuccessStatusCode();

    private async Task<WeightStatsDto> StatsAsync(int days, DateOnly? to = null) =>
        await (await _http.GetAsync($"/api/v1/weights/stats?days={days}&to={D(to ?? Today)}")).ReadAsync<WeightStatsDto>();

    [Fact]
    public async Task Entering_a_day_again_replaces_its_weight()
    {
        await SetAsync(Today, 80);
        await SetAsync(Today, 79);
        var list = await (await _http.GetAsync($"/api/v1/weights?from={D(Today.AddDays(-1))}&to={D(Today)}")).ReadAsync<List<WeightDto>>();
        Assert.Equal([new WeightDto(Today, 79)], list);
    }

    [Fact]
    public async Task A_weight_can_be_deleted()
    {
        await SetAsync(Today, 80);
        Assert.Equal(HttpStatusCode.NoContent, (await _http.DeleteAsync($"/api/v1/weights/{D(Today)}")).StatusCode);
        Assert.Equal(HttpStatusCode.NotFound, (await _http.DeleteAsync($"/api/v1/weights/{D(Today)}")).StatusCode);
        Assert.Null((await StatsAsync(30)).Latest);
    }

    [Theory]
    [InlineData(10)]
    [InlineData(500)]
    public async Task Implausible_weights_are_refused(int kg) =>
        Assert.Equal(HttpStatusCode.BadRequest, (await _http.PutAsJsonAsync($"/api/v1/weights/{D(Today)}", new { kg })).StatusCode);

    [Fact]
    public async Task Decimal_weights_are_refused() =>
        Assert.Equal(HttpStatusCode.BadRequest, (await _http.PutAsJsonAsync($"/api/v1/weights/{D(Today)}", new { kg = 80.5 })).StatusCode);

    [Fact]
    public async Task Past_days_are_allowed_future_ones_not()
    {
        await SetAsync(Today.AddDays(-400), 90);
        await SetAsync(Today.AddDays(1), 80); // the phone may be a time zone ahead
        Assert.Equal(HttpStatusCode.BadRequest,
            (await _http.PutAsJsonAsync($"/api/v1/weights/{D(Today.AddDays(2))}", new { kg = 80 })).StatusCode);
    }

    [Fact]
    public async Task Stats_of_an_empty_range()
    {
        var stats = await StatsAsync(30);
        Assert.Null(stats.Latest);
        Assert.Null(stats.Min);
        Assert.Empty(stats.Points);
        Assert.Equal(Today.AddDays(-29), stats.From);
    }

    [Fact]
    public async Task Stats_with_changes_trend_and_target()
    {
        await _http.PutAsJsonAsync("/api/v1/settings", new SettingsDto(1500, 75));
        await SetAsync(Today.AddDays(-40), 90);
        await SetAsync(Today.AddDays(-10), 84);
        await SetAsync(Today.AddDays(-8), 83);
        await SetAsync(Today.AddDays(-2), 81);
        await SetAsync(Today, 80);

        var stats = await StatsAsync(30);
        Assert.Equal(new WeightDto(Today, 80), stats.Latest);
        Assert.Equal(80 - 83, stats.ChangeWeek);   // last weight at least 7 days older: day -8
        Assert.Equal(80 - 90, stats.ChangeMonth);  // day -40, outside the range but still the comparison
        Assert.Equal((80, 84), (stats.Min!.Value, stats.Max!.Value));
        Assert.Equal((84 + 83 + 81 + 80) / 4.0, stats.Average);
        Assert.Equal(75, stats.TargetKg);
        Assert.Equal(5, stats.ToTarget);
        Assert.Equal([Today.AddDays(-10), Today.AddDays(-8), Today.AddDays(-2), Today], stats.Points.Select(p => p.Date));
        // Trend: the weights of the 7 days up to each day
        Assert.Equal([84, (84 + 83) / 2.0, (83 + 81) / 2.0, (81 + 80) / 2.0], stats.Points.Select(p => p.Trend));
    }

    [Fact]
    public async Task All_range_starts_at_the_first_weight()
    {
        await SetAsync(Today.AddDays(-500), 95);
        await SetAsync(Today, 80);
        var stats = await StatsAsync(0);
        Assert.Equal(Today.AddDays(-500), stats.From);
        Assert.Equal(2, stats.Points.Count);
    }

    [Fact]
    public async Task Stats_end_at_the_given_day()
    {
        await SetAsync(Today.AddDays(-5), 82);
        await SetAsync(Today, 80);
        var stats = await StatsAsync(30, Today.AddDays(-1));
        Assert.Equal(new WeightDto(Today.AddDays(-5), 82), stats.Latest);
        Assert.Single(stats.Points);
    }
}
