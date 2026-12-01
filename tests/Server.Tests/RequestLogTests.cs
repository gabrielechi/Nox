using Microsoft.AspNetCore.Http;
using Microsoft.Extensions.Logging;
using Server.Logging;

namespace Server.Tests;

public class RequestLogTests
{
    private sealed class CaptureLogger : ILogger<RequestLogMiddleware>
    {
        public readonly List<string> Lines = [];
        public IDisposable? BeginScope<TState>(TState state) where TState : notnull => null;
        public bool IsEnabled(LogLevel logLevel) => true;
        public void Log<TState>(LogLevel logLevel, EventId eventId, TState state, Exception? exception, Func<TState, Exception?, string> formatter) =>
            Lines.Add(formatter(state, exception));
    }

    private static async Task<List<string>> LogOf(string path, int status, bool showPolling)
    {
        var logger = new CaptureLogger();
        var middleware = new RequestLogMiddleware(context => { context.Response.StatusCode = status; return Task.CompletedTask; }, logger, showPolling);
        var context = new DefaultHttpContext();
        context.Request.Method = "GET";
        context.Request.Path = path;
        await middleware.InvokeAsync(context);
        return logger.Lines;
    }

    [Fact]
    public async Task NotificationConnectionIsHiddenLikeThePolling()
    {
        // A WebSocket ends with 101 (Switching Protocols): a normal end, not a refused request.
        Assert.Empty(await LogOf("/hubs/notifications", 101, showPolling: false));
        Assert.Empty(await LogOf("/hubs/notifications/negotiate", 200, showPolling: false));
        string shown = Assert.Single(await LogOf("/hubs/notifications", 101, showPolling: true));
        Assert.Contains("| 101 OK |", shown);
        Assert.Single(await LogOf("/hubs/notifications", 401, showPolling: false)); // failures are always shown
    }
}
