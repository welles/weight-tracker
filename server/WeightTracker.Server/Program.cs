using Microsoft.AspNetCore.DataProtection;
using Microsoft.AspNetCore.HttpOverrides;
using Microsoft.EntityFrameworkCore;
using MudBlazor.Services;
using WeightTracker.Server;
using WeightTracker.Server.Ai;
using WeightTracker.Server.Api;
using WeightTracker.Server.Components;
using WeightTracker.Server.Data;
using WeightTracker.Server.Devices;
using WeightTracker.Server.Security;
using WeightTracker.Server.Services;

// Container healthcheck without curl in the runtime image: `WeightTracker.Server --healthcheck`.
if (args.Contains("--healthcheck")) return await Healthcheck.RunAsync();

var builder = WebApplication.CreateBuilder(args);

builder.Services.AddSingleton(TimeProvider.System);
// Refused requests throw, so that UseApiErrors can answer them in the API's error shape.
builder.Services.Configure<Microsoft.AspNetCore.Routing.RouteHandlerOptions>(o => o.ThrowOnBadRequest = true);
builder.Services.AddSingleton<Clock>();
builder.Services.AddDbContextFactory<AppDbContext>(o =>
    o.UseSqlite(builder.Configuration.GetConnectionString("Default") ?? "Data Source=/data/weight-tracker.db"));
builder.Services.AddSingleton<ChangeNotifier>();
builder.Services.AddSingleton<SettingsService>();
builder.Services.AddSingleton<WeightService>();
builder.Services.AddSingleton<MealService>();
// The web app is German, also for MudBlazor's own messages ("Not a valid number").
builder.Services.AddTransient<MudBlazor.MudLocalizer, WeightTracker.Server.Components.GermanMudLocalizer>();
builder.Services.Configure<AiOptions>(builder.Configuration.GetSection(AiOptions.Section));
builder.Services.AddSingleton<IMealEstimator>(sp => new ClaudeEstimator(
    sp.GetRequiredService<Microsoft.Extensions.Options.IOptions<AiOptions>>(), sp.GetRequiredService<ILogger<ClaudeEstimator>>(),
    sp.GetRequiredService<TimeProvider>()));
// Icons of the dishes, drawn in the background like the notes app's icons.
builder.Services.AddSingleton<IIconDrawer, ClaudeIconDrawer>();
builder.Services.AddSingleton<MealIconPainter>();
builder.Services.AddHostedService<MealIconService>();
builder.Services.AddSingleton<DeviceTokens>();
builder.Services.AddSingleton<AndroidApp>();
builder.Services.AddCloudflareAccess(builder.Configuration);
builder.Services.ConfigureHttpJsonOptions(o => o.SerializerOptions.NumberHandling = System.Text.Json.Serialization.JsonNumberHandling.Strict);
builder.Services.AddRazorComponents().AddInteractiveServerComponents();
builder.Services.AddMudServices(o =>
{
    o.SnackbarConfiguration.PositionClass = MudBlazor.Defaults.Classes.Position.BottomCenter;
    o.SnackbarConfiguration.SnackbarVariant = MudBlazor.Variant.Filled;
    o.SnackbarConfiguration.ShowCloseIcon = false;
    o.SnackbarConfiguration.VisibleStateDuration = 2500;
});
// Persisted keys: a container restart does not break open browser tabs (antiforgery, circuits).
builder.Services.AddDataProtection()
    .SetApplicationName("WeightTracker")
    .PersistKeysToFileSystem(new DirectoryInfo(builder.Configuration["WeightTracker:DataProtectionKeysPath"] ?? "/data/keys"));
builder.Services.Configure<ForwardedHeadersOptions>(o =>
{
    // Only reachable through cloudflared on the loopback port.
    o.ForwardedHeaders = ForwardedHeaders.XForwardedFor | ForwardedHeaders.XForwardedProto | ForwardedHeaders.XForwardedHost;
    o.KnownIPNetworks.Clear();
    o.KnownProxies.Clear();
});

var app = builder.Build();

app.ValidateCloudflareAccess();
await using (var scope = app.Services.CreateAsyncScope())
{
    await using var db = await scope.ServiceProvider.GetRequiredService<IDbContextFactory<AppDbContext>>().CreateDbContextAsync();
    await db.Database.MigrateAsync();
}

app.UseForwardedHeaders();
app.UseRequestLocalization("de-DE");
app.MapGet("/healthz", () => Results.Ok("ok"));
app.UseMiddleware<CloudflareAccessMiddleware>();
app.UseApiErrors();
// Unknown pages get the app's "not found" page; the API keeps its bare status codes.
app.UseWhen(http => !http.Request.Path.StartsWithSegments("/api"),
    web => web.UseStatusCodePagesWithReExecute("/not-found", createScopeForStatusCodePages: true));
// After the status code pages, so the re-executed "/not-found" is routed again.
app.UseRouting();
app.UseAntiforgery();
app.MapStaticAssets();
app.MapApi();
app.MapDeviceEndpoints();
app.MapRazorComponents<App>().AddInteractiveServerRenderMode();

app.Run();
return 0;

public partial class Program;
