using Anthropic;
using Anthropic.Exceptions;
using Anthropic.Models.Beta.Messages;
using Microsoft.Extensions.Options;
using WeightTracker.Server.Services;

namespace WeightTracker.Server.Ai;

public sealed class AiOptions
{
    public const string Section = "WeightTracker:Ai";

    /// <summary>Claude API key (secret WeightTracker__Ai__ApiKey); without it there is no AI estimate.</summary>
    public string? ApiKey { get; set; }

    public string Model { get; set; } = "claude-opus-5-5";

    /// <summary>low, medium, high, xhigh or max.</summary>
    public string Effort { get; set; } = "medium";

    /// <summary>Estimates per hour; protects the bill from a client stuck in a retry loop.</summary>
    public int MaxPerHour { get; set; } = 60;

    /// <summary>Icons of dishes the AI draws per day at most (see <see cref="MealIconPainter"/>); 0 = none.</summary>
    public int IconsPerDay { get; set; } = 50;
}

/// <summary>
/// Estimates dishes with Claude: web search for packaged products and restaurant dishes, photos, structured output.
/// A request the model declines is re-run on Anthropic's recommended fallback model (server-side fallbacks).
/// </summary>
/// <param name="http">Only for tests: a client with a canned handler.</param>
/// <param name="budget">Only for tests: the time one estimate may take, see <see cref="Budget"/>.</param>
public sealed class ClaudeEstimator(
    IOptions<AiOptions> options, ILogger<ClaudeEstimator> log, TimeProvider time, HttpClient? http = null, TimeSpan? budget = null)
    : IMealEstimator
{
    /// <summary>
    /// The time one estimate may take, all requests included. A typical answer (search + thinking) takes under a minute;
    /// the budget stays below Cloudflare's 100 s proxy timeout so the app gets a message instead of a Cloudflare error page.
    /// A request cut off by it is not retried: it would most likely run out of time again and be billed twice.
    /// </summary>
    public static readonly TimeSpan Budget = TimeSpan.FromSeconds(85);

    private const string FallbackBeta = "server-side-fallback-2026-07-01";
    private const int MaxConcurrent = 2;

    private static readonly string[] Efforts = ["low", "medium", "high", "xhigh", "max"];

    private readonly AiOptions _options = CheckEffort(options.Value, log);

    /// <summary>A mistyped effort would make every request fail with a misleading message: fall back to medium.</summary>
    private static AiOptions CheckEffort(AiOptions options, ILogger log)
    {
        if (Efforts.Contains(options.Effort)) return options;
        log.LogError("WeightTracker:Ai:Effort {Effort} is not one of {Efforts}; using medium", options.Effort, string.Join(", ", Efforts));
        options.Effort = "medium";
        return options;
    }
    private readonly SemaphoreSlim _concurrency = new(MaxConcurrent, MaxConcurrent);
    private readonly Queue<DateTimeOffset> _recent = new();
    private readonly TimeSpan _budget = budget ?? Budget;
    private readonly Lazy<AnthropicClient> _client = new(() =>
    {
        // No retries by the SDK: it would also retry a timeout, and wait out a long retry-after. See CreateAsync.
        var timeout = (budget ?? Budget) + TimeSpan.FromSeconds(5);
        return http is null
            ? new AnthropicClient { ApiKey = options.Value.ApiKey, Timeout = timeout, MaxRetries = 0 }
            : new AnthropicClient { ApiKey = options.Value.ApiKey, Timeout = timeout, MaxRetries = 0, HttpClient = http };
    });

    public bool Available => !string.IsNullOrWhiteSpace(_options.ApiKey);

    public async Task<EstimateDto> EstimateAsync(EstimateRequest request, CancellationToken ct = default)
    {
        var images = EstimateValidation.Validate(request);
        if (!Available) throw new EstimateException("Die KI-Schätzung ist nicht eingerichtet.", statusCode: StatusCodes.Status503ServiceUnavailable);
        if (!await _concurrency.WaitAsync(TimeSpan.Zero, ct))
            throw new EstimateException("Es laufen schon zwei Schätzungen. Bitte kurz warten.", statusCode: StatusCodes.Status503ServiceUnavailable);
        try
        {
            TakeQuota();
            return await RunAsync(request, images, ct);
        }
        finally
        {
            _concurrency.Release();
        }
    }

    /// <exception cref="EstimateException">More than <see cref="AiOptions.MaxPerHour"/> estimates in the last hour.</exception>
    private void TakeQuota()
    {
        var now = time.GetUtcNow();
        lock (_recent)
        {
            while (_recent.Count > 0 && _recent.Peek() <= now.AddHours(-1)) _recent.Dequeue();
            if (_recent.Count >= _options.MaxPerHour)
                throw new EstimateException("Zu viele Schätzungen in der letzten Stunde. Bitte später noch einmal versuchen.",
                    statusCode: StatusCodes.Status503ServiceUnavailable);
            _recent.Enqueue(now);
        }
    }

    private async Task<EstimateDto> RunAsync(EstimateRequest request, IReadOnlyList<EstimateValidation.CheckedImage> images, CancellationToken ct)
    {
        var final = (request.Answers?.Count ?? 0) > 0 || !string.IsNullOrWhiteSpace(request.Correction);
        List<BetaContentBlockParam> content = [];
        foreach (var image in images)
            content.Add(new BetaImageBlockParam { Source = new BetaBase64ImageSource { Data = image.Data, MediaType = image.MediaType } });
        content.Add(new BetaTextBlockParam { Text = Prompts.User(request, final) });

        var parameters = new MessageCreateParams
        {
            Model = _options.Model,
            MaxTokens = 16000,
            Betas = [FallbackBeta],
            Fallbacks = new Default(),
            System = Prompts.System,
            OutputConfig = new BetaOutputConfig
            {
                Effort = _options.Effort,
                Format = new BetaJsonOutputFormat { Schema = Prompts.Schema },
            },
            Tools = [new BetaWebSearchTool20260209 { MaxUses = 5, UserLocation = new() { Country = "DE", Timezone = "Europe/Berlin" } }],
            Messages = [new BetaUserMessageParam { Content = content }],
        };

        var started = System.Diagnostics.Stopwatch.StartNew();
        using var deadline = CancellationTokenSource.CreateLinkedTokenSource(ct);
        deadline.CancelAfter(_budget);
        try
        {
            var response = await CreateAsync(parameters, started, deadline.Token);
            Log(response);
            // The search loop hit the server's iteration limit (rare with at most 5 searches): estimate once more from what
            // the model knows, without searching, instead of resuming a turn full of search results.
            if (response.StopReason == "pause_turn" && TimeLeft(started))
            {
                log.LogWarning("Estimate paused after searching; asking again without search");
                List<BetaContentBlockParam> again = [.. content, new BetaTextBlockParam { Text = Prompts.NoSearch }];
                response = await CreateAsync(parameters with { Tools = null, Messages = [new BetaUserMessageParam { Content = again }] },
                    started, deadline.Token);
                Log(response);
            }
            if (response.StopReason == "pause_turn")
                throw new EstimateException("Die KI ist zu keinem Ergebnis gekommen. Bitte noch einmal versuchen.");
            return Read(response, final);
        }
        catch (OperationCanceledException) when (ct.IsCancellationRequested)
        {
            throw;
        }
        catch (EstimateException)
        {
            throw;
        }
        catch (OperationCanceledException e) when (deadline.IsCancellationRequested)
        {
            log.LogWarning(e, "Estimate took longer than {Budget}", _budget);
            throw new EstimateException("Die KI hat zu lange gebraucht. Bitte noch einmal versuchen oder die Beschreibung vereinfachen.", e,
                StatusCodes.Status503ServiceUnavailable);
        }
        catch (Exception e)
        {
            // API errors, network errors, and also an answer the SDK cannot read (unexpected JSON or block shape).
            throw Translate(e, images.Count > 0);
        }
    }

    /// <summary>Whether a second request has a chance: without it, it would just run out of time, billed twice.</summary>
    private bool TimeLeft(System.Diagnostics.Stopwatch started) => started.Elapsed < _budget - TimeSpan.FromSeconds(25);

    /// <summary>
    /// One request, retried once after a second on a server or connection error (also one dropped while the answer is
    /// read). A rate limit (429) is not waited out: the user gets "ausgelastet" right away instead of a spinner.
    /// </summary>

    private async Task<BetaMessage> CreateAsync(MessageCreateParams parameters, System.Diagnostics.Stopwatch started, CancellationToken ct)
    {
        try
        {
            return await _client.Value.Beta.Messages.Create(parameters, ct);
        }
        catch (Exception e) when (!ct.IsCancellationRequested && TimeLeft(started)
                                  && e is Anthropic5xxException or AnthropicOverloadedException or AnthropicIOException or HttpRequestException or IOException)
        {
            log.LogInformation(e, "Claude request failed; trying once more");
            await Task.Delay(TimeSpan.FromSeconds(1), ct);
            return await _client.Value.Beta.Messages.Create(parameters, ct);
        }
    }

    private EstimateDto Read(BetaMessage response, bool final)
    {
        if (response.StopReason == "refusal")
            throw new EstimateException("Die KI hat die Schätzung abgelehnt. Bitte die Beschreibung umformulieren oder von Hand eintragen.");
        if (response.StopReason == "max_tokens")
            throw new EstimateException("Die Antwort der KI war unvollständig. Bitte noch einmal versuchen.");

        var text = AnswerText(response);
        try
        {
            return Prompts.Parse(text, final);
        }
        catch (EstimateException)
        {
            log.LogWarning("Unusable estimate answer: stop {Stop}, blocks {Blocks}", response.StopReason,
                string.Join(",", response.Content.Select(b => b.Value?.GetType().Name)));
            throw;
        }
    }

    /// <summary>
    /// The structured answer: the text after the last search result or model fallback (a fallback can come after the first
    /// model began answering). With citations it may come in several blocks.
    /// </summary>
    internal static string? AnswerText(BetaMessage response)
    {
        var blocks = response.Content.ToList();
        var lastSearch = blocks.FindLastIndex(b => b.TryPickWebSearchToolResult(out _) || b.TryPickServerToolUse(out _) || b.TryPickFallback(out _));
        var text = string.Concat(blocks.Skip(lastSearch + 1).Select(b => b.TryPickText(out var t) ? t.Text : ""));
        return string.IsNullOrWhiteSpace(text) ? null : text;
    }

    private void Log(BetaMessage response) =>
        log.LogInformation("Estimate by {Model}: stop {Stop}, {Input} in / {Output} out tokens, {Searches} searches",
            response.Model.Raw(), response.StopReason, response.Usage.InputTokens, response.Usage.OutputTokens, response.Usage.ServerToolUse?.WebSearchRequests ?? 0);

    private EstimateException Translate(Exception e, bool withPhotos)
    {
        var type = (e as AnthropicServiceException)?.Type;
        switch (type)
        {
            case "authentication_error" or "permission_error" or "not_found_error" or "billing_error":
                log.LogError(e, "Claude API rejects the configuration ({Type}): check the API key and the model", type);
                return new EstimateException("Die KI-Schätzung ist falsch eingerichtet.", e, StatusCodes.Status503ServiceUnavailable);
            case "request_too_large":
                log.LogWarning(e, "Claude API refused the request as too large");
                return new EstimateException("Die Anfrage war zu groß für die KI. Bitte weniger Fotos versuchen.", e);
            case "invalid_request_error":
                // Also a bad configuration (effort, beta, credit): logged as an error.
                log.LogError(e, "Claude API refused the request ({Type})", type);
                var image = withPhotos && (e as AnthropicServiceException)?.ApiMessage?.Contains("image", StringComparison.OrdinalIgnoreCase) == true;
                return new EstimateException(image
                    ? "Die KI konnte ein Foto nicht verarbeiten. Bitte ein anderes Foto versuchen."
                    : "Die KI konnte die Anfrage nicht verarbeiten.", e);
            case "rate_limit_error" or "overloaded_error":
                log.LogWarning(e, "Claude API busy ({Type})", type);
                return new EstimateException("Die KI ist gerade ausgelastet. Bitte gleich noch einmal versuchen.", e,
                    StatusCodes.Status503ServiceUnavailable);
            case null when e is AnthropicInvalidDataException || e is not (AnthropicException or HttpRequestException or IOException or TaskCanceledException):
                log.LogError(e, "Unreadable Claude API answer");
                return new EstimateException("Die Antwort der KI war unlesbar. Bitte noch einmal versuchen.", e);
            default:
                log.LogWarning(e, "Claude request failed");
                return new EstimateException("Die KI ist gerade nicht erreichbar. Bitte später noch einmal versuchen.", e);
        }
    }
}
