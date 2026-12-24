using WeightTracker.Server.Ai;
using WeightTracker.Server.Services;

namespace WeightTracker.Server.Api;

/// <summary>Server version and the Android app it brings along.</summary>
/// <param name="Ai">The AI estimate is set up; otherwise dishes are only entered by hand.</param>
public sealed record MetaDto(string Version, string? Commit, AndroidAppInfo? App, bool Ai);

public sealed record ErrorDto(string Error);

public sealed record WeightBody(int Kg);

/// <summary>A day in a query string, strictly <c>yyyy-MM-dd</c>: "08.12.2026" must not be read as August 12th.</summary>
public readonly record struct ApiDate(DateOnly Value)
{
    public static bool TryParse(string? s, out ApiDate date)
    {
        var ok = DateOnly.TryParseExact(s, "yyyy-MM-dd", System.Globalization.CultureInfo.InvariantCulture,
            System.Globalization.DateTimeStyles.None, out var d);
        date = new ApiDate(d);
        return ok;
    }
}

/// <summary>
/// The JSON API of the Android app under <c>/api/v1</c>, behind Cloudflare Access like the web app. Dates are
/// <c>yyyy-MM-dd</c> in the user's local calendar; the client decides what "today" is.
/// </summary>
public static class ApiEndpoints
{
    /// <summary>Days in a route are exactly yyyy-MM-dd; anything else is not found.</summary>
    private const string DatePattern = @"^[0-9]{{4}}-[0-9]{{2}}-[0-9]{{2}}\z";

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
            catch (EstimateException e)
            {
                return Results.Json(new ErrorDto(e.Message), statusCode: e.StatusCode);
            }
        });

        api.MapGet("/meta", (AndroidApp android, IMealEstimator ai) => new MetaDto(AppVersion.Label, AppVersion.Commit, android.Get(), ai.Available));

        // The APK for the first install (linked in the web app) and the app's self-update. Never cached on the way:
        // Cloudflare caches *.apk by default, and a stale APK under a fresh version fails the checksum on every try.
        api.MapGet("/app/" + AndroidApp.ApkName, (AndroidApp android) =>
            android.Get() is null
                ? Results.NotFound()
                : Results.File(android.ApkPath, "application/vnd.android.package-archive", AndroidApp.ApkName, enableRangeProcessing: true));

        api.MapGet("/settings", (SettingsService settings, CancellationToken ct) => settings.GetAsync(ct));
        api.MapPut("/settings", (SettingsDto body, SettingsService settings, CancellationToken ct) => settings.UpdateAsync(body, ct));

        api.MapGet("/weights", (ApiDate from, ApiDate to, WeightService weights, CancellationToken ct) => weights.ListAsync(from.Value, to.Value, ct));
        api.MapPut("/weights/{date:regex(" + DatePattern + ")}", (DateOnly date, WeightBody body, WeightService weights, CancellationToken ct) =>
            weights.SetAsync(date, body.Kg, ct));
        api.MapDelete("/weights/{date:regex(" + DatePattern + ")}", async (DateOnly date, WeightService weights, CancellationToken ct) =>
            await weights.DeleteAsync(date, ct) ? Results.NoContent() : Results.NotFound());
        // days: 30, 90, 365 … or 0 for everything; to: the client's today.
        api.MapGet("/weights/stats", async (int days, ApiDate? to, WeightService weights, SettingsService settings, CancellationToken ct) =>
            await weights.StatsAsync(days, to?.Value, (await settings.GetAsync(ct)).TargetWeightKg, ct));

        // The AI's proposal for a dish; nothing is saved until the client posts the accepted dish to /meals.
        api.MapPost("/estimate", (EstimateRequest body, IMealEstimator ai, CancellationToken ct) => ai.EstimateAsync(body, ct));
        api.MapGet("/days/{date:regex(" + DatePattern + ")}", (DateOnly date, MealService meals, CancellationToken ct) => meals.DayAsync(date, ct));
        api.MapPost("/meals", async (MealInput body, MealService meals, CancellationToken ct) =>
        {
            var meal = await meals.AddAsync(body, ct);
            return Results.Created($"/api/v1/meals/{meal.Id}", meal);
        });
        // The dishes of an AI proposal: all saved or none, so that a retry after an error does not enter some twice.
        api.MapPost("/meals/batch", (List<MealInput> body, MealService meals, CancellationToken ct) => meals.AddRangeAsync(body, ct));
        api.MapGet("/meals/{id:int}", async (int id, MealService meals, CancellationToken ct) =>
            await meals.GetAsync(id, ct) is { } meal ? Results.Ok(meal) : Results.NotFound());
        api.MapPut("/meals/{id:int}", async (int id, MealInput body, MealService meals, CancellationToken ct) =>
            await meals.UpdateAsync(id, body, ct) is { } meal ? Results.Ok(meal) : Results.NotFound());
        api.MapDelete("/meals/{id:int}", async (int id, MealService meals, CancellationToken ct) =>
            await meals.DeleteAsync(id, ct) ? Results.NoContent() : Results.NotFound());
        api.MapGet("/calendar/{year:int}/{month:int}", (int year, int month, MealService meals, CancellationToken ct) =>
            meals.MonthAsync(year, month, ct));
        // The last `count` calendar weeks up to the one of `to` (the client's today). No longer shown anywhere: kept for
        // installed apps from before that, whose weight screen fails without it.
        api.MapGet("/weeks", (int count, ApiDate? to, MealService meals, CancellationToken ct) => meals.WeeksAsync(count, to?.Value, ct));

        return api;
    }

    /// <summary>
    /// Requests the framework refuses before an endpoint runs (unreadable JSON, a missing body, a malformed parameter)
    /// get the API's error shape too, so the app can show every 400 the same way.
    /// </summary>
    public static IApplicationBuilder UseApiErrors(this IApplicationBuilder app) =>
        app.UseWhen(http => http.Request.Path.StartsWithSegments("/api"), api => api.Use(async (http, next) =>
        {
            try
            {
                await next(http);
                // A wrong content type is refused without a body.
                if (http.Response.StatusCode == StatusCodes.Status415UnsupportedMediaType && !http.Response.HasStarted)
                    await http.Response.WriteAsJsonAsync(new ErrorDto("Ungültige Anfrage."));
            }
            catch (BadHttpRequestException e) when (!http.Response.HasStarted)
            {
                http.Response.Clear();
                http.Response.StatusCode = e.StatusCode;
                http.Response.Headers.CacheControl = "no-store";
                await http.Response.WriteAsJsonAsync(new ErrorDto("Ungültige Anfrage."));
            }
        }));
}
