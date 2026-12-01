using System.IO;
using System.IO.Pipes;
using System.Security.Principal;
using System.Text;

namespace Client.Windows.Services;

/// <summary>
/// One NOX per Windows session: a second start asks the first one (through a named pipe) to show its window and
/// exits. The mutex name is also given to the installer (AppMutex), so setup knows when NOX is running.
/// </summary>
internal sealed class SingleInstance : IDisposable
{
    /// <summary>Same value as AppMutex in installer/NOX.iss.</summary>
    public const string MutexName = "NOX-SingleInstance-6F7F3A42";
    private const string ShowCommand = "show";

    private readonly Mutex _mutex;
    private readonly CancellationTokenSource _stop = new();
    private readonly string _pipeName;

    private SingleInstance(Mutex mutex, string pipeName)
    {
        _mutex = mutex;
        _pipeName = pipeName;
    }

    /// <summary>Raised on a background thread when another start asked to show NOX.</summary>
    public event Action? ShowRequested;

    /// <summary>The first instance gets an object; a later one gets null after asking the first to show itself.</summary>
    public static SingleInstance? TryStart()
    {
        string user = WindowsIdentity.GetCurrent().User?.Value ?? Environment.UserName;
        string pipeName = "NOX-" + user;
        var mutex = new Mutex(initiallyOwned: true, MutexName, out bool created);
        if (!created)
        {
            mutex.Dispose();
            NotifyFirstInstance(pipeName);
            return null;
        }

        var instance = new SingleInstance(mutex, pipeName);
        Task.Run(instance.ListenAsync);
        return instance;
    }

    private static void NotifyFirstInstance(string pipeName)
    {
        try
        {
            using var client = new NamedPipeClientStream(".", pipeName, PipeDirection.Out);
            client.Connect(2000);
            byte[] message = Encoding.UTF8.GetBytes(ShowCommand);
            client.Write(message, 0, message.Length);
        }
        catch (Exception ex) when (ex is IOException or TimeoutException or UnauthorizedAccessException)
        {
            // The first instance is closing: nothing to do.
        }
    }

    private async Task ListenAsync()
    {
        while (!_stop.IsCancellationRequested)
        {
            try
            {
                await using var server = new NamedPipeServerStream(_pipeName, PipeDirection.In, 1,
                    PipeTransmissionMode.Byte, PipeOptions.Asynchronous | PipeOptions.CurrentUserOnly);
                await server.WaitForConnectionAsync(_stop.Token);
                byte[] buffer = new byte[16];
                int read = await server.ReadAsync(buffer, _stop.Token);
                if (Encoding.UTF8.GetString(buffer, 0, read) == ShowCommand)
                    ShowRequested?.Invoke();
            }
            catch (OperationCanceledException)
            {
                return;
            }
            catch (IOException)
            {
                await Task.Delay(200);
            }
        }
    }

    public void Dispose()
    {
        _stop.Cancel();
        try { _mutex.ReleaseMutex(); } catch (ApplicationException) { }
        _mutex.Dispose();
    }
}
