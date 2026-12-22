using WeightTracker.Server.Services;

namespace WeightTracker.Server.Ai;

public static class EstimateValidation
{
    public const int MaxImages = 3;
    /// <summary>The API's limit per image; clients scale photos down to about 1600 px, far below.</summary>
    public const int MaxImageBytes = 5 * 1024 * 1024;
    public const int MaxDescriptionLength = 2000;
    public const int MaxAnswerLength = 500;
    public const int MaxQuestions = 2;
    /// <summary>Dishes of one proposal at most.</summary>
    public const int MaxItems = 6;
    /// <summary>Removed dishes named to the AI at most (they add up over the rounds).</summary>
    public const int MaxRemoved = 20;

    public sealed record CheckedImage(string Data, string MediaType);

    private static bool ValidItem(EstimateItemDto? i) =>
        i is not null && i.Title?.Length <= 500 && !(i.Basis?.Length > 4000) && !(i.HealthReason?.Length > 4000)
        && !double.IsNaN(i.Quantity) && i.Quantity > 0 && i.Quantity <= Data.Limits.MaxQuantity && !(i.Unit?.Length > Data.Limits.UnitLength);

    /// <summary>Checks the request; the images with their type, recognised by their content.</summary>
    /// <exception cref="ValidationException">Nothing to estimate from, too much or an unsupported image.</exception>
    public static IReadOnlyList<CheckedImage> Validate(EstimateRequest request)
    {
        var images = request.Images ?? [];
        if (string.IsNullOrWhiteSpace(request.Description) && images.Count == 0)
            throw new ValidationException("Bitte das Gericht beschreiben oder ein Foto hinzufügen.");
        if (request.Description?.Length > MaxDescriptionLength) throw new ValidationException("Die Beschreibung ist zu lang.");
        if (images.Count > MaxImages) throw new ValidationException($"Höchstens {MaxImages} Fotos.");
        if (images.Any(i => i is null) || request.Answers?.Any(a => a is null) == true)
            throw new ValidationException("Ungültige Anfrage.");
        if (request.Answers?.Count > MaxQuestions) throw new ValidationException($"Höchstens {MaxQuestions} Antworten.");
        if (request.Answers?.Any(a => a.Question?.Length > MaxAnswerLength || a.Answer?.Length > MaxAnswerLength) == true)
            throw new ValidationException("Die Antworten sind zu lang.");
        if (request.Correction?.Length > MaxAnswerLength) throw new ValidationException("Die Korrektur ist zu lang.");
        if (request.Previous is { } p && (p.Items is not { Count: > 0 and <= MaxItems } || p.Items.Any(i => !ValidItem(i))
                                          || p.Questions?.Count > MaxQuestions || p.Questions?.Any(q => q?.Length > MaxAnswerLength) == true))
            throw new ValidationException("Ungültiger vorheriger Vorschlag.");
        if (request.Removed is { } removed && (removed.Count > MaxRemoved || removed.Any(t => t is null || t.Length > 500)))
            throw new ValidationException("Ungültige Anfrage.");

        return images.Select(image =>
        {
            byte[] bytes;
            try
            {
                bytes = Convert.FromBase64String(image.Data ?? "");
            }
            catch (FormatException)
            {
                throw new ValidationException("Ein Foto ist beschädigt.");
            }
            if (bytes.Length > MaxImageBytes) throw new ValidationException("Ein Foto ist zu groß (höchstens 5 MB).");
            var type = MediaType(bytes) ?? throw new ValidationException("Fotos müssen JPEG, PNG, WebP oder GIF sein.");
            // Re-encoded: the API wants base64 without the whitespace Convert tolerates.
            return new CheckedImage(Convert.ToBase64String(bytes), type);
        }).ToList();
    }

    private static string? MediaType(ReadOnlySpan<byte> b) =>
        b.StartsWith((ReadOnlySpan<byte>)[0xFF, 0xD8, 0xFF]) ? "image/jpeg"
        : b.StartsWith((ReadOnlySpan<byte>)[0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A]) ? "image/png"
        : b.StartsWith("GIF8"u8) ? "image/gif"
        : b.Length >= 12 && b[..4].SequenceEqual("RIFF"u8) && b[8..12].SequenceEqual("WEBP"u8) ? "image/webp"
        : null;
}
