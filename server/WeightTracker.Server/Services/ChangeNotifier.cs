namespace WeightTracker.Server.Services;

/// <summary>Tells open web pages that data changed (from another tab, the API or the phone), so they reload.</summary>
public sealed class ChangeNotifier
{
    public event Action? Changed;

    /// <summary>
    /// Calls every subscriber; one that throws (a page on a dead circuit) neither stops the others nor fails the write that
    /// was already saved.
    /// </summary>
    public void Notify()
    {
        foreach (var handler in Changed?.GetInvocationList() ?? [])
        {
            try
            {
                ((Action)handler)();
            }
            catch (Exception e) when (e is not OutOfMemoryException)
            {
                // A page that cannot refresh reloads on its next navigation.
            }
        }
    }
}
