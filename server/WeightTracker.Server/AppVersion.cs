using System.Globalization;

namespace WeightTracker.Server;

/// <summary>The commit the running image was built from (set by the Dockerfile from CI); "dev" in a local build.</summary>
public static class AppVersion
{
    public static string? Commit { get; } = Environment.GetEnvironmentVariable("WEIGHTTRACKER_COMMIT") is { Length: > 0 } c ? c : null;

    /// <summary>Short commit in the form of the image tag ("sha-4d54262"), or "dev".</summary>
    public static string Label { get; } = Commit is { Length: >= 7 } sha ? $"sha-{sha[..7]}" : "dev";

    public static DateTimeOffset? CommitTime { get; } =
        DateTimeOffset.TryParse(Environment.GetEnvironmentVariable("WEIGHTTRACKER_COMMIT_TIME"), CultureInfo.InvariantCulture, DateTimeStyles.None, out var t)
            ? t
            : null;

    /// <summary>"sha-4d54262 · 11.12.2026 21:04" (server's local time), or "dev".</summary>
    public static string Display => CommitTime is { } time ? $"{Label} · {time.ToLocalTime():dd.MM.yyyy HH:mm}" : Label;
}
