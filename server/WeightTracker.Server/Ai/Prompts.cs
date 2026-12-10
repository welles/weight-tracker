using System.Text;
using System.Text.Json;
using WeightTracker.Server.Services;

namespace WeightTracker.Server.Ai;

/// <summary>What Claude is told and how its answer is read.</summary>
public static class Prompts
{
    public const string System = """
        Du hilfst einer Person, die ihre Kalorien zählt, ein Gericht einzutragen. Sie beschreibt, was sie gegessen hat,
        und/oder schickt Fotos (des Gerichts, einer Verpackung, einer Nährwerttabelle, einer Speisekarte).

        Schätze die Kalorien der ganzen gegessenen Portion so genau wie möglich:
        - Bei Markenprodukten, Fertiggerichten, Restaurant- und Fast-Food-Gerichten suche im Internet nach den
          Herstellerangaben oder offiziellen Nährwerten und rechne sie auf die gegessene Menge um.
        - Nährwerttabellen und Mengenangaben auf Fotos haben Vorrang vor Schätzungen.
        - Schätze Portionsgrößen auf Fotos anhand von Teller, Besteck und Verpackung. Ohne Hinweise nimm eine
          übliche Portion für einen Erwachsenen an.
        - Denke an versteckte Kalorien: Öl und Butter beim Braten, Soßen, Dressings, Zucker in Getränken.

        Anzahl: Besteht das Gegessene aus mehreren gleichen, einzeln gezählten Stücken oder Portionen (z. B.
        „10 Plätzchen“, „2 Brötchen“, „3 Bier“), gib ihre Anzahl in „quantity“ und die Kalorien eines Stücks in
        „calories“ an; der Titel beschreibt dann ein Stück, ohne die Anzahl (z. B. „Plätzchen“, nicht „10 Plätzchen“).
        Sonst ist „quantity“ 1 und „calories“ gilt für die ganze Portion – so auch bei einem einzelnen Gericht oder
        Getränk („Cappuccino“) und bei Mengen, die keine Stückzahl sind („200 g Nudeln“, „halbe Tafel Schokolade“).
        Verschiedene Dinge zusammen (z. B. „Brötchen mit Kaffee“) sind ein Gericht mit „quantity“ 1.

        Rückfragen: Stelle höchstens zwei kurze, gezielte Fragen und nur dann, wenn die Antwort die Schätzung deutlich
        verbessern würde (z. B. Portionsgröße, Zubereitungsart, ob mit Soße). Frage nichts, was sich aus Beschreibung,
        Fotos oder einer Suche klären lässt. Gib auch zusammen mit Fragen immer schon deine beste Schätzung ab.

        Gib außerdem eine subjektive Gesundheitsbewertung des Gerichts von 1 bis 5:
        1 = sehr ungesund, 2 = eher ungesund, 3 = mittelmäßig, 4 = gesund, 5 = optimal.
        Berücksichtige Nährstoffdichte, Verarbeitungsgrad, Zucker, gesättigte Fette, Salz, Ballaststoffe, Gemüse und
        Eiweiß. Begründe die Bewertung in ein bis zwei Sätzen.

        Antworte auf Deutsch. Der Titel ist kurz und konkret (z. B. „Spaghetti Carbonara, große Portion“ oder
        „Ritter Sport Vollmilch, halbe Tafel“), ohne Kalorienangabe. In „basis“ steht knapp, worauf die Schätzung
        beruht: angenommene Menge, Quelle der Nährwerte, wichtige Annahmen.
        """;

    /// <summary>Added when a paused search is asked again without the search tool.</summary>
    public const string NoSearch =
        "Die Websuche steht jetzt nicht mehr zur Verfügung: schätze aus deinem Wissen und schreib in basis, dass nicht gesucht werden konnte.";

    /// <summary>The structured answer; all fields required, so a proposal always comes along with questions.</summary>

    public static readonly Dictionary<string, JsonElement> Schema = new()
    {
        ["type"] = JsonSerializer.SerializeToElement("object"),
        ["additionalProperties"] = JsonSerializer.SerializeToElement(false),
        ["required"] = JsonSerializer.SerializeToElement(new[] { "questions", "title", "quantity", "calories", "health_score", "health_reason", "basis" }),
        ["properties"] = JsonSerializer.SerializeToElement(new Dictionary<string, object>
        {
            ["questions"] = new { type = "array", items = new { type = "string" }, description = "0 bis 2 Rückfragen; leer, wenn keine nötig ist." },
            ["title"] = new { type = "string" },
            ["quantity"] = new { type = "integer", description = "Anzahl gleicher, einzeln gezählter Stücke; sonst 1." },
            ["calories"] = new { type = "integer", description = "Kilokalorien eines Stücks; bei quantity 1 der ganzen gegessenen Portion." },
            ["health_score"] = new { type = "integer", @enum = new[] { 1, 2, 3, 4, 5 } },
            ["health_reason"] = new { type = "string" },
            ["basis"] = new { type = "string" },
        }),
    };

    /// <param name="final">No more questions: answers or a correction are part of the request.</param>
    public static string User(EstimateRequest request, bool final)
    {
        var text = new StringBuilder();
        text.AppendLine(string.IsNullOrWhiteSpace(request.Description)
            ? "Was ich gegessen habe, siehst du auf den Fotos."
            : $"Was ich gegessen habe: {request.Description.Trim()}");
        if (request.Previous is { } p)
        {
            text.AppendLine();
            var amount = p.Quantity > 1 ? $"{p.Quantity} Stück zu je {p.UnitCalories} kcal" : $"{p.Calories} kcal";
            text.AppendLine($"Deine bisherige Schätzung: {p.Title}, {amount}, Gesundheit {p.HealthScore}/5. Grundlage: {p.Basis}");
            text.AppendLine("Titel, Anzahl und Kalorien darin habe ich vielleicht selbst korrigiert: übernimm sie, " +
                            "solange meine Antworten oder meine Korrektur nichts anderes ergeben.");
        }
        if (request.Answers is { Count: > 0 } answers)
        {
            text.AppendLine();
            text.AppendLine("Antworten auf deine Rückfragen:");
            foreach (var a in answers)
                text.AppendLine($"- {a.Question?.Trim()} → {(string.IsNullOrWhiteSpace(a.Answer) ? "(keine Antwort)" : a.Answer.Trim())}");
        }
        if (!string.IsNullOrWhiteSpace(request.Correction))
        {
            text.AppendLine();
            text.AppendLine($"Korrektur: {request.Correction.Trim()}");
        }
        if (final)
        {
            text.AppendLine();
            text.AppendLine("Stelle keine weiteren Fragen; gib deine endgültige Schätzung ab.");
        }
        return text.ToString();
    }

    private sealed record Answer(
        List<string>? Questions, string? Title, int? Quantity, int? Calories, int? Health_Score, string? Health_Reason, string? Basis);

    /// <exception cref="EstimateException">No usable answer.</exception>
    public static EstimateDto Parse(string? json, bool final)
    {
        Answer? a = null;
        try
        {
            if (json is not null) a = JsonSerializer.Deserialize<Answer>(json, new JsonSerializerOptions { PropertyNameCaseInsensitive = true });
        }
        catch (JsonException)
        {
            // Structured output should prevent it, but text around the JSON (a preface, a code fence) is not fatal.
            if (json!.IndexOf('{') is var start and >= 0 && json.LastIndexOf('}') is var end && end > start)
            {
                try
                {
                    a = JsonSerializer.Deserialize<Answer>(json[start..(end + 1)], new JsonSerializerOptions { PropertyNameCaseInsensitive = true });
                }
                catch (JsonException)
                {
                }
            }
        }
        if (a is not { Title: { } title, Calories: { } calories, Health_Score: { } score } || string.IsNullOrWhiteSpace(title))
            throw new EstimateException("Die Antwort der KI war nicht verständlich. Bitte noch einmal versuchen.");

        var questions = final ? [] : (a.Questions ?? []).Where(q => !string.IsNullOrWhiteSpace(q)).Select(q => Clip(q.Trim(), 300))
            .Take(EstimateValidation.MaxQuestions).ToList();
        // Calories are those of one piece; the dish gets them times the quantity, within the limit of a dish.
        var quantity = Math.Clamp(a.Quantity ?? 1, 1, Data.Limits.MaxQuantity);
        var unit = Math.Clamp(calories, 0, Data.Limits.MaxCalories / quantity);
        return new EstimateDto(
            questions,
            Clip(title.Trim(), Data.Limits.TitleLength),
            unit * quantity,
            Math.Clamp(score, 1, 5),
            Clip(a.Health_Reason?.Trim() ?? "", Data.Limits.ReasonLength),
            Clip(a.Basis?.Trim() ?? "", 2000),
            quantity);
    }

    private static string Clip(string s, int max) => s.Length <= max ? s : s[..max];
}
