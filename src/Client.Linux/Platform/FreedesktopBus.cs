using Tmds.DBus.Protocol;

namespace Client.Linux.Platform;

/// <summary>
/// The desktop services NOX uses over the D-Bus session bus, all optional (each call simply does nothing when the
/// service is missing):
/// <list type="bullet">
/// <item>notifications (<c>org.freedesktop.Notifications</c>): one per contact, replaced by the next message of the
/// same contact; clicking it opens that conversation;</item>
/// <item>the unread count on the launcher icon (<c>com.canonical.Unity.LauncherEntry</c>, shown by KDE Plasma, Dash
/// to Dock/Ubuntu Dock, Plank…);</item>
/// <item>"show in folder" (<c>org.freedesktop.FileManager1.ShowItems</c>: Nautilus, Dolphin, Nemo, Thunar…).</item>
/// </list>
/// Texts typed by contacts are passed as D-Bus strings, never through a shell, and escaped for the notification
/// markup.
/// </summary>
internal static class FreedesktopBus
{
    private const string NotificationsService = "org.freedesktop.Notifications";
    private const string NotificationsPath = "/org/freedesktop/Notifications";
    private const string DefaultAction = "default";

    private static readonly SemaphoreSlim ConnectGate = new(1, 1);
    private static readonly object NotificationsGate = new();
    private static readonly Dictionary<string, uint> NotificationByConversation = new(StringComparer.OrdinalIgnoreCase);
    private static readonly Dictionary<uint, string> ConversationByNotification = [];
    private static Connection? _connection;
    private static bool _unavailable;
    private static IDisposable? _actionSubscription;

    /// <summary>Raised (on a thread of the pool) when a notification is clicked, with its conversation.</summary>
    public static event Action<string>? NotificationClicked;

    private static async Task<Connection?> ConnectAsync()
    {
        if (_connection is not null || _unavailable) return _connection;
        await ConnectGate.WaitAsync().ConfigureAwait(false);
        try
        {
            if (_connection is not null || _unavailable) return _connection;
            string? address = Address.Session;
            if (string.IsNullOrEmpty(address))
            {
                _unavailable = true;
                return null;
            }
            var connection = new Connection(address);
            await connection.ConnectAsync().ConfigureAwait(false);
            _connection = connection;
            return connection;
        }
        catch (Exception)
        {
            _unavailable = true;
            return null;
        }
        finally
        {
            ConnectGate.Release();
        }
    }

    // ---------------------------------------------------------------- notifications

    public static async Task ShowNotificationAsync(string title, string body, bool sound, string conversation, string iconName,
        string desktopEntry, string openLabel)
    {
        Connection? connection = await ConnectAsync().ConfigureAwait(false);
        if (connection is null) return;
        await SubscribeToActionsAsync(connection).ConfigureAwait(false);

        uint replaces;
        lock (NotificationsGate)
            replaces = NotificationByConversation.GetValueOrDefault(conversation);

        MessageBuffer message;
        using (MessageWriter writer = connection.GetMessageWriter())
        {
            writer.WriteMethodCallHeader(NotificationsService, NotificationsPath, NotificationsService, "Notify",
                "susssasa{sv}i", MessageFlags.None);
            writer.WriteString("NOX");
            writer.WriteUInt32(replaces);
            writer.WriteString(iconName);
            writer.WriteString(title);
            writer.WriteString(EscapeMarkup(body));
            writer.WriteArray(new[] { DefaultAction, openLabel });
            ArrayStart hints = writer.WriteDictionaryStart();
            writer.WriteDictionaryEntryStart();
            writer.WriteString("desktop-entry");
            writer.WriteVariantString(desktopEntry);
            writer.WriteDictionaryEntryStart();
            writer.WriteString("category");
            writer.WriteVariantString("im.received");
            writer.WriteDictionaryEntryStart();
            writer.WriteString("urgency");
            writer.WriteVariantByte(1); // normal
            writer.WriteDictionaryEntryStart();
            if (sound)
            {
                writer.WriteString("sound-name");
                writer.WriteVariantString("message-new-instant");
            }
            else
            {
                writer.WriteString("suppress-sound");
                writer.WriteVariantBool(true);
            }
            writer.WriteDictionaryEnd(hints);
            writer.WriteInt32(-1); // the server decides how long it stays
            message = writer.CreateMessage();
        }

        uint id = await connection.CallMethodAsync(message, static (Message reply, object? _) => reply.GetBodyReader().ReadUInt32(), null)
            .ConfigureAwait(false);
        lock (NotificationsGate)
        {
            if (NotificationByConversation.Remove(conversation, out uint previous)) ConversationByNotification.Remove(previous);
            NotificationByConversation[conversation] = id;
            ConversationByNotification[id] = conversation;
        }
    }

    private static async Task SubscribeToActionsAsync(Connection connection)
    {
        if (_actionSubscription is not null) return;
        await ConnectGate.WaitAsync().ConfigureAwait(false);
        try
        {
            if (_actionSubscription is not null) return;
            var rule = new MatchRule
            {
                Type = MessageType.Signal,
                Interface = NotificationsService,
                Path = NotificationsPath,
                Member = "ActionInvoked"
            };
            _actionSubscription = await connection.AddMatchAsync(rule,
                static (Message signal, object? _) =>
                {
                    Reader reader = signal.GetBodyReader();
                    return (Id: reader.ReadUInt32(), Action: reader.ReadString());
                },
                static (Exception? error, (uint Id, string Action) invoked, object? _, object? _) =>
                {
                    if (error is not null || invoked.Action != DefaultAction) return;
                    string? conversation;
                    lock (NotificationsGate)
                        if (!ConversationByNotification.TryGetValue(invoked.Id, out conversation)) return;
                    NotificationClicked?.Invoke(conversation);
                },
                ObserverFlags.None, null, null, emitOnCapturedContext: false).ConfigureAwait(false);
        }
        finally
        {
            ConnectGate.Release();
        }
    }

    /// <summary>The body may be shown as markup (a subset of HTML): what contacts write must stay text.</summary>
    internal static string EscapeMarkup(string text) => text
        .Replace("&", "&amp;", StringComparison.Ordinal)
        .Replace("<", "&lt;", StringComparison.Ordinal)
        .Replace(">", "&gt;", StringComparison.Ordinal);

    // ---------------------------------------------------------------- launcher badge

    public static async Task SetLauncherCountAsync(string desktopFile, int count)
    {
        Connection? connection = await ConnectAsync().ConfigureAwait(false);
        if (connection is null) return;
        MessageBuffer message;
        using (MessageWriter writer = connection.GetMessageWriter())
        {
            writer.WriteSignalHeader(null, "/com/gabrielechi/nox/launcher", "com.canonical.Unity.LauncherEntry", "Update", "sa{sv}");
            writer.WriteString("application://" + desktopFile);
            ArrayStart properties = writer.WriteDictionaryStart();
            writer.WriteDictionaryEntryStart();
            writer.WriteString("count");
            writer.WriteVariantInt64(count);
            writer.WriteDictionaryEntryStart();
            writer.WriteString("count-visible");
            writer.WriteVariantBool(count > 0);
            writer.WriteDictionaryEnd(properties);
            message = writer.CreateMessage();
        }
        connection.TrySendMessage(message);
    }

    // ---------------------------------------------------------------- file manager

    /// <summary>Asks the file manager to show the file selected. False when no file manager offers it.</summary>
    public static async Task<bool> ShowItemInFileManagerAsync(string path)
    {
        Connection? connection = await ConnectAsync().ConfigureAwait(false);
        if (connection is null) return false;
        MessageBuffer message;
        using (MessageWriter writer = connection.GetMessageWriter())
        {
            writer.WriteMethodCallHeader("org.freedesktop.FileManager1", "/org/freedesktop/FileManager1",
                "org.freedesktop.FileManager1", "ShowItems", "ass", MessageFlags.None);
            writer.WriteArray(new[] { new Uri(path).AbsoluteUri });
            writer.WriteString(string.Empty);
            message = writer.CreateMessage();
        }
        try
        {
            await connection.CallMethodAsync(message).ConfigureAwait(false);
            return true;
        }
        catch (DBusException)
        {
            return false;
        }
    }
}
