using System.Net.Http.Json;
using System.Security.Cryptography;
using Microsoft.AspNetCore.Hosting;
using Microsoft.AspNetCore.Mvc.Testing;
using Microsoft.Extensions.DependencyInjection;
using Microsoft.Extensions.DependencyInjection.Extensions;
using Microsoft.Extensions.Time.Testing;
using Microsoft.IdentityModel.JsonWebTokens;
using Microsoft.IdentityModel.Tokens;
using WeightTracker.Server.Security;

namespace WeightTracker.Tests;

/// <summary>The real server over HTTP, on a temporary SQLite file.</summary>
public sealed class TestServer(
    bool cloudflareAccess = false, string? androidAppPath = null, Action<IServiceCollection>? services = null,
    IReadOnlyDictionary<string, string>? settings = null)
    : WebApplicationFactory<Program>
{
    public const string TeamDomain = "wt-test.cloudflareaccess.com";
    public const string Audience = "test-aud-tag";

    /// <summary>"Today" of the server: a fixed day, so that no test depends on the real date or flakes at midnight.</summary>
    public static readonly DateOnly Today = new(2026, 6, 15);

    /// <summary>The server's clock (time zone UTC), 10:00 on <see cref="Today"/>.</summary>
    public FakeTimeProvider Time { get; } = new(new DateTimeOffset(2026, 6, 15, 10, 0, 0, TimeSpan.Zero));

    private readonly string _dbPath = Path.Combine(Path.GetTempPath(), $"wt-test-{Guid.NewGuid():N}.db");

    public static RsaSecurityKey SigningKey { get; } = new(RSA.Create(2048)) { KeyId = "test-key" };

    protected override void ConfigureWebHost(IWebHostBuilder builder)
    {
        builder.UseEnvironment("Testing");
        builder.UseSetting("ConnectionStrings:Default", $"Data Source={_dbPath}");
        builder.UseSetting("CloudflareAccess:Enabled", cloudflareAccess ? "true" : "false");
        builder.UseSetting("CloudflareAccess:TeamDomain", TeamDomain);
        builder.UseSetting("CloudflareAccess:Audience", Audience);
        builder.UseSetting("WeightTracker:AndroidAppPath", androidAppPath ?? Path.Combine(Path.GetTempPath(), "wt-test-no-android"));
        builder.UseSetting("WeightTracker:DataProtectionKeysPath", Path.Combine(Path.GetTempPath(), "wt-test-keys"));
        foreach (var (key, value) in settings ?? new Dictionary<string, string>()) builder.UseSetting(key, value);
        builder.ConfigureServices(s =>
        {
            s.Replace(ServiceDescriptor.Singleton<ICloudflareKeyProvider>(new StaticKeyProvider(SigningKey)));
            s.Replace(ServiceDescriptor.Singleton<TimeProvider>(Time));
            services?.Invoke(s);
        });
    }

    public T Get<T>() where T : notnull => Services.GetRequiredService<T>();

    public static string CreateJwt(
        string audience = Audience, string issuer = "https://" + TeamDomain, DateTime? expires = null, SecurityKey? key = null,
        string? email = "me@example.com")
    {
        var exp = expires ?? DateTime.UtcNow.AddHours(1);
        return new JsonWebTokenHandler().CreateToken(new SecurityTokenDescriptor
        {
            Issuer = issuer,
            Audience = audience,
            IssuedAt = exp.AddHours(-2),
            NotBefore = exp.AddHours(-2),
            Expires = exp,
            // A person logged in with Google has an email; a device's service token only a common_name.
            Claims = email is null
                ? new Dictionary<string, object> { ["common_name"] = "device.access" }
                : new Dictionary<string, object> { ["email"] = email },
            SigningCredentials = new SigningCredentials(key ?? SigningKey, SecurityAlgorithms.RsaSha256),
        });
    }

    protected override void Dispose(bool disposing)
    {
        base.Dispose(disposing);
        foreach (var f in new[] { _dbPath, _dbPath + "-wal", _dbPath + "-shm" })
            try { File.Delete(f); } catch (IOException) { /* best effort */ }
    }

    private sealed class StaticKeyProvider(SecurityKey key) : ICloudflareKeyProvider
    {
        public Task<IReadOnlyList<SecurityKey>> GetKeysAsync(bool forceRefresh, CancellationToken ct) =>
            Task.FromResult<IReadOnlyList<SecurityKey>>([key]);
    }
}

public static class HttpExtensions
{
    public static async Task<T> ReadAsync<T>(this HttpResponseMessage response)
    {
        response.EnsureSuccessStatusCode();
        return (await response.Content.ReadFromJsonAsync<T>())!;
    }
}
