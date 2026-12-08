using WeightTracker.Server.Services;

namespace WeightTracker.Server;

/// <summary>"Today" in the server's time zone (TZ of the container, Europe/Berlin from the Dockerfile), for the web app.</summary>
public sealed class Clock(TimeProvider time)
{
    public DateOnly Today => DateOnly.FromDateTime(time.GetLocalNow().DateTime);

    /// <summary>
    /// Entries may not lie in the future. One day of slack: the phone decides what "today" is and may be a time zone ahead.
    /// </summary>
    /// <exception cref="ValidationException">The day is after tomorrow.</exception>
    public void EnsureNotFuture(DateOnly date)
    {
        if (date > Today.AddDays(1)) throw new ValidationException("Einträge in der Zukunft sind nicht möglich.");
    }
}
