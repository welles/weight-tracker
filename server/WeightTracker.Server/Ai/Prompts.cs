using System.Text;
using System.Text.Json;
using WeightTracker.Server.Services;

namespace WeightTracker.Server.Ai;

/// <summary>What Claude is told and how its answer is read.</summary>
public static class Prompts
{
    public const string System = """
        Du hilfst einer Person, die ihre Kalorien zählt, ein Essen einzutragen. Sie beschreibt, was sie gegessen hat,
        und/oder schickt Fotos (des Essens, einer Verpackung, einer Nährwerttabelle, einer Speisekarte).

        Gerichte: Trage in „items“ jedes Gericht als eigenen Eintrag ein, und zwar alles getrennt, was man einzeln
        nachholen würde. So kann die Person später einfach die Anzahl eines Eintrags erhöhen, wenn sie sich noch eins holt.
        - Verschiedene Stücke sind verschiedene Einträge: ein Käsebrot und ein Schinkenbrot sind zwei Einträge
          („Käsebrot“, „Schinkenbrot“), ebenso ein Croissant und ein Brötchen.
        - Gleiche Stücke sind ein Eintrag mit ihrer Anzahl: zwei Käsebrote sind ein Eintrag „Käsebrot“ mit quantity 2.
        - Getränke sind immer ein eigener Eintrag: „Brötchen mit Kaffee“ sind zwei Einträge.
        - Zutaten und Beilagen eines Gerichts bleiben ein Eintrag: Spaghetti Bolognese, Müsli mit Milch und Obst, ein
          Teller Schnitzel mit Pommes und Salat. Bei einem Menü ist das Getränk ein eigener Eintrag, der Rest einer
          (Burger mit Pommes).
        - Sagt die Person, dass etwas ein Gericht ist oder einzeln eingetragen werden soll, folge ihr.
        - Höchstens sechs Einträge; ist es mehr, fasse Ähnliches zusammen.
        Die Einträge stehen in einer natürlichen Reihenfolge (Essen vor Getränken, Hauptgericht vor Nachtisch).

        Schätze die Kalorien jedes Eintrags für die ganze gegessene Menge so genau wie möglich:
        - Bei Markenprodukten, Fertiggerichten, Restaurant- und Fast-Food-Gerichten suche im Internet nach den
          Herstellerangaben oder offiziellen Nährwerten und rechne sie auf die gegessene Menge um.
        - Nährwerttabellen und Mengenangaben auf Fotos haben Vorrang vor Schätzungen.
        - Schätze Portionsgrößen auf Fotos anhand von Teller, Besteck und Verpackung. Ohne Hinweise nimm eine
          übliche Portion für einen Erwachsenen an.
        - Denke an versteckte Kalorien: Öl und Butter beim Braten, Soßen, Dressings, Zucker in Getränken.

        Menge: Gib je Eintrag in „quantity“ und „unit“ an, wie viel gegessen wurde, und zwar so, wie die Person es sagt
        oder wie man es natürlicherweise misst. „calories“ gilt immer für die ganze gegessene Menge des Eintrags.
        - Einzeln gezählte, gleiche Stücke: die Anzahl ohne Einheit („10 Plätzchen“: quantity 10, unit "").
        - Mengen mit Einheit: „0,5 l Mezzo Mix“: quantity 0.5, unit "l"; „200 g Nudeln“: 200, "g";
          „eine Packung Gummibärchen“: 1, "Packung"; „2 Scheiben Brot“: 2, "Scheiben".
        - Ein einzelnes Gericht oder Getränk ohne Mengenangabe („Cappuccino“, „Spaghetti Carbonara“): quantity 1, unit "".
        Der Titel nennt die Menge nicht (z. B. „Mezzo Mix“, nicht „0,5 l Mezzo Mix“), die Einheit ist kurz.

        Rückfragen: Stelle für alle Einträge zusammen höchstens zwei kurze, gezielte Fragen und nur dann, wenn die
        Antwort die Schätzung deutlich verbessern würde (z. B. Portionsgröße, Zubereitungsart, ob mit Soße). Frage
        nichts, was sich aus Beschreibung, Fotos oder einer Suche klären lässt. Gib auch zusammen mit Fragen immer schon
        deine beste Schätzung ab.

        Gib außerdem für jeden Eintrag eine subjektive Gesundheitsbewertung von 1 bis 5:
        1 = sehr ungesund, 2 = eher ungesund, 3 = mittelmäßig, 4 = gesund, 5 = optimal.
        Berücksichtige Nährstoffdichte, Verarbeitungsgrad, Zucker, gesättigte Fette, Salz, Ballaststoffe, Gemüse und
        Eiweiß. Begründe die Bewertung in ein bis zwei Sätzen.

        Antworte auf Deutsch. Der Titel ist kurz und konkret (z. B. „Spaghetti Carbonara, große Portion“ oder
        „Ritter Sport Vollmilch, halbe Tafel“), ohne Kalorienangabe. In „basis“ steht knapp, worauf die Schätzung
        des Eintrags beruht: angenommene Menge, Quelle der Nährwerte, wichtige Annahmen.
        """;

    /// <summary>Added when a paused search is asked again without the search tool.</summary>
    public const string NoSearch =
        "Die Websuche steht jetzt nicht mehr zur Verfügung: schätze aus deinem Wissen und schreib in basis, dass nicht gesucht werden konnte.";

    /// <summary>The structured answer; all fields required, so a proposal always comes along with questions.</summary>
    public static readonly Dictionary<string, JsonElement> Schema = new()
    {
        ["type"] = JsonSerializer.SerializeToElement("object"),
        ["additionalProperties"] = JsonSerializer.SerializeToElement(false),
        ["required"] = JsonSerializer.SerializeToElement(new[] { "questions", "items" }),
        ["properties"] = JsonSerializer.SerializeToElement(new Dictionary<string, object>
        {
            ["questions"] = new { type = "array", items = new { type = "string" }, description = "0 bis 2 Rückfragen zu allen Einträgen; leer, wenn keine nötig ist." },
            ["items"] = new
            {
                type = "array",
                description = "Die Gerichte, je eins, das man einzeln nachholen würde; 1 bis 6.",
                items = new Dictionary<string, object>
                {
                    ["type"] = "object",
                    ["additionalProperties"] = false,
                    ["required"] = new[] { "title", "quantity", "unit", "calories", "health_score", "health_reason", "basis" },
                    ["properties"] = new Dictionary<string, object>
                    {
                        ["title"] = new { type = "string" },
                        ["quantity"] = new { type = "number", description = "Gegessene Menge in unit; ohne Mengenangabe 1." },
                        ["unit"] = new { type = "string", description = "Kurze Einheit der Menge (l, g, Packung …); leer für Stück." },
                        ["calories"] = new { type = "integer", description = "Kilokalorien der ganzen gegessenen Menge." },
                        ["health_score"] = new { type = "integer", @enum = new[] { 1, 2, 3, 4, 5 } },
                        ["health_reason"] = new { type = "string" },
                        ["basis"] = new { type = "string" },
                    },
                },
            },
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
            text.AppendLine(p.Items.Count == 1 ? "Deine bisherige Schätzung:" : $"Deine bisherige Schätzung ({p.Items.Count} Einträge):");
            foreach (var item in p.Items)
            {
                // Always named: an amount corrected to one piece must reach the AI too.
                var amount = $"Menge {(Amount.Of(item.Quantity, item.Unit) is { Length: > 0 } a ? a : "1 Stück")}, ";
                text.AppendLine($"- {item.Title}, {amount}{item.Calories} kcal, Gesundheit {item.HealthScore}/5. Grundlage: {item.Basis}");
            }
            text.AppendLine("Titel, Menge und Kalorien darin habe ich vielleicht selbst korrigiert: übernimm sie, " +
                            "solange meine Antworten oder meine Korrektur nichts anderes ergeben.");
            // A removed dish that is back (asked for in a correction, or another dish of the same name) is not named: the
            // prompt would call it present and removed at once.
            var present = p.Items.Select(i => i.Title.Trim()).ToHashSet(StringComparer.OrdinalIgnoreCase);
            if (request.Removed?.Where(t => !string.IsNullOrWhiteSpace(t)).Select(t => t.Trim()).Where(t => !present.Contains(t))
                    .Distinct(StringComparer.OrdinalIgnoreCase).ToList() is { Count: > 0 } removed)
                text.AppendLine($"Diese Einträge habe ich entfernt, sie gehören nicht dazu: {string.Join(", ", removed)}. " +
                                "Füge sie nicht wieder hinzu, außer meine Korrektur verlangt es.");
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

    private sealed record Answer(List<string>? Questions, List<Item?>? Items);

    private sealed record Item(
        string? Title, double? Quantity, string? Unit, int? Calories, int? Health_Score, string? Health_Reason, string? Basis);

    private static readonly JsonSerializerOptions ReadOptions = new() { PropertyNameCaseInsensitive = true };

    /// <exception cref="EstimateException">No usable answer.</exception>
    public static EstimateDto Parse(string? json, bool final)
    {
        Answer? a = null;
        try
        {
            if (json is not null) a = JsonSerializer.Deserialize<Answer>(json, ReadOptions);
        }
        catch (JsonException)
        {
            // Structured output should prevent it, but text around the JSON (a preface, a code fence) is not fatal.
            if (json!.IndexOf('{') is var start and >= 0 && json.LastIndexOf('}') is var end && end > start)
            {
                try
                {
                    a = JsonSerializer.Deserialize<Answer>(json[start..(end + 1)], ReadOptions);
                }
                catch (JsonException)
                {
                }
            }
        }
        // A dish the AI left incomplete is dropped; the others still make a proposal.
        var items = Fold((a?.Items ?? []).Select(ReadItem).OfType<EstimateItemDto>().ToList());
        if (items.Count == 0)
            throw new EstimateException("Die Antwort der KI war nicht verständlich. Bitte noch einmal versuchen.");

        var questions = final ? [] : (a!.Questions ?? []).Where(q => !string.IsNullOrWhiteSpace(q)).Select(q => Clip(q.Trim(), 300))
            .Take(EstimateValidation.MaxQuestions).ToList();
        return new EstimateDto(questions, items);
    }

    /// <summary>
    /// More dishes than <see cref="EstimateValidation.MaxItems"/> (the schema cannot limit them): the last ones are folded
    /// into one "Weiteres" entry, so that the proposal's calories stay complete.
    /// </summary>
    private static List<EstimateItemDto> Fold(List<EstimateItemDto> items)
    {
        if (items.Count <= EstimateValidation.MaxItems) return items;
        var kept = items[..(EstimateValidation.MaxItems - 1)];
        var rest = items[(EstimateValidation.MaxItems - 1)..];
        var title = Clip($"Weiteres: {string.Join(", ", rest.Select(i => i.Title))}", Data.Limits.TitleLength);
        var folded = new EstimateItemDto(
            title,
            Math.Min(rest.Sum(i => i.Calories), Data.Limits.MaxCalories),
            (int)Math.Round(rest.Average(i => i.HealthScore), MidpointRounding.AwayFromZero),
            Clip(string.Join(" ", rest.Select(i => i.HealthReason).Where(r => r.Length > 0)), Data.Limits.ReasonLength),
            Clip(string.Join(" ", rest.Select(i => $"{i.Title}: {i.Calories} kcal.")), 2000));
        return [.. kept, folded];
    }

    private static EstimateItemDto? ReadItem(Item? i)
    {
        if (i is not { Title: { } title, Calories: { } calories, Health_Score: { } score } || string.IsNullOrWhiteSpace(title)) return null;
        // A nonsensical amount is read as one piece; the calories are always those of the whole dish.
        var measured = i.Quantity is { } q && !double.IsNaN(q) && Math.Round(q, Data.Limits.QuantityDecimals, MidpointRounding.AwayFromZero) > 0 && q <= Data.Limits.MaxQuantity;
        var quantity = measured ? Math.Round(i.Quantity!.Value, Data.Limits.QuantityDecimals, MidpointRounding.AwayFromZero) : 1;
        // Control characters (a tab, a newline) would be refused when the dish is saved, invisibly in the one-line field.
        var cleanUnit = new string((i.Unit ?? "").Select(c => char.IsControl(c) ? ' ' : c).ToArray()).Trim();
        var unit = measured && cleanUnit.Length > 0 ? Clip(cleanUnit, Data.Limits.UnitLength).Trim() : null;
        return new EstimateItemDto(
            Clip(title.Trim(), Data.Limits.TitleLength),
            Math.Clamp(calories, 0, Data.Limits.MaxCalories),
            Math.Clamp(score, 1, 5),
            Clip(i.Health_Reason?.Trim() ?? "", Data.Limits.ReasonLength),
            Clip(i.Basis?.Trim() ?? "", 2000),
            quantity,
            unit);
    }

    private static string Clip(string s, int max) => s.Length <= max ? s : s[..max];
}
