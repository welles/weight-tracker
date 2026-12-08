using System.Net;
using System.Security.Cryptography;
using WeightTracker.Server.Api;

namespace WeightTracker.Tests;

public sealed class AndroidAppTests : IDisposable
{
    private readonly string _folder = Directory.CreateTempSubdirectory("wt-android-").FullName;

    public void Dispose() => Directory.Delete(_folder, recursive: true);

    [Fact]
    public async Task Without_an_app_meta_has_none_and_the_download_is_404()
    {
        await using var server = new TestServer(androidAppPath: _folder);
        var http = server.CreateClient();
        Assert.Null((await (await http.GetAsync("/api/v1/meta")).ReadAsync<MetaDto>()).App);
        Assert.Equal(HttpStatusCode.NotFound, (await http.GetAsync("/api/v1/app/weight-tracker.apk")).StatusCode);
    }

    [Fact]
    public async Task The_app_of_the_image_is_offered_with_its_checksum()
    {
        var apk = new byte[] { 1, 2, 3, 4, 5 };
        await File.WriteAllBytesAsync(Path.Combine(_folder, AndroidApp.ApkName), apk);
        await File.WriteAllTextAsync(Path.Combine(_folder, AndroidApp.VersionName), """{"versionCode": 7, "versionName": "abc1234"}""");
        await using var server = new TestServer(androidAppPath: _folder);
        var http = server.CreateClient();

        var meta = await (await http.GetAsync("/api/v1/meta")).ReadAsync<MetaDto>();
        Assert.Equal(new AndroidAppInfo(7, "abc1234", apk.Length, Convert.ToHexStringLower(SHA256.HashData(apk))), meta.App);

        var download = await http.GetAsync("/api/v1/app/weight-tracker.apk");
        Assert.Equal(HttpStatusCode.OK, download.StatusCode);
        Assert.Equal("application/vnd.android.package-archive", download.Content.Headers.ContentType?.MediaType);
        Assert.Equal(apk, await download.Content.ReadAsByteArrayAsync());
        Assert.Equal("no-store", download.Headers.CacheControl?.ToString());
    }

    [Fact]
    public async Task A_broken_version_file_means_no_app()
    {
        await File.WriteAllBytesAsync(Path.Combine(_folder, AndroidApp.ApkName), [1]);
        await File.WriteAllTextAsync(Path.Combine(_folder, AndroidApp.VersionName), "{");
        await using var server = new TestServer(androidAppPath: _folder);
        Assert.Null((await (await server.CreateClient().GetAsync("/api/v1/meta")).ReadAsync<MetaDto>()).App);
    }
}
