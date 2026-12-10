using System.Collections.Concurrent;
using System.Text.Json;
using System.Threading.Channels;
using Anthropic;
using Anthropic.Models.Beta.Messages;
using Microsoft.EntityFrameworkCore;
using Microsoft.Extensions.Options;
using WeightTracker.Server.Data;
using WeightTracker.Server.Services;

namespace WeightTracker.Server.Ai;

/// <summary>Draws the icon of a dish from its title.</summary>
public interface IIconDrawer
{
    /// <summary>False without an API key: no icons are drawn.</summary>
    bool Available { get; }

    /// <summary>The model's SVG (not yet sanitised), or null if it answered nothing usable.</summary>
    /// <exception cref="Exception">The AI could not be reached or refused the configuration (not the dish's fault).</exception>
    Task<string?> DrawAsync(string title, CancellationToken ct = default);
}

/// <summary>Draws icons with Claude in the style of the notes app's icons (shopping list, tasks).</summary>
public sealed class ClaudeIconDrawer(IOptions<AiOptions> options) : IIconDrawer
{
    /// <summary>Not the estimate's effort: an icon needs some thinking, not much.</summary>
    private const string Effort = "medium";

    internal const string Prompt = """
        Du zeichnest Icons für die Gerichte eines Ernährungstagebuchs, als SVG. Du bekommst den Titel eines Gerichts.

        Stil: ein schlichtes, symbolisches Piktogramm, wie ein flaches App-Icon, keine Illustration. Es wird sehr klein
        angezeigt (etwa 24 px) und muss dort auf einen Blick erkennbar sein.
        - Ein einziges Motiv als kräftige, einfache Silhouette, mittig, füllt die Fläche gut aus.
        - Höchstens drei flache Farben, die typisch für das Motiv sind. Keine Verläufe, keine Schatten, keine
          Glanzlichter, keine Umrisslinien um Flächen.
        - Höchstens etwa sechs Formen. Keine Kleinteile: keine Etiketten, Muster, Krümel, Tropfen, Blätter oder
          Spiegelungen, außer sie sind das, woran man das Motiv erkennt. Ein Strich als eigene Form ist mindestens 4 breit.
        - Das Gericht selbst, so wie jeder es sofort erkennt: »Spaghetti Bolognese« → Nudeln mit roter Soße auf einem
          Teller, »Apfel« → Apfel, »Cappuccino« → Tasse mit Milchschaum, »Döner« → Döner. Bei einem Gericht aus vielem das,
          was es ausmacht. Kein Besteck allein, keine Person, keine Waage, keine Zahl.
        - Kein Hintergrund, keine Schrift, keine Buchstaben, kein Rahmen.

        Technisch: genau ein <svg>-Element mit xmlns="http://www.w3.org/2000/svg" und viewBox="0 0 64 64", ohne width/height.
        Erlaubt: path, circle, ellipse, rect, polygon, polyline, line, g.
        Erlaubte Attribute: viewBox, d, cx, cy, r, rx, ry, x, y, width, height, x1, y1, x2, y2, points, fill, stroke,
        stroke-width, stroke-linecap, stroke-linejoin, stroke-dasharray, stroke-dashoffset, stroke-miterlimit, fill-rule,
        clip-rule, opacity, fill-opacity, stroke-opacity, transform.
        Farben als #rrggbb, rgb()/rgba(), Farbname oder none (nicht currentColor, nicht transparent, keine url()).
        Nicht erlaubt: Verläufe, text, image, script, style, filter, foreignObject, clipPath, mask, Animationen, externe Referenzen.
        Das SVG kommt in das Feld svg der Antwort, höchstens 1500 Zeichen.
        """;

    private static readonly Dictionary<string, JsonElement> Schema = new()
    {
        ["type"] = JsonSerializer.SerializeToElement("object"),
        ["properties"] = JsonSerializer.SerializeToElement(new { svg = new { type = "string" } }),
        ["required"] = JsonSerializer.SerializeToElement(new[] { "svg" }),
        ["additionalProperties"] = JsonSerializer.SerializeToElement(false),
    };

    private readonly AiOptions _options = options.Value;

    // No retries by the SDK (it would also retry a timeout, paid again): the painter tries again on a later pass, after a pause.
    private readonly Lazy<AnthropicClient> _client = new(() =>
        new AnthropicClient { ApiKey = options.Value.ApiKey, Timeout = TimeSpan.FromSeconds(120), MaxRetries = 0 });

    public bool Available => !string.IsNullOrWhiteSpace(_options.ApiKey);

    public async Task<string?> DrawAsync(string title, CancellationToken ct = default)
    {
        var response = await _client.Value.Beta.Messages.Create(new MessageCreateParams
        {
            Model = _options.Model,
            MaxTokens = 16000,
            System = Prompt,
            OutputConfig = new BetaOutputConfig { Effort = Effort, Format = new BetaJsonOutputFormat { Schema = Schema } },
            Messages = [new BetaUserMessageParam { Content = title }],
        }, ct);
        if (response.StopReason == "refusal" || response.StopReason == "max_tokens") return null;
        var text = string.Concat(response.Content.Select(b => b.TryPickText(out var t) ? t.Text : ""));
        try
        {
            using var doc = JsonDocument.Parse(text);
            return doc.RootElement.TryGetProperty("svg", out var svg) && svg.ValueKind == JsonValueKind.String ? svg.GetString() : null;
        }
        catch (JsonException)
        {
            return null;
        }
    }
}

/// <summary>
/// Gives every dish an icon drawn by the AI from its title, like the notes app does for the shopping list and tasks.
/// Dishes with the same title (case and spaces aside) share one icon: a dish eaten again is not drawn again. An icon stays
/// until the title changes (<see cref="MealService.UpdateAsync"/> clears it) or the drawing style does (<see cref="IconSvg.Style"/>).
/// Drawing is slow and not cheap, so one at a time, the newest dishes first, at most <see cref="PerDay"/> a day; a title
/// whose drawing failed waits <see cref="RetryAfter"/> (longer each time) and is given up after <see cref="MaxAttempts"/>.
/// </summary>
public sealed class MealIconPainter(
    IDbContextFactory<AppDbContext> db, IIconDrawer drawer, ChangeNotifier changes, TimeProvider time, IOptions<AiOptions> options,
    ILogger<MealIconPainter> log)
{
    public static readonly TimeSpan RetryAfter = TimeSpan.FromHours(1);

    /// <summary>A title the model cannot draw is not paid for over and over.</summary>
    public const int MaxAttempts = 4;

    /// <summary>After the AI failed to answer (outage, rate limit, bad key): no drawing for this long, twice as long each time, at most <see cref="MaxPause"/>.</summary>
    public static readonly TimeSpan OutagePause = TimeSpan.FromMinutes(10);

    public static readonly TimeSpan MaxPause = TimeSpan.FromHours(6);

    /// <summary>Drawings (also failed ones) per UTC day: a bug must never burn money.</summary>
    public int PerDay { get; } = Math.Max(0, options.Value.IconsPerDay);

    /// <summary>Failed drawings in a row per title (<see cref="Key"/>).</summary>
    private readonly ConcurrentDictionary<string, (int Count, DateTimeOffset At)> _failed = new();
    private readonly SemaphoreSlim _running = new(1, 1);
    private DateOnly _day;
    private int _drawnToday;

    /// <summary>The title being drawn right now (<see cref="Key"/>), else null.</summary>
    private volatile string? _drawing;

    /// <summary>No drawing before this time (after the AI failed to answer); the pause that follows the next failure.</summary>
    private DateTimeOffset _pausedUntil;
    private TimeSpan _nextPause = OutagePause;

    /// <summary>
    /// Whether a dish with this title and no icon gets one soon (the clients show a placeholder that breathes): there is
    /// AI and it answers (no pause after an outage), today's drawings are not used up, and the title is neither waiting
    /// after a failed drawing nor given up.
    /// </summary>
    public bool WillDraw(string title)
    {
        if (!drawer.Available || PerDay == 0) return false;
        var key = Key(title);
        if (_drawing == key) return true;
        if (time.GetUtcNow() < _pausedUntil) return false;
        var drawn = _day == DateOnly.FromDateTime(time.GetUtcNow().UtcDateTime) ? _drawnToday : 0;
        return drawn < PerDay && !Waiting(key, time.GetUtcNow());
    }

    /// <summary>What makes two titles the same dish for its icon: case and spaces do not count.</summary>
    public static string Key(string title) => string.Join(' ', title.Split((char[]?)null, StringSplitOptions.RemoveEmptyEntries)).ToLowerInvariant();

    /// <summary>One pass: shares known icons, then draws what is missing, one after the other. Returns how many dishes got an icon.</summary>
    public async Task<int> RunAsync(CancellationToken ct = default)
    {
        await _running.WaitAsync(ct);
        try
        {
            var stored = await ShareAsync(ct);
            var tried = new HashSet<string>();
            // Asked anew after each drawing (each may take a minute): a dish added meanwhile goes first.
            while ((await MissingAsync(ct)).FirstOrDefault(m => !tried.Contains(m.Key)) is { Key: not null } next)
            {
                tried.Add(next.Key);
                if (!drawer.Available || time.GetUtcNow() < _pausedUntil || !TryStartDrawing()) break;
                string? icon;
                _drawing = next.Key;
                try
                {
                    icon = Clean(await drawer.DrawAsync(next.Title, ct), next.Title);
                }
                catch (Exception e) when (!ct.IsCancellationRequested)
                {
                    // Outage, rate limit, bad key: not the dish's fault, but no drawing for a while (each try may be paid).
                    // A timeout may well be the dish's (the model got lost in it): it also counts as a failed drawing.
                    Pause(e);
                    if (IsTimeout(e)) Failed(next.Key);
                    changes.Notify(); // the placeholders stop breathing
                    break;
                }
                finally
                {
                    _drawing = null;
                }
                _nextPause = OutagePause; // it answered
                if (icon is null)
                {
                    Failed(next.Key);
                    changes.Notify(); // its placeholder stops breathing
                }
                else
                {
                    _failed.TryRemove(next.Key, out _);
                    stored += await StoreAsync(next.Key, icon, ct);
                }
                stored += await ShareAsync(ct); // a dish with the same title entered meanwhile
            }
            return stored;
        }
        finally
        {
            _running.Release();
        }
    }

    private string? Clean(string? svg, string title)
    {
        var icon = IconSvg.Sanitize(svg) is { } clean ? IconSvg.Mark(clean) : null;
        if (icon is not null && System.Text.Encoding.UTF8.GetByteCount(icon) > IconSvg.MaxBytes) icon = null;
        if (icon is null) log.LogWarning("AI icon for {Title} was not a usable SVG", title);
        else log.LogInformation("AI drew an icon for {Title} ({Size} bytes)", title, System.Text.Encoding.UTF8.GetByteCount(icon));
        return icon;
    }

    private sealed record Row(int Id, string Title, bool Current);

    private async Task<List<Row>> RowsAsync(AppDbContext ctx, CancellationToken ct) =>
        await ctx.Meals.AsNoTracking()
            .Select(m => new Row(m.Id, m.Title, m.Icon != null && m.Icon.Contains(IconSvg.StyleMark)))
            .ToListAsync(ct);

    /// <summary>Titles without an icon in today's style anywhere, newest dish first; not those waiting after a failure.</summary>
    private async Task<List<(string Key, string Title)>> MissingAsync(CancellationToken ct)
    {
        await using var ctx = await db.CreateDbContextAsync(ct);
        var now = time.GetUtcNow();
        return (await RowsAsync(ctx, ct))
            .GroupBy(r => Key(r.Title))
            .Where(g => !g.Any(r => r.Current) && !Waiting(g.Key, now))
            .OrderByDescending(g => g.Max(r => r.Id))
            .Select(g => (g.Key, g.MaxBy(r => r.Id)!.Title))
            .ToList();
    }

    /// <summary>Gives dishes without an icon the one of a dish with the same title. Returns how many got one.</summary>
    private async Task<int> ShareAsync(CancellationToken ct)
    {
        await using var ctx = await db.CreateDbContextAsync(ct);
        var rows = await RowsAsync(ctx, ct);
        var count = 0;
        foreach (var group in rows.GroupBy(r => Key(r.Title)).Where(g => g.Any(r => r.Current) && g.Any(r => !r.Current)))
        {
            var from = group.First(r => r.Current).Id;
            var icon = await ctx.Meals.Where(m => m.Id == from).Select(m => m.Icon).SingleOrDefaultAsync(ct);
            if (IconSvg.IsCurrent(icon)) count += await SetAsync(ctx, group.Where(r => !r.Current), icon!, ct);
        }
        if (count > 0) changes.Notify();
        return count;
    }

    /// <summary>Stores a drawn icon (it is paid for) on every dish of the title that has none in today's style.</summary>
    private async Task<int> StoreAsync(string key, string icon, CancellationToken ct)
    {
        await using var ctx = await db.CreateDbContextAsync(ct);
        var count = await SetAsync(ctx, (await RowsAsync(ctx, ct)).Where(r => !r.Current && Key(r.Title) == key), icon, ct);
        if (count > 0) changes.Notify();
        return count;
    }

    /// <summary>Only on the dishes as read: one renamed meanwhile keeps none (its new title is drawn).</summary>
    private static async Task<int> SetAsync(AppDbContext ctx, IEnumerable<Row> rows, string icon, CancellationToken ct)
    {
        var count = 0;
        foreach (var byTitle in rows.GroupBy(r => r.Title))
        {
            var ids = byTitle.Select(r => r.Id).ToList();
            count += await ctx.Meals.Where(m => ids.Contains(m.Id) && m.Title == byTitle.Key)
                .ExecuteUpdateAsync(s => s.SetProperty(m => m.Icon, icon), ct);
        }
        return count;
    }

    private void Pause(Exception e)
    {
        _pausedUntil = time.GetUtcNow() + _nextPause;
        log.LogWarning(e, "Drawing a dish icon failed; no drawing for {Pause}", _nextPause);
        _nextPause = TimeSpan.FromTicks(Math.Min(_nextPause.Ticks * 2, MaxPause.Ticks));
    }

    private static bool IsTimeout(Exception e) =>
        e is OperationCanceledException or TimeoutException || e.InnerException is TimeoutException or OperationCanceledException;

    /// <summary>After a failed drawing: <see cref="RetryAfter"/>, then twice as long each time, and after <see cref="MaxAttempts"/> no more.</summary>
    private bool Waiting(string key, DateTimeOffset now) =>
        _failed.TryGetValue(key, out var f) && (f.Count >= MaxAttempts || now - f.At < RetryAfter * Math.Pow(2, f.Count - 1));

    private void Failed(string key)
    {
        var count = _failed.TryGetValue(key, out var f) ? f.Count + 1 : 1;
        _failed[key] = (count, time.GetUtcNow());
        if (count == MaxAttempts) log.LogWarning("Giving up on an icon for a dish after {Count} failed drawings", count);
    }

    private bool TryStartDrawing()
    {
        var today = DateOnly.FromDateTime(time.GetUtcNow().UtcDateTime);
        if (today != _day) (_day, _drawnToday) = (today, 0);
        if (_drawnToday >= PerDay)
        {
            if (_drawnToday == PerDay) log.LogWarning("{Count} dish icons drawn today, no more until tomorrow (WeightTracker:Ai:IconsPerDay)", PerDay);
            _drawnToday = PerDay + 1; // warn once
            return false;
        }
        _drawnToday++;
        return true;
    }
}

/// <summary>Runs the painter shortly after dishes change and every few minutes (picks up earlier failures).</summary>
public sealed class MealIconService(MealIconPainter painter, IIconDrawer drawer, ChangeNotifier changes, TimeProvider time, ILogger<MealIconService> log)
    : BackgroundService
{
    protected override async Task ExecuteAsync(CancellationToken ct)
    {
        if (!drawer.Available) return; // no icons
        var wake = Channel.CreateBounded<bool>(new BoundedChannelOptions(1) { FullMode = BoundedChannelFullMode.DropWrite });
        void OnChanged() => wake.Writer.TryWrite(true);
        changes.Changed += OnChanged;
        try
        {
            await Task.Delay(TimeSpan.FromSeconds(30), time, ct); // not during short host runs
            wake.Writer.TryWrite(true);
            while (!ct.IsCancellationRequested)
            {
                using (var timeout = CancellationTokenSource.CreateLinkedTokenSource(ct))
                {
                    timeout.CancelAfter(TimeSpan.FromMinutes(10));
                    try { await wake.Reader.ReadAsync(timeout.Token); }
                    catch (OperationCanceledException) when (!ct.IsCancellationRequested) { }
                }
                try
                {
                    await Task.Delay(TimeSpan.FromSeconds(2), time, ct); // collect a burst of changes
                    wake.Reader.TryRead(out _);
                    await painter.RunAsync(ct); // its own changes wake it once more; that pass finds nothing to do
                }
                catch (Exception ex) when (!ct.IsCancellationRequested)
                {
                    log.LogError(ex, "Drawing dish icons failed");
                }
            }
        }
        finally
        {
            changes.Changed -= OnChanged;
        }
    }
}
