using Microsoft.EntityFrameworkCore;
using WeightTracker.Server.Data;

namespace WeightTracker.Tests;

public sealed class MigrationTests
{
    [Fact]
    public async Task Model_has_no_changes_without_a_migration()
    {
        await using var server = new TestServer();
        await using var db = await server.Get<IDbContextFactory<AppDbContext>>().CreateDbContextAsync();
        Assert.False(db.Database.HasPendingModelChanges(), "The model changed: add a migration (see README).");
    }
}
