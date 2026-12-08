using System.Net;
using System.Security.Cryptography;
using System.Text.Json;
using Microsoft.Extensions.Options;
using Microsoft.Extensions.Time.Testing;
using Microsoft.IdentityModel.Tokens;
using WeightTracker.Server.Security;

namespace WeightTracker.Tests;

/// <summary>The cache of Cloudflare's signing keys: refreshed hourly, and early (at most once a minute) for an unknown key.</summary>
public sealed class KeyProviderTests
{
    private readonly FakeTimeProvider _time = new(DateTimeOffset.Parse("2026-12-08T12:00:00Z"));
    private readonly CountingHandler _handler = new();
    private readonly CloudflareKeyProvider _provider;

    public KeyProviderTests() =>
        _provider = new CloudflareKeyProvider(new HttpClient(_handler),
            Options.Create(new CloudflareAccessOptions { TeamDomain = "wt-test.cloudflareaccess.com", Audience = "aud" }), _time);

    [Fact]
    public async Task Keys_are_fetched_from_the_team_and_cached()
    {
        var keys = await _provider.GetKeysAsync(false, default);
        await _provider.GetKeysAsync(false, default);
        Assert.Single(keys);
        Assert.Equal(1, _handler.Calls);
        Assert.Equal("https://wt-test.cloudflareaccess.com/cdn-cgi/access/certs", _handler.LastUrl);
    }

    [Fact]
    public async Task Keys_are_refreshed_after_an_hour()
    {
        await _provider.GetKeysAsync(false, default);
        _time.Advance(TimeSpan.FromMinutes(61));
        await _provider.GetKeysAsync(false, default);
        Assert.Equal(2, _handler.Calls);
    }

    [Fact]
    public async Task A_forced_refresh_waits_a_minute_between_fetches()
    {
        await _provider.GetKeysAsync(false, default);
        await _provider.GetKeysAsync(true, default);
        Assert.Equal(1, _handler.Calls);
        _time.Advance(TimeSpan.FromMinutes(2));
        await _provider.GetKeysAsync(true, default);
        Assert.Equal(2, _handler.Calls);
    }

    private sealed class CountingHandler : HttpMessageHandler
    {
        private static readonly string Jwks = CreateJwks();

        public int Calls { get; private set; }

        public string? LastUrl { get; private set; }

        protected override Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken ct)
        {
            Calls++;
            LastUrl = request.RequestUri?.ToString();
            return Task.FromResult(new HttpResponseMessage(HttpStatusCode.OK) { Content = new StringContent(Jwks) });
        }

        private static string CreateJwks()
        {
            var jwk = JsonWebKeyConverter.ConvertFromRSASecurityKey(new RsaSecurityKey(RSA.Create(2048).ExportParameters(false)) { KeyId = "k1" });
            return JsonSerializer.Serialize(new { keys = new[] { new { kty = jwk.Kty, kid = jwk.Kid, use = "sig", alg = "RS256", n = jwk.N, e = jwk.E } } });
        }
    }
}
