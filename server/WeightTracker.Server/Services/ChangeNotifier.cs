namespace WeightTracker.Server.Services;

/// <summary>Tells open web pages that data changed (from another tab, the API or the phone), so they reload.</summary>
public sealed class ChangeNotifier
{
    public event Action? Changed;

    public void Notify() => Changed?.Invoke();
}
