using System.Net;
using System.Net.Http.Json;
using WeightTracker.Server.Security;
using WeightTracker.Server.Services;

namespace WeightTracker.Tests;

/// <summary>The web app's pages render for the owner behind Access.</summary>
public sealed class WebAppTests : IAsyncLifetime
{
    private readonly TestServer _server = new(cloudflareAccess: true);
    private HttpClient _http = null!;

    public ValueTask InitializeAsync()
    {
        _http = _server.CreateClient();
        _http.DefaultRequestHeaders.Add(CloudflareAccessMiddleware.Header, TestServer.CreateJwt());
        return ValueTask.CompletedTask;
    }

    public async ValueTask DisposeAsync() => await _server.DisposeAsync();

    [Theory]
    [InlineData("/", "Heute")]
    [InlineData("/day/2026-03-01", "Sonntag, 1. März 2026")]
    [InlineData("/calendar/2026/3", "März 2026")]
    [InlineData("/weight", "Linie: Mittel der letzten 7 Tage")]
    [InlineData("/settings", "Tageskalorienziel")]
    public async Task Page_renders(string path, string text)
    {
        var response = await _http.GetAsync(path);
        Assert.Equal(HttpStatusCode.OK, response.StatusCode);
        Assert.Contains(text, WebUtility.HtmlDecode(await response.Content.ReadAsStringAsync()));
    }

    [Fact]
    public async Task The_calendar_shows_each_days_color_instead_of_its_calories()
    {
        var first = new DateOnly(2026, 3, 1);
        int[] totals = [1500, 1501, 2000, 2001]; // the goal is 1500
        for (var i = 0; i < totals.Length; i++)
            (await _http.PostAsJsonAsync("/api/v1/meals", new MealInput(first.AddDays(i), "Suppe", totals[i]))).EnsureSuccessStatusCode();

        var html = WebUtility.HtmlDecode(await _http.GetStringAsync("/calendar/2026/3"));

        var colors = System.Text.RegularExpressions.Regex.Matches(html, "wt-cal-(green|yellow|red)").Select(m => m.Groups[1].Value);
        Assert.Equal(["green", "yellow", "yellow", "red"], colors);
        Assert.DoesNotContain("1.501", html);
        Assert.DoesNotContain("2.001", html);
    }

    [Theory]
    [InlineData("/day/2026-03-01", "href=\"/\"")]
    [InlineData("/calendar/2026/3", "href=\"/calendar\"")]
    public async Task A_past_day_or_month_links_back_to_today(string path, string link)
    {
        var html = await _http.GetStringAsync(path);
        // The button's own anchor: href="/" alone is also the page's <base>, and the menu links to the calendar.
        var anchor = Assert.Single(System.Text.RegularExpressions.Regex.Matches(html, "<a\\b[^>]*>"), a => a.Value.Contains("wt-today"));
        Assert.Contains(link, anchor.Value);
    }

    [Theory]
    [InlineData("/")]
    [InlineData("/calendar")]
    public async Task Today_has_no_link_back_to_today(string path)
    {
        var html = await _http.GetStringAsync(path);
        Assert.DoesNotContain("wt-today", html);
    }

    [Fact]
    public async Task Unknown_page_shows_the_not_found_page()
    {
        var response = await _http.GetAsync("/nope");
        Assert.Equal(HttpStatusCode.NotFound, response.StatusCode);
        Assert.Contains("Seite nicht gefunden", await response.Content.ReadAsStringAsync());
    }

    [Fact]
    public async Task Unknown_api_path_stays_a_bare_404()
    {
        var response = await _http.GetAsync("/api/v1/nope");
        Assert.Equal(HttpStatusCode.NotFound, response.StatusCode);
        Assert.Empty(await response.Content.ReadAsStringAsync());
    }
}
