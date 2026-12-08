using System.Net;
using System.Net.Http.Json;
using WeightTracker.Server.Api;
using WeightTracker.Server.Services;

namespace WeightTracker.Tests;

public sealed class SettingsTests : IAsyncLifetime
{
    private readonly TestServer _server = new();
    private HttpClient _http = null!;

    public ValueTask InitializeAsync()
    {
        _http = _server.CreateClient();
        return ValueTask.CompletedTask;
    }

    public async ValueTask DisposeAsync() => await _server.DisposeAsync();

    [Fact]
    public async Task Defaults_to_1500_kcal_and_no_target_weight()
    {
        var settings = await (await _http.GetAsync("/api/v1/settings")).ReadAsync<SettingsDto>();
        Assert.Equal(new SettingsDto(1500, null), settings);
    }

    [Fact]
    public async Task Update_is_stored()
    {
        await (await _http.PutAsJsonAsync("/api/v1/settings", new SettingsDto(1800, 75))).ReadAsync<SettingsDto>();
        Assert.Equal(new SettingsDto(1800, 75), await (await _http.GetAsync("/api/v1/settings")).ReadAsync<SettingsDto>());
    }

    [Theory]
    [InlineData(100, null)]
    [InlineData(50_000, null)]
    [InlineData(1500, 5)]
    [InlineData(1500, 1000)]
    public async Task Out_of_range_values_are_refused(int goal, int? target)
    {
        var response = await _http.PutAsJsonAsync("/api/v1/settings", new SettingsDto(goal, target));
        Assert.Equal(HttpStatusCode.BadRequest, response.StatusCode);
        Assert.False(string.IsNullOrWhiteSpace((await response.Content.ReadFromJsonAsync<ErrorDto>())!.Error));
        Assert.Equal(new SettingsDto(1500, null), await (await _http.GetAsync("/api/v1/settings")).ReadAsync<SettingsDto>());
    }

    [Fact]
    public async Task Api_answers_are_not_cached()
    {
        var response = await _http.GetAsync("/api/v1/settings");
        Assert.Equal("no-store", response.Headers.CacheControl?.ToString());
    }
}
