using System.Text;
using System.Text.Json;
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
}

/// <summary>
/// Estimates dishes with Claude: web search for packaged products and restaurant dishes, photos, structured output.
/// A request the model declines is re-run on Anthropic's recommended fallback model (server-side fallbacks).
/// </summary>
public sealed class ClaudeEstimator(IOptions<AiOptions> options, ILogger<ClaudeEstimator> log) : IMealEstimator
{
    private const string FallbackBeta = "server-side-fallback-2026-07-01";

    private readonly AiOptions _options = options.Value;
    private readonly Lazy<AnthropicClient> _client = new(() => new AnthropicClient
    {
        ApiKey = options.Value.ApiKey,
        Timeout = TimeSpan.FromMinutes(4),
        MaxRetries = 2,
    });

    public bool Available => !string.IsNullOrWhiteSpace(_options.ApiKey);

    public async Task<EstimateDto> EstimateAsync(EstimateRequest request, CancellationToken ct = default)
    {
        var images = EstimateValidation.Validate(request);
        if (!Available) throw new EstimateException("Die KI-Schätzung ist nicht eingerichtet.");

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

        BetaMessage response;
        try
        {
            response = await _client.Value.Beta.Messages.Create(parameters, ct);
            // The search loop hit its iteration limit: estimate from what is known instead of continuing the turn.
            if (response.StopReason == "pause_turn")
                response = await _client.Value.Beta.Messages.Create(parameters with { Tools = null }, ct);
        }
        catch (OperationCanceledException) when (ct.IsCancellationRequested)
        {
            throw;
        }
        catch (Exception e) when (e is AnthropicException or HttpRequestException or TaskCanceledException)
        {
            log.LogWarning(e, "Claude request failed");
            throw new EstimateException(e is AnthropicRateLimitException
                ? "Die KI ist gerade ausgelastet. Bitte gleich noch einmal versuchen."
                : "Die KI ist gerade nicht erreichbar. Bitte später noch einmal versuchen.", e);
        }

        if (response.StopReason == "refusal")
            throw new EstimateException("Die KI hat die Schätzung abgelehnt. Bitte die Beschreibung umformulieren oder von Hand eintragen.");
        if (response.StopReason == "max_tokens")
            throw new EstimateException("Die Antwort der KI war unvollständig. Bitte noch einmal versuchen.");

        var text = response.Content.Select(b => b.TryPickText(out var t) ? t.Text : null).LastOrDefault(t => !string.IsNullOrWhiteSpace(t));
        log.LogInformation("Estimate: stop {Stop}, {Input} in / {Output} out tokens", response.StopReason,
            response.Usage.InputTokens, response.Usage.OutputTokens);
        return Prompts.Parse(text, final);
    }
}
