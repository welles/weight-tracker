using WeightTracker.Server.Services;

namespace WeightTracker.Server.Ai;

/// <summary>A photo of the dish or its packaging, base64 encoded.</summary>
public sealed record EstimateImage(string Data);

/// <summary>A follow-up question of the AI with the user's answer.</summary>
public sealed record QuestionAnswer(string Question, string Answer);

/// <summary>
/// What the AI estimates from: a description and/or photos. A later round repeats them and adds the answers to the AI's
/// questions or a correction of the previous proposal; then the AI asks nothing more. The server keeps no state between
/// rounds.
/// </summary>
/// <param name="Previous">The proposal of the round before as the user edited it, without the dishes they removed.</param>
/// <param name="Removed">Titles of the previous proposal's dishes the user removed: the AI must not bring them back.</param>
public sealed record EstimateRequest(
    string? Description,
    IReadOnlyList<EstimateImage>? Images = null,
    IReadOnlyList<QuestionAnswer>? Answers = null,
    EstimateDto? Previous = null,
    string? Correction = null,
    IReadOnlyList<string>? Removed = null);

/// <summary>
/// The AI's proposal: one or more dishes, each saved as a dish of its own (a cheese and a ham sandwich are two, so that a
/// second cheese sandwich is just one more of it), with up to two questions about all of them whose answers would improve
/// it noticeably.
/// Replaced the single-dish shape without a transition, on the owner's decision: apps from before it cannot estimate
/// until they are updated (server and app are deployed together; there is a single user).
/// </summary>
public sealed record EstimateDto(IReadOnlyList<string> Questions, IReadOnlyList<EstimateItemDto> Items);

/// <summary>One dish of a proposal.</summary>
/// <param name="HealthScore">1 (unhealthy) … 5 (optimal).</param>
/// <param name="Calories">The whole dish, all of <see cref="Quantity"/> together.</param>
/// <param name="Basis">What the estimate rests on: portion, assumptions, sources.</param>
/// <param name="Quantity">How much was eaten in <see cref="Unit"/> ("10" Plätzchen, "0,5" l Mezzo Mix); 1 for a dish that is not measured.</param>
/// <param name="Unit">Free text ("l", "g", "Packung"); null = pieces.</param>
public sealed record EstimateItemDto(
    string Title, int Calories, int HealthScore, string HealthReason, string Basis, double Quantity = 1, string? Unit = null);

/// <summary>The estimate failed; the message is meant for the user.</summary>
/// <param name="StatusCode">
/// For the API: 503 when the AI failed, is not set up or busy. Not 502: Cloudflare replaces an origin's 502 with its own
/// error page, and the app would lose the message.
/// </param>
public sealed class EstimateException(string message, Exception? inner = null, int statusCode = StatusCodes.Status503ServiceUnavailable)
    : Exception(message, inner)
{
    public int StatusCode { get; } = statusCode;
}

/// <summary>Estimates the calories and health of a dish.</summary>
public interface IMealEstimator
{
    /// <summary>False without an API key; the web app and the app then only offer entering dishes by hand.</summary>
    bool Available { get; }

    /// <exception cref="ValidationException">Invalid request.</exception>
    /// <exception cref="EstimateException">The AI failed.</exception>
    Task<EstimateDto> EstimateAsync(EstimateRequest request, CancellationToken ct = default);
}
