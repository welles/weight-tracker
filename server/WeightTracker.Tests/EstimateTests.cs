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
                : Task.FromResult(new EstimateDto(["Wie groß war die Portion?"], "Pizza Margherita", 850, 2, "Viel Weißmehl.", "Eine ganze Pizza"));
        }
    }

    [Fact]
    public async Task An_estimate_is_returned_without_saving_anything()
    {
        var response = await _http.PostAsJsonAsync("/api/v1/estimate", new EstimateRequest("Pizza", [new EstimateImage(Jpeg), new EstimateImage(Png)]));
        var estimate = await response.ReadAsync<EstimateDto>();
        Assert.Equal("Pizza Margherita", estimate.Title);
        Assert.Equal(["Wie groß war die Portion?"], estimate.Questions);
        Assert.Equal(2, _ai.Requests.Single().Images!.Count);
        var day = await (await _http.GetAsync($"/api/v1/days/{TestServer.Today:yyyy-MM-dd}")).ReadAsync<WeightTracker.Server.Services.DayDto>();
        Assert.Empty(day.Meals);
    }

    [Fact]
    public async Task A_previous_proposal_without_an_amount_is_one_piece()
    {
        // An app from before amounts sends its previous proposal without quantity and unit.
        var json = """{"description":"Pizza","correction":"groß","previous":{"questions":[],"title":"Pizza","calories":800,"healthScore":2,"healthReason":"","basis":""}}""";
        var response = await _http.PostAsync("/api/v1/estimate", new StringContent(json, System.Text.Encoding.UTF8, "application/json"));
        Assert.Equal(HttpStatusCode.OK, response.StatusCode);
        Assert.Equal((1.0, null as string), (_ai.Requests.Single().Previous!.Quantity, _ai.Requests.Single().Previous!.Unit));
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
        new EstimateRequest("Pizza", Previous: new EstimateDto(["a", "b", "c"], "P", 1, 3, "", "")),
        new EstimateRequest("Pizza", Previous: new EstimateDto([], "P", 1, 3, "", "", Quantity: 0)),
        new EstimateRequest("Pizza", Previous: new EstimateDto([], "P", 1, 3, "", "", 1, new string('l', 21))),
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
    private const string Answer = """
        {"questions":["Wie groß?","Mit Käse?","Dritte?"],"title":" Brot ","calories":25000,"health_score":4,"health_reason":"Vollkorn.","basis":"2 Scheiben"}
        """;

    [Fact]
    public void An_answer_is_read_clipped_and_limited_to_two_questions()
    {
        var e = Prompts.Parse(Answer, final: false);
        Assert.Equal(new[] { "Wie groß?", "Mit Käse?" }, e.Questions);
        Assert.Equal("Brot", e.Title);
        Assert.Equal(20000, e.Calories);
        Assert.Equal(4, e.HealthScore);
    }

    [Fact]
    public void An_amount_comes_with_its_unit_and_the_calories_of_the_whole_dish()
    {
        var e = Prompts.Parse("""{"questions":[],"title":"Mezzo Mix","quantity":0.5,"unit":" l ","calories":210,"health_score":1,"health_reason":"Zucker","basis":"42 kcal/100 ml"}""", false);
        Assert.Equal(("Mezzo Mix", 0.5, "l", 210), (e.Title, e.Quantity, e.Unit, e.Calories));
        var cookies = Prompts.Parse("""{"questions":[],"title":"Plätzchen","quantity":10,"unit":"","calories":500,"health_score":2,"health_reason":"","basis":""}""", false);
        Assert.Equal((10.0, null as string), (cookies.Quantity, cookies.Unit));
        var tab = Prompts.Parse("""{"questions":[],"title":"Saft","quantity":1,"unit":"Fla\tsche\n","calories":100,"health_score":3,"health_reason":"","basis":""}""", false);
        Assert.Equal("Fla sche", tab.Unit);
        // Without an amount (or a nonsensical one) it is one piece, without a unit.
        Assert.Equal((1.0, null as string), (Prompts.Parse(Answer, false).Quantity, Prompts.Parse(Answer, false).Unit));
        var broken = Prompts.Parse(Answer.Replace("\"calories\"", "\"quantity\":0,\"unit\":\"l\",\"calories\""), false);
        Assert.Equal((1.0, null as string), (broken.Quantity, broken.Unit));
    }

    [Fact]
    public void A_previous_proposal_names_its_amount()
    {
        var text = Prompts.User(new EstimateRequest("Mezzo Mix", Correction: "es war ein Liter",
            Previous: new EstimateDto([], "Mezzo Mix", 210, 1, "Zucker", "42 kcal/100 ml", 0.5, "l")), final: true);
        Assert.Contains("Mezzo Mix, Menge 0,5 l, 210 kcal", text);
        var cookies = Prompts.User(new EstimateRequest("Plätzchen", Previous: new EstimateDto([], "Plätzchen", 500, 2, "", "", 10)), final: false);
        Assert.Contains("Plätzchen, Menge 10×, 500 kcal", cookies);
        var one = Prompts.User(new EstimateRequest("10 Plätzchen", Correction: "nur eins", Previous: new EstimateDto([], "Plätzchen", 50, 2, "", "", 1)), final: true);
        Assert.Contains("Plätzchen, Menge 1 Stück, 50 kcal", one);
    }

    [Fact]
    public void The_final_round_has_no_questions() => Assert.Empty(Prompts.Parse(Answer, final: true).Questions);

    [Theory]
    [InlineData("Hier die Antwort: {0}")]
    [InlineData("```json\n{0}\n```")]
    public void Text_around_the_json_is_ignored(string format) =>
        Assert.Equal(Prompts.Parse(Answer, false).Calories, Prompts.Parse(string.Format(format, Answer), false).Calories);

    [Theory]
    [InlineData(null)]
    [InlineData("kein json")]
    [InlineData("""{"questions":[],"title":"","calories":1,"health_score":3,"health_reason":"","basis":""}""")]
    [InlineData("""{"questions":[]}""")]
    public void Unusable_answers_fail(string? json) => Assert.Throws<EstimateException>(() => Prompts.Parse(json, false));

    [Fact]
    public void A_second_round_carries_the_answers_the_previous_proposal_and_forbids_questions()
    {
        var text = Prompts.User(new EstimateRequest("Nudeln",
            Answers: [new("Wie viel?", "200 g"), new("Soße?", "")],
            Previous: new EstimateDto(["Wie viel?"], "Nudeln", 600, 3, "Ok", "Portion geschätzt")), final: true);
        Assert.Contains("Nudeln", text);
        Assert.Contains("Wie viel? → 200 g", text);
        Assert.Contains("Soße? → (keine Antwort)", text);
        Assert.Contains("600 kcal", text);
        Assert.Contains("keine weiteren Fragen", text);
    }
}
