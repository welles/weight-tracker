using System.Text.Json;
using WeightTracker.Server.Security;
using QRCoder;

namespace WeightTracker.Server.Devices;

/// <summary>
/// The Cloudflare Access service token of each device, from <c>WeightTracker:Devices:&lt;name&gt;:ClientId/ClientSecret</c>
/// (env <c>WeightTracker__Devices__phone__ClientId</c> …). The tokens themselves are managed in Cloudflare; the server only
/// hands them to the owner as the apps' setup JSON / QR code.
/// </summary>
public sealed class DeviceTokens(IConfiguration config)
{
    public sealed record Token(string ClientId, string ClientSecret);

    public IReadOnlyList<string> Names =>
        config.GetSection("WeightTracker:Devices").GetChildren()
            .Where(d => Get(d.Key) is not null)
            .Select(d => d.Key)
            .Order(StringComparer.OrdinalIgnoreCase)
            .ToList();

    public Token? Get(string name)
    {
        var section = config.GetSection("WeightTracker:Devices").GetChildren()
            .FirstOrDefault(d => string.Equals(d.Key, name, StringComparison.OrdinalIgnoreCase));
        return section?["ClientId"] is { Length: > 0 } id && section["ClientSecret"] is { Length: > 0 } secret
            ? new Token(id, secret)
            : null;
    }

    /// <summary>What the apps read from the QR code or the clipboard (ServerConfig.parseSetupJson).</summary>
    public static string SetupJson(string url, Token token) =>
        JsonSerializer.Serialize(new { url, clientId = token.ClientId, clientSecret = token.ClientSecret });

    public static string QrSvg(string text)
    {
        using var data = QRCodeGenerator.GenerateQrCode(text, QRCodeGenerator.ECCLevel.M);
        return new SvgQRCode(data).GetGraphic(8, "#000000", "#ffffff", drawQuietZones: true, sizingMode: SvgQRCode.SizingMode.ViewBoxAttribute);
    }
}

public static class DeviceEndpoints
{
    /// <summary>Not part of the API: only the owner in the browser gets a device's credentials, never another device.</summary>
    public static void MapDeviceEndpoints(this IEndpointRouteBuilder app)
    {
        app.MapGet("/devices/{name}/setup.json", (string name, HttpContext http, DeviceTokens devices, IConfiguration config) =>
            Setup(name, http, devices, config) is { } json ? Results.Text(json, "application/json") : Results.NotFound())
            .ExcludeFromDescription();
        app.MapGet("/devices/{name}/qr.svg", (string name, HttpContext http, DeviceTokens devices, IConfiguration config) =>
            Setup(name, http, devices, config) is { } json ? Results.Text(DeviceTokens.QrSvg(json), "image/svg+xml") : Results.NotFound())
            .ExcludeFromDescription();
    }

    /// <summary>
    /// The address the phone sends its token to: <c>WeightTracker:PublicUrl</c> (https://weight.welles.app), not the
    /// request's forwarded host and scheme, which a tunnel setting or a header could change. Unset only locally.
    /// </summary>
    public const string PublicUrlKey = "WeightTracker:PublicUrl";

    private static string? Setup(string name, HttpContext http, DeviceTokens devices, IConfiguration config)
    {
        http.Response.Headers.CacheControl = "no-store";
        http.Response.Headers["Cross-Origin-Resource-Policy"] = "same-origin";
        http.Response.Headers.ContentSecurityPolicy = "frame-ancestors 'none'";
        http.Response.Headers.XContentTypeOptions = "nosniff";
        if (!http.IsPerson() || devices.Get(name) is not { } token) return null;
        var url = config[PublicUrlKey] is { Length: > 0 } configured ? configured.TrimEnd('/') : $"{http.Request.Scheme}://{http.Request.Host}";
        return DeviceTokens.SetupJson(url, token);
    }
}
