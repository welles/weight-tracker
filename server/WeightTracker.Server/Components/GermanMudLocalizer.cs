using Microsoft.Extensions.Localization;
using MudBlazor;

namespace WeightTracker.Server.Components;

/// <summary>German texts for MudBlazor's own messages (MudBlazor only ships English ones).</summary>
public sealed class GermanMudLocalizer : MudLocalizer
{
    private static readonly Dictionary<string, string> Texts = new()
    {
        ["Converter_InvalidNumber"] = "Bitte eine ganze Zahl eingeben.",
        ["Converter_ConversionError"] = "Ungültige Eingabe.",
        ["Converter_ConversionFailed"] = "Ungültige Eingabe.",
        ["Converter_UnableToConvert"] = "Ungültige Eingabe.",
        ["Converter_InvalidDateTime"] = "Ungültiges Datum.",
        ["MudDataGrid_Close"] = "Schließen",
    };

    public override LocalizedString this[string key] =>
        Texts.TryGetValue(key, out var text) ? new LocalizedString(key, text) : new LocalizedString(key, key, resourceNotFound: true);
}
