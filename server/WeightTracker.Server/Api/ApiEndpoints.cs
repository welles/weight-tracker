using WeightTracker.Server.Services;

namespace WeightTracker.Server.Api;

/// <summary>Server version and the Android app it brings along.</summary>
public sealed record MetaDto(string Version, string? Commit, AndroidAppInfo? App);

public sealed record ErrorDto(string Error);

/// <summary>
/// The JSON API of the Android app under <c>/api/v1</c>, behind Cloudflare Access like the web app. Dates are
/// <c>yyyy-MM-dd</c> in the user's local calendar; the client decides what "today" is.
/// </summary>
public static class ApiEndpoints
{
    public static RouteGroupBuilder MapApi(this IEndpointRouteBuilder app)
    {
        var api = app.MapGroup("/api/v1").AddEndpointFilter(async (ctx, next) =>
        {
            ctx.HttpContext.Response.Headers.CacheControl = "no-store";
            try
            {
                return await next(ctx);
            }
            catch (ValidationException e)
            {
                return Results.BadRequest(new ErrorDto(e.Message));
            }
        });

        api.MapGet("/meta", (AndroidApp android) => new MetaDto(AppVersion.Label, AppVersion.Commit, android.Get()));

        // The APK for the first install (linked in the web app) and the app's self-update. Never cached on the way:
        // Cloudflare caches *.apk by default, and a stale APK under a fresh version fails the checksum on every try.
        api.MapGet("/app/" + AndroidApp.ApkName, (AndroidApp android) =>
            android.Get() is null
                ? Results.NotFound()
                : Results.File(android.ApkPath, "application/vnd.android.package-archive", AndroidApp.ApkName, enableRangeProcessing: true));

        api.MapGet("/settings", (SettingsService settings, CancellationToken ct) => settings.GetAsync(ct));
        api.MapPut("/settings", (SettingsDto body, SettingsService settings, CancellationToken ct) => settings.UpdateAsync(body, ct));

        return api;
    }
}
