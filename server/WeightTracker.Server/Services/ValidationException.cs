namespace WeightTracker.Server.Services;

/// <summary>Input the services refuse; the message is German and shown to the user (API: 400 with <c>{"error": message}</c>).</summary>
public sealed class ValidationException(string message) : Exception(message);
