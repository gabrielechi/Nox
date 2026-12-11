using System.Net.Sockets;
using System.Text;

namespace Client.Linux.Platform;

/// <summary>
/// Keeps one NOX per user, like the Windows client: two clients on the same account would share the chat archive.
/// The first NOX holds an exclusive lock on <c>nox.lock</c> and listens on the Unix socket <c>nox.sock</c>, both in
/// <c>$XDG_RUNTIME_DIR/nox</c> (private to the user, mode 0700). A second start cannot take the lock: it writes
/// "show" to the socket, so the running NOX comes to the front (also when its window was closed to the tray), and
/// exits. Anything else read from the socket is ignored.
/// </summary>
internal sealed class SingleInstance : IDisposable
{
    private const string ShowCommand = "show";

    private readonly FileStream? _lock;
    private readonly Socket _listener;
    private readonly string _socketPath;
    private readonly CancellationTokenSource _stop = new();

    private SingleInstance(FileStream? lockFile, Socket listener, string socketPath)
    {
        _lock = lockFile;
        _listener = listener;
        _socketPath = socketPath;
        _ = AcceptAsync();
    }

    /// <summary>Raised on a thread of the pool when another start asked for the window.</summary>
    public event Action? ShowRequested;

    /// <summary>The lock of this NOX, or null when another NOX of this user is running (it was asked to show itself).</summary>
    public static SingleInstance? Acquire()
    {
        string folder;
        try
        {
            folder = RuntimeFolder();
        }
        catch (Exception ex) when (ex is IOException or UnauthorizedAccessException)
        {
            // No private folder for the lock: NOX runs without the single instance check.
            return new SingleInstance(null, new Socket(AddressFamily.Unix, SocketType.Stream, ProtocolType.Unspecified), string.Empty);
        }
        string socketPath = Path.Combine(folder, "nox.sock");
        FileStream lockFile;
        try
        {
            // FileShare.None takes an exclusive advisory lock (flock) that the system drops when the process ends.
            lockFile = new FileStream(Path.Combine(folder, "nox.lock"), FileMode.OpenOrCreate, FileAccess.ReadWrite, FileShare.None);
        }
        catch (IOException)
        {
            AskRunningInstanceToShow(socketPath);
            return null;
        }

        try
        {
            File.Delete(socketPath); // left over by a NOX that did not exit cleanly
            var listener = new Socket(AddressFamily.Unix, SocketType.Stream, ProtocolType.Unspecified);
            listener.Bind(new UnixDomainSocketEndPoint(socketPath));
            listener.Listen(4);
            return new SingleInstance(lockFile, listener, socketPath);
        }
        catch (Exception ex) when (ex is SocketException or IOException or UnauthorizedAccessException)
        {
            // Without the socket NOX still runs: a second start only cannot bring this window to the front.
            var unbound = new Socket(AddressFamily.Unix, SocketType.Stream, ProtocolType.Unspecified);
            return new SingleInstance(lockFile, unbound, socketPath);
        }
    }

    private static void AskRunningInstanceToShow(string socketPath)
    {
        try
        {
            using var client = new Socket(AddressFamily.Unix, SocketType.Stream, ProtocolType.Unspecified);
            client.Connect(new UnixDomainSocketEndPoint(socketPath));
            client.Send(Encoding.ASCII.GetBytes(ShowCommand + "\n"));
        }
        catch (SocketException)
        {
        }
    }

    private async Task AcceptAsync()
    {
        if (!_listener.IsBound) return;
        byte[] buffer = new byte[16];
        while (!_stop.IsCancellationRequested)
        {
            try
            {
                using Socket client = await _listener.AcceptAsync(_stop.Token);
                using var timeout = CancellationTokenSource.CreateLinkedTokenSource(_stop.Token);
                timeout.CancelAfter(TimeSpan.FromSeconds(2));
                int read = await client.ReceiveAsync(buffer, SocketFlags.None, timeout.Token);
                if (Encoding.ASCII.GetString(buffer, 0, read).Trim() == ShowCommand)
                    ShowRequested?.Invoke();
            }
            catch (OperationCanceledException) when (_stop.IsCancellationRequested)
            {
                return;
            }
            catch (Exception ex) when (ex is SocketException or OperationCanceledException or ObjectDisposedException)
            {
                if (_stop.IsCancellationRequested) return;
            }
        }
    }

    /// <summary><c>$XDG_RUNTIME_DIR/nox</c>, or a private folder in the temporary directory when it is not set.</summary>
    private static string RuntimeFolder()
    {
        string? runtime = Environment.GetEnvironmentVariable("XDG_RUNTIME_DIR");
        string folder = !string.IsNullOrEmpty(runtime) && Directory.Exists(runtime)
            ? Path.Combine(runtime, "nox")
            : Path.Combine(Path.GetTempPath(), "nox-" + Environment.UserName);
        Directory.CreateDirectory(folder, UnixFileMode.UserRead | UnixFileMode.UserWrite | UnixFileMode.UserExecute);
        // CreateDirectory does not change an existing folder: in /tmp someone else could have made it first.
        var info = new DirectoryInfo(folder);
        if (info.LinkTarget is not null || (info.UnixFileMode & (UnixFileMode.GroupWrite | UnixFileMode.OtherWrite)) != 0)
            throw new IOException("The runtime folder of NOX is not private: " + folder);
        info.UnixFileMode = UnixFileMode.UserRead | UnixFileMode.UserWrite | UnixFileMode.UserExecute;
        return folder;
    }

    public void Dispose()
    {
        _stop.Cancel();
        _listener.Dispose();
        if (_lock is not null)
        {
            try { File.Delete(_socketPath); } catch (IOException) { } catch (UnauthorizedAccessException) { }
            _lock.Dispose();
        }
        _stop.Dispose();
    }
}
