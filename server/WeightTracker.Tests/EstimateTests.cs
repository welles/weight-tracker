using System.Net;
using System.Net.Http.Json;
using Microsoft.Extensions.DependencyInjection;
using Microsoft.Extensions.DependencyInjection.Extensions;
using WeightTracker.Server.Ai;
using WeightTracker.Server.Api;

namespace WeightTracker.Tests;

public sealed class EstimateTests : IAsyncLifetime
{
    private static readonly string Jpeg = Convert.ToBase64String([0xFF, 0xD8, 0xFF, 0xE0, 1, 2, 3]);
    private static readonly string Png = Convert.ToBase64String([0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0]);

    private readonly FakeEstimator _ai = new();
    private readonly TestServer _server;
    private HttpClient _http = null!;

    public EstimateTests() =>
        _server = new TestServer(services: s => s.Replace(ServiceDescriptor.Singleton<IMealEstimator>(_ai)));

    public ValueTask InitializeAsync()
    {
        _http = _server.CreateClient();
        return ValueTask.CompletedTask;
    }

    public async ValueTask DisposeAsync() => await _server.DisposeAsync();

    private sealed class FakeEstimator : IMealEstimator
    {
        public List<EstimateRequest> Requests { get; } = [];
        public Exception? Fail { get; set; }
        public bool Available => true;

        public Task<EstimateDto> EstimateAsync(EstimateRequest request, CancellationToken ct = default)
        {
            EstimateValidation.Validate(request);
            Requests.Add(request);
            return Fail is { } e ? Task.FromException<EstimateDto>(e)
                : Task.FromResult(new EstimateDto(["Wie groß war die Portion?"],
                    [new("Pizza Margherita", 850, 2, "Viel Weißmehl.", "Eine ganze Pizza"), new("Cola", 210, 1, "Zucker.", "0,5 l", 0.5, "l")]));
        }
    }

    private static EstimateItemDto Item(string title = "P", double quantity = 1, string? unit = null) => new(title, 100, 3, "", "", quantity, unit);

    [Fact]
    public async Task An_estimate_is_returned_without_saving_anything()
    {
        var response = await _http.PostAsJsonAsync("/api/v1/estimate", new EstimateRequest("Pizza", [new EstimateImage(Jpeg), new EstimateImage(Png)]));
        var estimate = await response.ReadAsync<EstimateDto>();
        Assert.Equal(["Pizza Margherita", "Cola"], estimate.Items.Select(i => i.Title));
        Assert.Equal((0.5, "l"), (estimate.Items[1].Quantity, estimate.Items[1].Unit));
        Assert.Equal(["Wie groß war die Portion?"], estimate.Questions);
        Assert.Equal(2, _ai.Requests.Single().Images!.Count);
        var day = await (await _http.GetAsync($"/api/v1/days/{TestServer.Today:yyyy-MM-dd}")).ReadAsync<WeightTracker.Server.Services.DayDto>();
        Assert.Empty(day.Meals);
    }

    [Fact]
    public async Task A_later_round_brings_the_edited_dishes_and_the_removed_ones()
    {
        var json = """
            {"description":"Frühstück","correction":"mit Butter","removed":["Kaffee"],
             "previous":{"questions":[],"items":[{"title":"Käsebrot","calories":300,"healthScore":3,"healthReason":"","basis":"","quantity":2}]}}
            """;
        var response = await _http.PostAsync("/api/v1/estimate", new StringContent(json, System.Text.Encoding.UTF8, "application/json"));
        Assert.Equal(HttpStatusCode.OK, response.StatusCode);
        var request = _ai.Requests.Single();
        Assert.Equal(("Käsebrot", 2.0), (request.Previous!.Items.Single().Title, request.Previous.Items.Single().Quantity));
        Assert.Equal(["Kaffee"], request.Removed);
    }

    [Fact]
    public async Task A_failing_ai_gives_503_with_a_message()
    {
        _ai.Fail = new EstimateException("Die KI ist gerade nicht erreichbar.");
        var response = await _http.PostAsJsonAsync("/api/v1/estimate", new EstimateRequest("Pizza"));
        Assert.Equal(HttpStatusCode.ServiceUnavailable, response.StatusCode);
        Assert.Equal("Die KI ist gerade nicht erreichbar.", (await response.Content.ReadFromJsonAsync<ErrorDto>())!.Error);
    }

    public static TheoryData<EstimateRequest> InvalidRequests => new()
    {
        new EstimateRequest(null),
        new EstimateRequest("   ", []),
        new EstimateRequest(new string('x', 2001)),
        new EstimateRequest("Pizza", [new EstimateImage("kein base64!")]),
        new EstimateRequest("Pizza", [new EstimateImage(Convert.ToBase64String("%PDF-1.4"u8.ToArray()))]),
        new EstimateRequest("Pizza", [new(Jpeg), new(Jpeg), new(Jpeg), new(Jpeg)]),
        new EstimateRequest("Pizza", [new EstimateImage(Convert.ToBase64String(new byte[5 * 1024 * 1024 + 1]))]),
        new EstimateRequest("Pizza", Answers: [new("a", "1"), new("b", "2"), new("c", "3")]),
        new EstimateRequest("Pizza", Correction: new string('x', 501)),
        new EstimateRequest("Pizza", [null!]),
        new EstimateRequest("Pizza", Answers: [null!]),
        new EstimateRequest("Pizza", Previous: new EstimateDto(["a", "b", "c"], [Item()])),
        new EstimateRequest("Pizza", Previous: new EstimateDto([], [Item(quantity: 0)])),
        new EstimateRequest("Pizza", Previous: new EstimateDto([], [Item(), Item(unit: new string('l', 21))])),
        new EstimateRequest("Pizza", Previous: new EstimateDto([], [])),
        new EstimateRequest("Pizza", Previous: new EstimateDto([], null!)),
        new EstimateRequest("Pizza", Previous: new EstimateDto([], [Item(), null!])),
        new EstimateRequest("Pizza", Previous: new EstimateDto([], [Item(title: null!)])),
        new EstimateRequest("Pizza", Previous: new EstimateDto([], Enumerable.Repeat(Item(), 7).ToList())),
        new EstimateRequest("Pizza", Removed: [null!]),
        new EstimateRequest("Pizza", Removed: Enumerable.Repeat("Kaffee", 21).ToList()),
    };

    [Theory]
    [MemberData(nameof(InvalidRequests))]
    public async Task Invalid_requests_are_refused_before_the_ai_is_asked(EstimateRequest request)
    {
        Assert.Equal(HttpStatusCode.BadRequest, (await _http.PostAsJsonAsync("/api/v1/estimate", request)).StatusCode);
        Assert.Empty(_ai.Requests);
    }

    [Fact]
    public async Task Meta_tells_whether_the_ai_is_set_up()
    {
        Assert.True((await (await _http.GetAsync("/api/v1/meta")).ReadAsync<MetaDto>()).Ai);
        await using var plain = new TestServer();
        Assert.False((await (await plain.CreateClient().GetAsync("/api/v1/meta")).ReadAsync<MetaDto>()).Ai);
    }

    [Fact]
    public async Task Without_an_api_key_the_estimate_fails_politely()
    {
        await using var plain = new TestServer();
        var response = await plain.CreateClient().PostAsJsonAsync("/api/v1/estimate", new EstimateRequest("Pizza"));
        Assert.Equal(HttpStatusCode.ServiceUnavailable, response.StatusCode);
    }

    [Fact]
    public void Images_are_recognised_by_content_and_re_encoded()
    {
        var webp = Convert.ToBase64String([.. "RIFF"u8, 0, 0, 0, 0, .. "WEBP"u8, 1]);
        var gif = Convert.ToBase64String("GIF89a"u8.ToArray());
        var spaced = Jpeg[..4] + " \n" + Jpeg[4..];
        var images = EstimateValidation.Validate(new EstimateRequest(null, [new(webp), new(gif), new(spaced)]));
        Assert.Equal(["image/webp", "image/gif", "image/jpeg"], images.Select(i => i.MediaType));
        Assert.Equal(Jpeg, images[2].Data);
    }
}

public sealed class PromptTests
{
    private static string Json(string items, string questions = "[]") => $$"""{"questions":{{questions}},"items":[{{items}}]}""";

    private static string Dish(string title, int calories = 100, double quantity = 1, string unit = "", int score = 3) =>
        System.Text.Json.JsonSerializer.Serialize(new { title, quantity, unit, calories, health_score = score, health_reason = "Grund", basis = "Basis" });

    private static readonly string Answer = Json(
        """{"title":" Brot ","calories":25000,"health_score":4,"health_reason":"Vollkorn.","basis":"2 Scheiben"}""",
        """["Wie groß?","Mit Käse?","Dritte?"]""");

    [Fact]
    public void An_answer_is_read_clipped_and_limited_to_two_questions()
    {
        var e = Prompts.Parse(Answer, final: false);
        Assert.Equal(new[] { "Wie groß?", "Mit Käse?" }, e.Questions);
        var item = e.Items.Single();
        Assert.Equal("Brot", item.Title);
        Assert.Equal(20000, item.Calories);
        Assert.Equal(4, item.HealthScore);
    }

    [Fact]
    public void Several_dishes_are_read_in_their_order()
    {
        var e = Prompts.Parse(Json($"{Dish("Käsebrot", 280, score: 3)},{Dish("Schinkenbrot", 300, score: 2)},{Dish("Kaffee", 5, 0.25, "l", 4)}"), false);
        Assert.Equal(["Käsebrot", "Schinkenbrot", "Kaffee"], e.Items.Select(i => i.Title));
        Assert.Equal([280, 300, 5], e.Items.Select(i => i.Calories));
        Assert.Equal([3, 2, 4], e.Items.Select(i => i.HealthScore));
        Assert.Equal((0.25, "l"), (e.Items[2].Quantity, e.Items[2].Unit));
    }

    [Fact]
    public void Incomplete_dishes_are_dropped_and_more_than_six_are_folded()
    {
        var e = Prompts.Parse(Json($$"""{{Dish("Käsebrot")}},{"title":"","calories":1,"health_score":3},{"title":"Ohne Kalorien","health_score":3},null,{{Dish("Kaffee")}}"""), false);
        Assert.Equal(["Käsebrot", "Kaffee"], e.Items.Select(i => i.Title));
        var many = Prompts.Parse(Json(string.Join(",", Enumerable.Range(1, 8).Select(i => Dish($"Gericht {i}")))), false);
        Assert.Equal(EstimateValidation.MaxItems, many.Items.Count);
        // The calories stay complete: dishes 6 to 8 are folded into the last entry.
        Assert.Equal(800, many.Items.Sum(i => i.Calories));
        Assert.Equal(("Weiteres: Gericht 6, Gericht 7, Gericht 8", 300, 3), (many.Items[5].Title, many.Items[5].Calories, many.Items[5].HealthScore));
        Assert.Equal("Gericht 5", many.Items[4].Title);
    }

    [Fact]
    public void An_amount_comes_with_its_unit_and_the_calories_of_the_whole_dish()
    {
        var e = Prompts.Parse(Json(Dish("Mezzo Mix", 210, 0.5, " l ")), false).Items.Single();
        Assert.Equal(("Mezzo Mix", 0.5, "l", 210), (e.Title, e.Quantity, e.Unit, e.Calories));
        var cookies = Prompts.Parse(Json(Dish("Plätzchen", 500, 10)), false).Items.Single();
        Assert.Equal((10.0, null as string), (cookies.Quantity, cookies.Unit));
        var tab = Prompts.Parse(Json(Dish("Saft", 100, 1, "Fla\tsche\n")), false).Items.Single();
        Assert.Equal("Fla sche", tab.Unit);
        // Without an amount (or a nonsensical one) it is one piece, without a unit.
        var plain = Prompts.Parse(Answer, false).Items.Single();
        Assert.Equal((1.0, null as string), (plain.Quantity, plain.Unit));
        var broken = Prompts.Parse(Json(Dish("Saft", 100, 0, "l")), false).Items.Single();
        Assert.Equal((1.0, null as string), (broken.Quantity, broken.Unit));
    }

    private static EstimateDto Previous(params EstimateItemDto[] items) => new([], items);

    [Fact]
    public void A_previous_proposal_names_each_dish_with_its_amount()
    {
        var text = Prompts.User(new EstimateRequest("Mezzo Mix", Correction: "es war ein Liter",
            Previous: Previous(new EstimateItemDto("Mezzo Mix", 210, 1, "Zucker", "42 kcal/100 ml", 0.5, "l"))), final: true);
        Assert.Contains("- Mezzo Mix, Menge 0,5 l, 210 kcal", text);
        var cookies = Prompts.User(new EstimateRequest("Plätzchen", Previous: Previous(new EstimateItemDto("Plätzchen", 500, 2, "", "", 10))), final: false);
        Assert.Contains("Plätzchen, Menge 10×, 500 kcal", cookies);
        var one = Prompts.User(new EstimateRequest("10 Plätzchen", Correction: "nur eins", Previous: Previous(new EstimateItemDto("Plätzchen", 50, 2, "", "", 1))), final: true);
        Assert.Contains("Plätzchen, Menge 1 Stück, 50 kcal", one);
        var two = Prompts.User(new EstimateRequest("Frühstück", Correction: "mit Butter",
            Previous: Previous(new EstimateItemDto("Käsebrot", 280, 3, "", ""), new("Schinkenbrot", 300, 2, "", ""))), final: true);
        Assert.Contains("(2 Einträge)", two);
        Assert.Contains("- Käsebrot, Menge 1 Stück, 280 kcal", two);
        Assert.Contains("- Schinkenbrot, Menge 1 Stück, 300 kcal", two);
        Assert.DoesNotContain("entfernt", two);
    }

    [Fact]
    public void Removed_dishes_are_named_so_that_they_do_not_come_back()
    {
        var text = Prompts.User(new EstimateRequest("Frühstück", Correction: "mit Butter", Removed: ["Kaffee", " ", "Orangensaft"],
            Previous: Previous(new EstimateItemDto("Käsebrot", 280, 3, "", ""))), final: true);
        Assert.Contains("entfernt, sie gehören nicht dazu: Kaffee, Orangensaft.", text);
    }

    [Fact]
    public void A_removed_dish_that_is_back_is_not_named_as_removed()
    {
        var text = Prompts.User(new EstimateRequest("Frühstück", Correction: "mit Butter", Removed: ["Kaffee", "Saft", "saft"],
            Previous: Previous(new EstimateItemDto("Käsebrot", 280, 3, "", ""), new EstimateItemDto("kaffee ", 5, 4, "", ""))), final: true);
        Assert.Contains("- kaffee , Menge 1 Stück", text);
        Assert.Contains("entfernt, sie gehören nicht dazu: Saft.", text);
        var none = Prompts.User(new EstimateRequest("Frühstück", Correction: "mit Butter", Removed: ["Kaffee"],
            Previous: Previous(new EstimateItemDto("Kaffee", 5, 4, "", ""))), final: true);
        Assert.DoesNotContain("entfernt", none);
    }

    [Fact]
    public void The_schema_asks_for_a_list_of_dishes()
    {
        var schema = System.Text.Json.JsonSerializer.SerializeToElement(Prompts.Schema);
        Assert.Equal(["questions", "items"], schema.GetProperty("required").EnumerateArray().Select(e => e.GetString()));
        var item = schema.GetProperty("properties").GetProperty("items").GetProperty("items");
        Assert.False(item.GetProperty("additionalProperties").GetBoolean());
        Assert.Contains("health_score", item.GetProperty("required").EnumerateArray().Select(e => e.GetString()));
    }

    [Fact]
    public void The_final_round_has_no_questions() => Assert.Empty(Prompts.Parse(Answer, final: true).Questions);

    [Theory]
    [InlineData("Hier die Antwort: {0}")]
    [InlineData("```json\n{0}\n```")]
    public void Text_around_the_json_is_ignored(string format) =>
        Assert.Equal(Prompts.Parse(Answer, false).Items[0].Calories, Prompts.Parse(string.Format(format, Answer), false).Items[0].Calories);

    [Theory]
    [InlineData(null)]
    [InlineData("kein json")]
    [InlineData("""{"questions":[],"items":[{"title":"","calories":1,"health_score":3,"health_reason":"","basis":""}]}""")]
    [InlineData("""{"questions":[],"items":[]}""")]
    [InlineData("""{"questions":[]}""")]
    [InlineData("""{"questions":[],"title":"Brot","calories":1,"health_score":3,"health_reason":"","basis":""}""")]
    public void Unusable_answers_fail(string? json) => Assert.Throws<EstimateException>(() => Prompts.Parse(json, false));

    [Fact]
    public void A_second_round_carries_the_answers_the_previous_proposal_and_forbids_questions()
    {
        var text = Prompts.User(new EstimateRequest("Nudeln",
            Answers: [new("Wie viel?", "200 g"), new("Soße?", "")],
            Previous: new EstimateDto(["Wie viel?"], [new("Nudeln", 600, 3, "Ok", "Portion geschätzt")])), final: true);
        Assert.Contains("Nudeln", text);
        Assert.Contains("Wie viel? → 200 g", text);
        Assert.Contains("Soße? → (keine Antwort)", text);
        Assert.Contains("600 kcal", text);
        Assert.Contains("keine weiteren Fragen", text);
    }
}
