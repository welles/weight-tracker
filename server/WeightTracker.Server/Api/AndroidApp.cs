using System.Security.Cryptography;
using System.Text.Json;

namespace WeightTracker.Server.Api;

/// <summary>Version of the Android app the server brings along.</summary>
/// <param name="VersionCode">Increases with every commit that changed <c>android/</c>; the app updates to a higher one.</param>
/// <param name="VersionName">Short commit hash of the build.</param>
/// <param name="Size">Size of the APK in bytes.</param>
/// <param name="Sha256">SHA-256 of the APK (lower-case hex); the app checks the download against it.</param>
public sealed record AndroidAppInfo(int VersionCode, string VersionName, long Size, string Sha256);

/// <summary>
/// The Android app of the image's commit in <c>WeightTracker:AndroidAppPath</c> (default <c>android/</c> next to the server):
/// <c>weight-tracker.apk</c> and <c>version.json</c> (<c>{"versionCode": 12, "versionName": "a1b2c3d"}</c>), put there by CI.
/// Absent in local builds and pull requests: then there is no app to offer.
/// </summary>
public sealed class AndroidApp(IConfiguration config, IWebHostEnvironment environment)
{
    public const string ApkName = "weight-tracker.apk";
    public const string VersionName = "version.json";

    private readonly Lock _lock = new();
    private (DateTime Written, long Length, AndroidAppInfo Info)? _cache;

    private string Folder => config["WeightTracker:AndroidAppPath"] is { Length: > 0 } path ? path : Path.Combine(environment.ContentRootPath, "android");

    public string ApkPath => Path.Combine(Folder, ApkName);

    /// <summary>The app's version, or null when there is none (missing or unreadable files).</summary>
    public AndroidAppInfo? Get()
    {
        var apk = new FileInfo(ApkPath);
        var version = Path.Combine(Folder, VersionName);
        if (!apk.Exists || !File.Exists(version)) return null;
        lock (_lock)
        {
            if (_cache is { } c && c.Written == apk.LastWriteTimeUtc && c.Length == apk.Length) return c.Info;
        }
        try
        {
            using var doc = JsonDocument.Parse(File.ReadAllText(version));
            var root = doc.RootElement;
            using var stream = apk.OpenRead();
            var sha256 = Convert.ToHexStringLower(SHA256.HashData(stream));
            var info = new AndroidAppInfo(root.GetProperty("versionCode").GetInt32(), root.GetProperty("versionName").GetString() ?? "", apk.Length, sha256);
            lock (_lock) _cache = (apk.LastWriteTimeUtc, apk.Length, info);
            return info;
        }
        catch (Exception e) when (e is JsonException or KeyNotFoundException or InvalidOperationException or FormatException or IOException
                                     or UnauthorizedAccessException)
        {
            return null;
        }
    }
}
