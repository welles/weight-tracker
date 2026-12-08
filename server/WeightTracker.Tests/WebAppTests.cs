using System.Net;
using WeightTracker.Server.Security;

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
    [InlineData("/weight", "Kalorien vs. Gewicht")]
    [InlineData("/settings", "Tageskalorienziel")]
    public async Task Page_renders(string path, string text)
    {
        var response = await _http.GetAsync(path);
        Assert.Equal(HttpStatusCode.OK, response.StatusCode);
        Assert.Contains(text, WebUtility.HtmlDecode(await response.Content.ReadAsStringAsync()));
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
