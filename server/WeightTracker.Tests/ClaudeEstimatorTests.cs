using System.Diagnostics;
using System.Net;
using System.Text;
using System.Text.Json;
using Microsoft.Extensions.Logging.Abstractions;
using Microsoft.Extensions.Options;
using Microsoft.Extensions.Time.Testing;
using WeightTracker.Server.Ai;

namespace WeightTracker.Tests;

/// <summary>The estimator against canned Claude API responses; no real request is made.</summary>
public sealed class ClaudeEstimatorTests
{
    private const string Answer =
        """{"questions":["Wie groß?"],"items":[{"title":"Pizza","quantity":1,"unit":"","calories":800,"health_score":2,"health_reason":"Fett.","basis":"1 Pizza"}]}""";

    private sealed class CannedHandler(Func<HttpRequestMessage, CancellationToken, Task<HttpResponseMessage>> respond) : HttpMessageHandler
    {
        public List<string> Bodies { get; } = [];

        protected override async Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken ct)
        {
            Bodies.Add(request.Content is null ? "" : await request.Content.ReadAsStringAsync(ct));
            return await respond(request, ct);
        }
    }

    private static HttpResponseMessage Message(string stopReason, params object[] content) => Json(HttpStatusCode.OK, new
    {
        id = "msg_1", type = "message", role = "assistant", model = "claude-opus-5-5", content,
        stop_reason = stopReason, stop_sequence = (string?)null,
        usage = new { input_tokens = 10, output_tokens = 20 },
    });

    private static HttpResponseMessage Json(HttpStatusCode status, object body) =>
        new(status) { Content = new StringContent(JsonSerializer.Serialize(body), Encoding.UTF8, "application/json") };

    private static object Text(string text) => new { type = "text", text };

    private static (ClaudeEstimator, CannedHandler) Create(Func<HttpRequestMessage, HttpResponseMessage> respond, int maxPerHour = 60) =>
        Create((request, _) => Task.FromResult(respond(request)), maxPerHour);

    private static (ClaudeEstimator, CannedHandler) Create(
        Func<HttpRequestMessage, CancellationToken, Task<HttpResponseMessage>> respond, int maxPerHour = 60, TimeSpan? budget = null)
    {
        var handler = new CannedHandler(respond);
        var estimator = new ClaudeEstimator(
            Options.Create(new AiOptions { ApiKey = "test-key", MaxPerHour = maxPerHour }), NullLogger<ClaudeEstimator>.Instance,
            new FakeTimeProvider(DateTimeOffset.Parse("2026-06-15T10:00:00Z")), new HttpClient(handler), budget);
        return (estimator, handler);
    }

    [Fact]
    public async Task A_slow_answer_runs_out_of_time_once_without_a_retry()
    {
        var (estimator, handler) = Create(async (_, ct) =>
        {
            await Task.Delay(Timeout.Infinite, ct);
            throw new UnreachableException();
        }, budget: TimeSpan.FromMilliseconds(300));
        var e = await Assert.ThrowsAsync<EstimateException>(() => estimator.EstimateAsync(new EstimateRequest("Pizza")));
        Assert.Contains("zu lange", e.Message);
        Assert.Equal(503, e.StatusCode);
        Assert.Single(handler.Bodies);
    }

    [Fact]
    public async Task A_server_error_is_retried_once_but_a_rate_limit_is_not()
    {
        var calls = 0;
        var (estimator, handler) = Create(_ => ++calls == 1
            ? Json(HttpStatusCode.InternalServerError, new { type = "error", error = new { type = "api_error", message = "x" } })
            : Message("end_turn", Text(Answer)));
        Assert.Equal("Pizza", (await estimator.EstimateAsync(new EstimateRequest("Pizza"))).Items[0].Title);
        Assert.Equal(2, handler.Bodies.Count);

        var (limited, limitedHandler) = Create(_ =>
        {
            var response = Json(HttpStatusCode.TooManyRequests, new { type = "error", error = new { type = "rate_limit_error", message = "x" } });
            response.Headers.Add("retry-after", "60");
            return response;
        });
        var e = await Assert.ThrowsAsync<EstimateException>(() => limited.EstimateAsync(new EstimateRequest("Pizza")));
        Assert.Contains("ausgelastet", e.Message);
        Assert.Single(limitedHandler.Bodies);
    }

    [Fact]
    public async Task Pausing_twice_gives_a_message()
    {
        var (estimator, handler) = Create(_ => Message("pause_turn"));
        Assert.Contains("kein", (await Assert.ThrowsAsync<EstimateException>(() => estimator.EstimateAsync(new EstimateRequest("Pizza")))).Message);
        Assert.Equal(2, handler.Bodies.Count);
    }

    [Fact]
    public async Task An_answer_of_the_wrong_shape_gives_a_message()
    {
        var (estimator, _) = Create(_ => Json(HttpStatusCode.OK, new { id = "x" }));
        Assert.Contains("unlesbar", (await Assert.ThrowsAsync<EstimateException>(() => estimator.EstimateAsync(new EstimateRequest("Pizza")))).Message);
    }

    [Fact]
    public async Task An_unreadable_answer_gives_a_message()
    {
        var (estimator, _) = Create(_ => new HttpResponseMessage(HttpStatusCode.OK)
        {
            Content = new StringContent("{\"id\":", Encoding.UTF8, "application/json"),
        });
        var e = await Assert.ThrowsAsync<EstimateException>(() => estimator.EstimateAsync(new EstimateRequest("Pizza")));
        Assert.Contains("unlesbar", e.Message);
    }

    [Fact]
    public async Task The_request_asks_for_search_fallbacks_and_structured_output()
    {
        var (estimator, handler) = Create(_ => Message("end_turn", Text(Answer)));
        var estimate = await estimator.EstimateAsync(new EstimateRequest("Pizza"));
        Assert.Equal("Pizza", estimate.Items.Single().Title);

        var body = JsonDocument.Parse(handler.Bodies.Single()).RootElement;
        Assert.Equal("claude-opus-5-5", body.GetProperty("model").GetString());
        Assert.Equal("default", body.GetProperty("fallbacks").GetString());
        Assert.Equal("web_search_20260209", body.GetProperty("tools")[0].GetProperty("type").GetString());
        Assert.Equal("json_schema", body.GetProperty("output_config").GetProperty("format").GetProperty("type").GetString());
    }

    [Fact]
    public async Task The_answer_is_the_text_after_the_last_search_even_when_split()
    {
        var (estimator, _) = Create(_ => Message("end_turn",
            Text("Ich suche kurz."),
            new { type = "server_tool_use", id = "srvtoolu_1", name = "web_search", input = new { query = "pizza kcal" } },
            new { type = "web_search_tool_result", tool_use_id = "srvtoolu_1", content = Array.Empty<object>() },
            Text(Answer[..40]), Text(Answer[40..])));
        Assert.Equal(800, (await estimator.EstimateAsync(new EstimateRequest("Pizza"))).Items[0].Calories);
    }

    [Fact]
    public async Task The_answer_after_a_fallback_replaces_the_declined_start()
    {
        var (estimator, _) = Create(_ => Message("end_turn",
            Text("{\"questions\":[\"Wie"),
            new { type = "fallback", from = new { model = "claude-opus-5-5" }, to = new { model = "claude-opus-5" } },
            Text(Answer)));
        Assert.Equal("Pizza", (await estimator.EstimateAsync(new EstimateRequest("Pizza"))).Items[0].Title);
    }

    [Fact]
    public async Task A_paused_search_is_asked_again_without_search()
    {
        var calls = 0;
        var (estimator, handler) = Create(_ => ++calls == 1 ? Message("pause_turn") : Message("end_turn", Text(Answer)));
        Assert.Equal("Pizza", (await estimator.EstimateAsync(new EstimateRequest("Pizza"))).Items[0].Title);
        Assert.False(JsonDocument.Parse(handler.Bodies[1]).RootElement.TryGetProperty("tools", out _));
        var texts = JsonDocument.Parse(handler.Bodies[1]).RootElement.GetProperty("messages")[0].GetProperty("content").EnumerateArray()
            .Where(b => b.GetProperty("type").GetString() == "text").Select(b => b.GetProperty("text").GetString());
        Assert.Contains(Prompts.NoSearch, texts);
    }

    [Theory]
    [InlineData("refusal", "abgelehnt")]
    [InlineData("max_tokens", "unvollständig")]
    public async Task Bad_stop_reasons_give_a_message(string stopReason, string message)
    {
        var (estimator, _) = Create(_ => Message(stopReason, Text("{")));
        Assert.Contains(message, (await Assert.ThrowsAsync<EstimateException>(() => estimator.EstimateAsync(new EstimateRequest("Pizza")))).Message);
    }

    [Theory]
    [InlineData(HttpStatusCode.Unauthorized, "authentication_error", "falsch eingerichtet", 503)]
    [InlineData(HttpStatusCode.BadRequest, "invalid_request_error", "nicht verarbeiten", 503)]
    [InlineData(HttpStatusCode.TooManyRequests, "rate_limit_error", "ausgelastet", 503)]
    public async Task Api_errors_are_translated(HttpStatusCode status, string type, string message, int statusCode)
    {
        var (estimator, _) = Create(_ => Json(status, new { type = "error", error = new { type, message = "x" } }));
        var e = await Assert.ThrowsAsync<EstimateException>(() => estimator.EstimateAsync(new EstimateRequest("Pizza")));
        Assert.Contains(message, e.Message);
        Assert.Equal(statusCode, e.StatusCode);
    }

    [Fact]
    public async Task The_hourly_quota_stops_a_runaway_client()
    {
        var (estimator, handler) = Create(_ => Message("end_turn", Text(Answer)), maxPerHour: 2);
        await estimator.EstimateAsync(new EstimateRequest("A"));
        await estimator.EstimateAsync(new EstimateRequest("B"));
        var e = await Assert.ThrowsAsync<EstimateException>(() => estimator.EstimateAsync(new EstimateRequest("C")));
        Assert.Equal(503, e.StatusCode);
        Assert.Equal(2, handler.Bodies.Count);
    }
}
