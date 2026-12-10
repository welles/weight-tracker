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
public sealed record EstimateRequest(
    string? Description,
    IReadOnlyList<EstimateImage>? Images = null,
    IReadOnlyList<QuestionAnswer>? Answers = null,
    EstimateDto? Previous = null,
    string? Correction = null);

/// <summary>The AI's proposal for a dish; with up to two questions whose answers would improve it noticeably.</summary>
/// <param name="HealthScore">1 (unhealthy) … 5 (optimal).</param>
/// <param name="Calories">The whole dish, all pieces together: <see cref="Quantity"/> × <see cref="UnitCalories"/>.</param>
/// <param name="Basis">What the estimate rests on: portion, assumptions, sources.</param>
/// <param name="Quantity">How many equal pieces ("10 Plätzchen"); 1 for a dish that is not counted.</param>
public sealed record EstimateDto(
    IReadOnlyList<string> Questions, string Title, int Calories, int HealthScore, string HealthReason, string Basis, int Quantity = 1)
{
    /// <summary>Calories of one piece.</summary>
    public int UnitCalories => Calories / Math.Max(1, Quantity);
}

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
