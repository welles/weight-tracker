namespace WeightTracker.Server;

/// <summary>"Today" in the server's time zone (TZ of the container, Europe/Berlin from the Dockerfile), for the web app.</summary>
public sealed class Clock(TimeProvider time)
{
    public DateOnly Today => DateOnly.FromDateTime(time.GetLocalNow().DateTime);
}
