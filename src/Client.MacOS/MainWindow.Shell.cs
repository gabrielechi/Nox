using Avalonia.Controls;
using Client.Core;
using Client.Core.Chat;
using Client.Core.Models;
using Client.MacOS.Services;

namespace Client.MacOS;

/// <summary>
/// Window behaviour around the chat: resizable dashboard, closing the window keeps NOX running (Dock and menu bar),
/// notifications, unread badge on the Dock icon.
/// </summary>
public partial class MainWindow
{
    private const double DashboardDefaultWidth = 1080;
    private const double DashboardDefaultHeight = 720 + 34;
    private const double DashboardMinimumWidth = 860;
    private const double DashboardMinimumHeight = 640 + 34;

    // Automated UI tests only: notifications are collected instead of shown.
    internal static Action<string, string>? NotificationSinkForTests { get; set; }

    /// <summary>Dashboard: resizable (green button of the title bar to zoom) down to a size that fits the chat.</summary>
    private void ShowDashboardWindow()
    {
        SizeToContent = SizeToContent.Manual;
        CanResize = true;
        MaxHeight = double.PositiveInfinity;
        MaxWidth = double.PositiveInfinity;
        Avalonia.Platform.Screen? screen = Screens.ScreenFromWindow(this) ?? Screens.Primary;
        double areaWidth = screen is null ? DashboardDefaultWidth : screen.WorkingArea.Width / screen.Scaling - 24;
        double areaHeight = screen is null ? DashboardDefaultHeight : screen.WorkingArea.Height / screen.Scaling - 24;
        MinWidth = Math.Min(DashboardMinimumWidth, areaWidth);
        MinHeight = Math.Min(DashboardMinimumHeight, areaHeight);
        Width = Math.Clamp(DashboardDefaultWidth, MinWidth, Math.Max(MinWidth, areaWidth));
        Height = Math.Clamp(DashboardDefaultHeight, MinHeight, Math.Max(MinHeight, areaHeight));
        SetThemeBrush(this, BackgroundProperty, "NoxWindowBrush");
        if (screen is not null)
            Position = new Avalonia.PixelPoint(
                screen.WorkingArea.X + Math.Max(0, (int)((screen.WorkingArea.Width - Width * screen.Scaling) / 2)),
                screen.WorkingArea.Y + Math.Max(0, (int)((screen.WorkingArea.Height - Height * screen.Scaling) / 2)));
    }

    /// <summary>Sign-in card again: fixed size.</summary>
    private void LeaveDashboardWindow()
    {
        if (WindowState != WindowState.Normal) WindowState = WindowState.Normal;
        CanResize = false;
        MinWidth = 0;
        MinHeight = 0;
    }

    // ------------------------------------------------------------------ background

    /// <summary>
    /// Closing the window while signed in hides it: NOX stays in the Dock and in the menu bar and keeps receiving
    /// messages (if the user wants it). "Quit NOX" (Cmd+Q) quits for real.
    /// </summary>
    protected override void OnClosing(WindowClosingEventArgs e)
    {
        if (!App.IsExiting && _chatSession is not null && LoadSettingsSafely().KeepRunningInBackground)
        {
            e.Cancel = true;
            MediaViewer.Close(); // no video goes on playing in the background
            Hide();
            return;
        }

        if (!App.IsExiting)
            Avalonia.Threading.Dispatcher.UIThread.Post(App.ExitApplication);
        base.OnClosing(e);
    }

    protected override void OnClosed(EventArgs e)
    {
        MediaViewer.Close();
        _ = StopChatAsync();
        base.OnClosed(e);
    }

    /// <summary>Dock icon, menu bar, notification: show the window (on a conversation when given).</summary>
    internal void ShowFromBackground(string? conversation = null)
    {
        if (!IsVisible) Show();
        if (WindowState == WindowState.Minimized) WindowState = WindowState.Normal;
        Activate();
        if (conversation is not null && _chatSession is not null)
        {
            MediaViewer.Close();
            OpenConversation(conversation);
        }
    }

    private ClientAppSettings LoadSettingsSafely()
    {
        try { return _appSettingsService.Load(); }
        catch (Exception ex) when (ex is IOException or UnauthorizedAccessException or System.Text.Json.JsonException)
        {
            return new ClientAppSettings();
        }
    }

    private bool TrySaveSettings(ClientAppSettings settings)
    {
        try
        {
            _appSettingsService.Save(settings);
            return true;
        }
        catch (Exception ex) when (ex is IOException or UnauthorizedAccessException)
        {
            return false;
        }
    }

    // ------------------------------------------------------------------ notifications

    private void NotifyIncoming(IReadOnlyList<(ChatConversation Conversation, ChatMessage Message)> batch)
    {
        ClientAppSettings settings = LoadSettingsSafely();
        if (!settings.ShowNotifications) return;
        var shown = batch.Where(entry => !(IsActive && IsVisible && string.Equals(_openConversation, entry.Conversation.Username, StringComparison.OrdinalIgnoreCase)))
            .ToList();
        if (shown.Count == 0) return;

        var last = shown[^1];
        string sender = last.Conversation.Username;
        int fromSender = shown.Count(entry => string.Equals(entry.Conversation.Username, sender, StringComparison.OrdinalIgnoreCase));
        string title = fromSender > 1 ? Texts.T("ChatNotificationTitleMany", fromSender, sender) : Texts.T("ChatNotificationTitle", sender);
        string text = settings.ShowMessagePreview
            ? last.Message.Kind == ChatMessageKind.File ? "📎 " + last.Message.Attachment?.FileName : last.Message.Text ?? string.Empty
            : Texts.T("ChatNotificationPrivate");
        text = text.ReplaceLineEndings(" ");
        if (NotificationSinkForTests is not null)
            NotificationSinkForTests(title, text);
        else
            MacNotifications.Show(title, text, settings.NotificationSound);
    }

    private void UpdateUnreadBadge()
    {
        int unread = _chatSession?.Store.Conversations.Sum(conversation => conversation.UnreadCount) ?? 0;
        MacNotifications.SetDockBadge(unread);
        App.UpdateTrayTooltip(unread == 0 ? "NOX" : Texts.T("ChatUnreadTooltip", unread));
    }
}
