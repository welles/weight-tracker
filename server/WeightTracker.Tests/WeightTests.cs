using WeightTracker.Server.Api;
using System.Net;
using System.Net.Http.Json;
using WeightTracker.Server.Services;

namespace WeightTracker.Tests;

public sealed class WeightTests : IAsyncLifetime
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
        Assert.Equal(80 - 83, stats.ChangeWeek);   // newest weight 7 to 14 days older: day -8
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

    [Fact]
    public async Task Changes_compare_with_exactly_seven_days_back_and_the_trend_excludes_it()
    {
        await SetAsync(Today.AddDays(-7), 85);
        await SetAsync(Today, 80);
        var stats = await StatsAsync(30);
        Assert.Equal(-5, stats.ChangeWeek);
        Assert.Null(stats.ChangeMonth);
        Assert.Equal(80, stats.Points[^1].Trend); // the trend covers days -6 … 0
    }

    [Fact]
    public async Task Changes_ignore_comparisons_that_are_too_old()
    {
        await SetAsync(Today.AddDays(-100), 90);
        await SetAsync(Today, 80);
        var stats = await StatsAsync(30);
        Assert.Null(stats.ChangeWeek);
        Assert.Null(stats.ChangeMonth);
    }

    [Fact]
    public async Task Changes_are_left_out_when_the_last_weight_is_not_current()
    {
        await SetAsync(Today.AddDays(-29), 85);
        await SetAsync(Today.AddDays(-21), 84);
        var stats = await StatsAsync(30);
        Assert.Equal(new WeightDto(Today.AddDays(-21), 84), stats.Latest);
        Assert.Null(stats.ChangeWeek);
    }

    [Fact]
    public async Task Stats_default_to_the_server_today()
    {
        await SetAsync(Today, 80);
        var stats = await (await _http.GetAsync("/api/v1/weights/stats?days=30")).ReadAsync<WeightStatsDto>();
        Assert.Equal(Today, stats.To);
        Assert.Equal(new WeightDto(Today, 80), stats.Latest);
    }

    [Theory]
    [InlineData("days=-1")]
    [InlineData("days=2147483647")]
    [InlineData("days=30&to=0001-01-05")]
    [InlineData("days=30&to=2026-06-17")]
    public async Task Invalid_ranges_are_refused(string query) =>
        Assert.Equal(HttpStatusCode.BadRequest, (await _http.GetAsync($"/api/v1/weights/stats?{query}")).StatusCode);

    [Fact]
    public async Task Days_before_2000_are_refused() =>
        Assert.Equal(HttpStatusCode.BadRequest, (await _http.PutAsJsonAsync("/api/v1/weights/1999-12-31", new { kg = 80 })).StatusCode);

    [Theory]
    [InlineData("2026-6-1")]
    [InlineData("20260601")]
    public async Task Days_must_be_written_yyyy_MM_dd(string day) =>
        Assert.Equal(HttpStatusCode.NotFound, (await _http.PutAsJsonAsync($"/api/v1/weights/{day}", new { kg = 80 })).StatusCode);

    [Fact]
    public async Task The_server_today_moves_on_at_midnight()
    {
        _server.Time.Advance(TimeSpan.FromDays(1));
        await SetAsync(Today.AddDays(2), 80); // tomorrow of the new today
    }

    [Theory]
    [InlineData("/api/v1/weights/stats?days=30&to=08.06.2026")]
    [InlineData("/api/v1/weights?from=06/01/2026&to=2026-06-15")]
    public async Task Query_days_must_be_written_yyyy_MM_dd(string url)
    {
        var response = await _http.GetAsync(url);
        Assert.Equal(HttpStatusCode.BadRequest, response.StatusCode);
        Assert.Equal("Ungültige Anfrage.", (await response.Content.ReadFromJsonAsync<ErrorDto>())!.Error);
    }

    [Theory]
    [InlineData("{\"kg\":\"80\"}")]
    [InlineData("not json")]
    [InlineData("")]
    public async Task Unreadable_bodies_get_the_error_shape(string body)
    {
        var response = await _http.PutAsync($"/api/v1/weights/{D(Today)}", new StringContent(body, System.Text.Encoding.UTF8, "application/json"));
        Assert.Equal(HttpStatusCode.BadRequest, response.StatusCode);
        Assert.NotNull((await response.Content.ReadFromJsonAsync<ErrorDto>())!.Error);
    }

    [Fact]
    public async Task Simultaneous_first_entries_of_a_day_do_not_collide()
    {
        var responses = await Task.WhenAll(Enumerable.Range(0, 8).Select(i =>
            _http.PutAsJsonAsync($"/api/v1/weights/{D(Today)}", new { kg = 80 + i })));
        Assert.All(responses, r => Assert.Equal(HttpStatusCode.OK, r.StatusCode));
        Assert.Single(await (await _http.GetAsync($"/api/v1/weights?from={D(Today)}&to={D(Today)}")).ReadAsync<List<WeightDto>>());
    }

    [Theory]
    [InlineData("2026-06-15%0A")]
    [InlineData("2026-06-1٣")]
    public async Task Route_days_allow_nothing_but_ascii_digits(string day) =>
        Assert.Equal(HttpStatusCode.NotFound, (await _http.PutAsJsonAsync($"/api/v1/weights/{day}", new { kg = 80 })).StatusCode);

    [Fact]
    public async Task A_wrong_content_type_gets_the_error_shape()
    {
        var response = await _http.PutAsync($"/api/v1/weights/{D(Today)}", new StringContent("{\"kg\":80}"));
        Assert.Equal(HttpStatusCode.UnsupportedMediaType, response.StatusCode);
        Assert.NotNull((await response.Content.ReadFromJsonAsync<ErrorDto>())!.Error);
    }

    [Theory]
    [InlineData("from=2026-06-15&to=2026-06-01")]
    [InlineData("from=1999-01-01&to=2026-06-01")]
    public async Task Invalid_list_ranges_are_refused(string query) =>
        Assert.Equal(HttpStatusCode.BadRequest, (await _http.GetAsync($"/api/v1/weights?{query}")).StatusCode);

    [Fact]
    public async Task The_trend_window_slides_over_long_series()
    {
        for (var i = 0; i < 20; i++) await SetAsync(Today.AddDays(-i), 80 + i % 3);
        var stats = await StatsAsync(0);
        foreach (var p in stats.Points)
        {
            var window = stats.Points.Where(o => o.Date > p.Date.AddDays(-7) && o.Date <= p.Date).Average(o => o.Kg);
            Assert.Equal(window, p.Trend, 9);
        }
    }
}
