using MudBlazor;

namespace WeightTracker.Server.Components.Layout;

/// <summary>Calm, minimal palette: green accent, neutral surfaces, light and dark following the system.</summary>
public static class AppTheme
{
    public static readonly MudTheme Theme = new()
    {
        PaletteLight = new PaletteLight
        {
            Primary = "#2e7d5b",
            Secondary = "#5f6f68",
            Background = "#f7f8f7",
            Surface = "#ffffff",
            AppbarBackground = "#f7f8f7",
            AppbarText = "#1c1f1e",
            TextPrimary = "#1c1f1e",
            TextSecondary = "#5f6663",
            Error = "#c62828",
            Success = "#2e7d32",
            Warning = "#f9a825",
        },
        PaletteDark = new PaletteDark
        {
            Primary = "#6fcf9f",
            Secondary = "#a3b5ad",
            Background = "#121413",
            Surface = "#1c1f1e",
            AppbarBackground = "#121413",
            AppbarText = "#e6e9e7",
            TextPrimary = "#e6e9e7",
            TextSecondary = "#a3aaa6",
            Error = "#ef6c6c",
            Success = "#81c784",
            Warning = "#ffca4d",
        },
        LayoutProperties = new LayoutProperties { DefaultBorderRadius = "12px" },
        Typography = new Typography
        {
            Default = new DefaultTypography { FontFamily = ["Inter", "system-ui", "-apple-system", "Segoe UI", "Roboto", "sans-serif"] },
            Button = new ButtonTypography { TextTransform = "none", FontWeight = "600" },
        },
    };
}
