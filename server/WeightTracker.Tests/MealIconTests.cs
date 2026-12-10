using System.Net.Http.Json;
using Microsoft.Extensions.DependencyInjection;
using Microsoft.Extensions.DependencyInjection.Extensions;
using WeightTracker.Server.Ai;
using WeightTracker.Server.Services;

namespace WeightTracker.Tests;

public sealed class MealIconTests : IAsyncLifetime
{
    private const string Svg = """<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 64 64"><circle cx="32" cy="32" r="20" fill="#d33"/></svg>""";

    private static readonly DateOnly Today = TestServer.Today;
    private readonly FakeDrawer _drawer = new();
    private TestServer _server = null!;
    private HttpClient _http = null!;

    public ValueTask InitializeAsync() => StartAsync();

    private ValueTask StartAsync(IReadOnlyDictionary<string, string>? settings = null)
    {
        _server = new TestServer(services: s =>
        {
            s.Replace(ServiceDescriptor.Singleton<IIconDrawer>(_drawer));
            // The passes are run by the tests; the background service would race them once the clock is advanced.
            foreach (var d in s.Where(d => d.ImplementationType == typeof(MealIconService)).ToList()) s.Remove(d);
        }, settings: settings);
        _http = _server.CreateClient();
        return ValueTask.CompletedTask;
    }

    public async ValueTask DisposeAsync() => await _server.DisposeAsync();

    private MealIconPainter Painter => _server.Get<MealIconPainter>();

    private async Task<MealDto> AddAsync(string title, DateOnly? date = null) =>
        await (await _http.PostAsJsonAsync("/api/v1/meals", new MealInput(date ?? Today, title, 300))).ReadAsync<MealDto>();

    private async Task<MealDto> GetAsync(int id) => await (await _http.GetAsync($"/api/v1/meals/{id}")).ReadAsync<MealDto>();

    [Fact]
    public async Task A_new_dish_gets_a_sanitised_icon_and_shows_it_in_its_day()
    {
        var meal = await AddAsync("Spaghetti Bolognese");
        Assert.Null(meal.Icon);

        Assert.Equal(1, await Painter.RunAsync());

        Assert.Equal(["Spaghetti Bolognese"], _drawer.Titles);
        var icon = (await GetAsync(meal.Id)).Icon;
        Assert.True(IconSvg.IsCurrent(icon));
        Assert.Equal(IconSvg.Mark(IconSvg.Sanitize(Svg)!), icon);
        var day = await (await _http.GetAsync("/api/v1/days/2026-06-15")).ReadAsync<DayDto>();
        Assert.Equal(icon, day.Meals.Single().Icon);
        Assert.Equal(0, await Painter.RunAsync()); // nothing left to draw
        Assert.Single(_drawer.Titles);
    }

    [Fact]
    public async Task Dishes_with_the_same_title_share_one_drawing()
    {
        var a = await AddAsync("Müsli");
        var b = await AddAsync("  müsli ", Today.AddDays(-1));
        Assert.Equal(2, await Painter.RunAsync());
        Assert.Single(_drawer.Titles);
        Assert.Equal((await GetAsync(a.Id)).Icon, (await GetAsync(b.Id)).Icon);

        // Eaten again: the icon right away, nothing drawn.
        var again = await AddAsync("Müsli", Today.AddDays(-2));
        Assert.True(IconSvg.IsCurrent(again.Icon));
        // Differs in case only: shared on the next pass, still nothing drawn.
        var upper = await AddAsync("MÜSLI", Today.AddDays(-3));
        Assert.Null(upper.Icon);
        Assert.Equal(1, await Painter.RunAsync());
        Assert.Single(_drawer.Titles);
        Assert.NotNull((await GetAsync(upper.Id)).Icon);
    }

    [Fact]
    public async Task A_new_title_gets_a_new_icon_a_corrected_spelling_keeps_it()
    {
        var meal = await AddAsync("Apfel");
        await Painter.RunAsync();
        var icon = (await GetAsync(meal.Id)).Icon;

        await _http.PutAsJsonAsync($"/api/v1/meals/{meal.Id}", new MealInput(Today, "apfel ", 90));
        Assert.Equal(icon, (await GetAsync(meal.Id)).Icon);

        await _http.PutAsJsonAsync($"/api/v1/meals/{meal.Id}", new MealInput(Today, "Birne", 90));
        Assert.Null((await GetAsync(meal.Id)).Icon);
        await Painter.RunAsync();
        Assert.Equal(["Apfel", "Birne"], _drawer.Titles);
        Assert.NotNull((await GetAsync(meal.Id)).Icon);
    }

    [Fact]
    public async Task An_unusable_drawing_is_retried_later_and_given_up_after_a_few_tries()
    {
        _drawer.Answer = """<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 64 64"><script>alert(1)</script></svg>""";
        var meal = await AddAsync("Pizza");

        for (var i = 0; i < MealIconPainter.MaxAttempts; i++)
        {
            Assert.Equal(0, await Painter.RunAsync());
            Assert.Equal(0, await Painter.RunAsync()); // waits
            _server.Time.Advance(MealIconPainter.RetryAfter * Math.Pow(2, i));
        }
        Assert.Equal(MealIconPainter.MaxAttempts, _drawer.Titles.Count);
        _drawer.Answer = Svg;
        Assert.Equal(0, await Painter.RunAsync()); // given up
        Assert.Null((await GetAsync(meal.Id)).Icon);
        Assert.False((await GetAsync(meal.Id)).IconPending);

        // Renamed: a new title, tried afresh.
        await _http.PutAsJsonAsync($"/api/v1/meals/{meal.Id}", new MealInput(Today, "Pizza Margherita", 800));
        Assert.Equal(1, await Painter.RunAsync());
    }

    [Fact]
    public async Task A_title_given_up_on_is_tried_again_after_a_week()
    {
        _drawer.Answer = "not svg";
        var meal = await AddAsync("Pizza");
        for (var i = 0; i < MealIconPainter.MaxAttempts; i++)
        {
            await Painter.RunAsync();
            _server.Time.Advance(MealIconPainter.RetryAfter * Math.Pow(2, i));
        }
        _drawer.Answer = Svg;
        Assert.Equal(0, await Painter.RunAsync());
        _server.Time.Advance(MealIconPainter.GiveUpFor);
        Assert.True((await GetAsync(meal.Id)).IconPending);
        Assert.Equal(1, await Painter.RunAsync());
    }

    [Theory]
    [InlineData(true)]
    [InlineData(false)]
    public void A_timeout_deep_in_the_chain_is_the_dishs_fault_an_outage_is_not(bool timeout)
    {
        Exception e = timeout
            ? new HttpRequestException("send", new IOException("read", new TimeoutException()))
            : new HttpRequestException("down", new IOException("reset"));
        Assert.Equal(timeout, MealIconPainter.DishsFault(e));
    }

    [Fact]
    public async Task An_outage_pauses_the_drawing_ever_longer_but_is_not_the_dishs_fault()
    {
        _drawer.Throw = new HttpRequestException("down");
        var meal = await AddAsync("Döner");
        var notified = 0;
        _server.Get<ChangeNotifier>().Changed += () => notified++;

        Assert.Equal(0, await Painter.RunAsync());
        Assert.Equal(1, notified); // the placeholder stops breathing
        Assert.False((await GetAsync(meal.Id)).IconPending);
        Assert.Equal(0, await Painter.RunAsync()); // paused: not asked again
        Assert.Equal(1, _drawer.Calls);
        _server.Time.Advance(MealIconPainter.OutagePause);
        Assert.Equal(0, await Painter.RunAsync());
        Assert.Equal(2, _drawer.Calls);
        _server.Time.Advance(MealIconPainter.OutagePause); // the second pause is twice as long
        Assert.Equal(0, await Painter.RunAsync());
        Assert.Equal(2, _drawer.Calls);

        _server.Time.Advance(MealIconPainter.OutagePause);
        _drawer.Throw = null;
        Assert.True((await GetAsync(meal.Id)).IconPending);
        Assert.Equal(1, await Painter.RunAsync()); // not counted against the dish
        Assert.NotNull((await GetAsync(meal.Id)).Icon);
    }

    [Fact]
    public async Task A_timeout_also_counts_against_the_dish()
    {
        _drawer.Throw = new TaskCanceledException("timeout", new TimeoutException());
        var meal = await AddAsync("Riesenbuffet");
        await Painter.RunAsync();
        _server.Time.Advance(MealIconPainter.OutagePause);
        _drawer.Throw = null;
        Assert.Equal(0, await Painter.RunAsync()); // the dish waits after its failed drawing
        Assert.False((await GetAsync(meal.Id)).IconPending);
        _server.Time.Advance(MealIconPainter.RetryAfter);
        Assert.Equal(1, await Painter.RunAsync());
    }

    [Fact]
    public async Task An_unusable_drawing_stops_the_placeholder_on_open_pages()
    {
        _drawer.Answer = "not svg";
        var meal = await AddAsync("Pizza");
        var notified = 0;
        _server.Get<ChangeNotifier>().Changed += () => notified++;
        await Painter.RunAsync();
        Assert.Equal(1, notified);
        Assert.False((await GetAsync(meal.Id)).IconPending);
    }

    [Fact]
    public async Task A_dish_renamed_while_its_icon_is_drawn_gets_none_of_the_old_title()
    {
        var meal = await AddAsync("Apfel");
        _drawer.During = () => _http.PutAsJsonAsync($"/api/v1/meals/{meal.Id}", new MealInput(Today, "Birne", 90)).GetAwaiter().GetResult();
        await Painter.RunAsync();
        _drawer.During = null;
        Assert.Equal(["Apfel", "Birne"], _drawer.Titles); // the new title drawn in the same pass
        var renamed = await GetAsync(meal.Id);
        Assert.Equal("Birne", renamed.Title);
        Assert.NotNull(renamed.Icon);
    }

    [Fact]
    public async Task At_most_the_configured_icons_a_day_newest_dish_first()
    {
        await _server.DisposeAsync();
        await StartAsync(new Dictionary<string, string> { ["WeightTracker:Ai:IconsPerDay"] = "2" });
        await AddAsync("Eins", Today.AddDays(-1));
        await AddAsync("Zwei");
        await AddAsync("Drei", Today.AddDays(-5));

        Assert.Equal(2, await Painter.RunAsync());
        Assert.Equal(["Drei", "Zwei"], _drawer.Titles);
        _server.Time.Advance(TimeSpan.FromDays(1));
        Assert.Equal(1, await Painter.RunAsync());
        Assert.Equal("Eins", _drawer.Titles[^1]);
    }

    [Fact]
    public async Task A_dish_waits_for_its_icon_only_while_the_AI_will_draw_it()
    {
        await _server.DisposeAsync();
        await StartAsync(new Dictionary<string, string> { ["WeightTracker:Ai:IconsPerDay"] = "1" });
        var soup = await AddAsync("Suppe");
        Assert.True(soup.IconPending);
        Assert.True((await GetAsync(soup.Id)).IconPending);

        await Painter.RunAsync();
        var drawn = await GetAsync(soup.Id);
        Assert.NotNull(drawn.Icon);
        Assert.False(drawn.IconPending);

        // Today's drawing is used up: drawn tomorrow, no placeholder until then.
        var bread = await AddAsync("Brot");
        Assert.False(bread.IconPending);
        _server.Time.Advance(TimeSpan.FromDays(1));
        Assert.True((await GetAsync(bread.Id)).IconPending);

        // A failed drawing waits, and is given up after a few: no placeholder while waiting.
        _drawer.Answer = "not svg";
        await Painter.RunAsync();
        Assert.False((await GetAsync(bread.Id)).IconPending);
    }

    [Fact]
    public async Task Without_AI_no_dish_waits_for_an_icon()
    {
        await using var server = new TestServer();
        var http = server.CreateClient();
        var meal = await (await http.PostAsJsonAsync("/api/v1/meals", new MealInput(Today, "Suppe", 200))).ReadAsync<MealDto>();
        Assert.Null(meal.Icon);
        Assert.False(meal.IconPending);
    }

    [Theory]
    [InlineData("""<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 64 64"><circle r="3" onclick="alert(1)"/></svg>""")]
    [InlineData("""<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 64 64"><image href="https://example.com/x.png"/></svg>""")]
    [InlineData("""<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 64 64"><text>Hi</text></svg>""")]
    [InlineData("""<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 24 24"><circle r="3"/></svg>""")]
    [InlineData("not svg")]
    public void Only_plain_shapes_on_the_64_canvas_are_icons(string svg) => Assert.Null(IconSvg.Sanitize(svg));

    private sealed class FakeDrawer : IIconDrawer
    {
        public List<string> Titles { get; } = [];
        public string? Answer { get; set; } = Svg;
        public Exception? Throw { get; set; }
        public int Calls { get; private set; }
        public Action? During { get; set; }

        public bool Available => true;

        public Task<string?> DrawAsync(string title, CancellationToken ct = default)
        {
            Calls++;
            During?.Invoke();
            if (Throw is { } e) throw e;
            Titles.Add(title);
            return Task.FromResult(Answer);
        }
    }
}
