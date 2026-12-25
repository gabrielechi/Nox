using Client.Core.Chat;
using Client.Core.Models;
using System.ComponentModel;
using System.Globalization;
using System.Runtime.InteropServices;
using System.Windows;
using System.Windows.Interop;
using System.Windows.Media;
using System.Windows.Media.Imaging;
using System.Windows.Shell;

namespace Client.Windows;

/// <summary>
/// Window behaviour around the chat: the dashboard can be resized and maximized, closing the window can keep NOX
/// running in the notification area, notifications, the unread badge on the taskbar and in the tray tooltip.
/// </summary>
public partial class MainWindow
{
    private const double DashboardDefaultWidth = 1080;
    private const double DashboardDefaultHeight = 720;
    private const double DashboardMinimumWidth = 860;
    private const double DashboardMinimumHeight = 640;
    private bool _dashboardResizable;
    private int _shownUnread = -1;

    // Automated UI tests only: notifications are collected instead of shown, and "keep running" works without a tray.
    internal static Action<string, string>? NotificationSinkForTests { get; set; }
    internal static bool BackgroundAvailableForTests { get; set; }

    private static bool CanRunInBackground => App.Tray is not null || BackgroundAvailableForTests;

    /// <summary>Dashboard: resizable (down to a minimum that fits the chat) and maximizable.</summary>
    private void ShowDashboardWindow()
    {
        StopAuthWindowAnimation();
        if (WindowState != WindowState.Normal) WindowState = WindowState.Normal;
        _designWidth = 0;
        _dashboardResizable = true;
        SizeToContent = SizeToContent.Manual;
        ResizeMode = ResizeMode.CanResize;
        if (WindowChrome.GetWindowChrome(this) is { } chrome)
            chrome.ResizeBorderThickness = new Thickness(6);

        Rect work = Views.WindowLayout.WorkBounds(this);
        MaxWidth = double.PositiveInfinity;
        MaxHeight = double.PositiveInfinity;
        UpdateDashboardBounds(work.Size);
        Width = Math.Clamp(DashboardDefaultWidth, MinWidth, Math.Max(MinWidth, work.Width - WindowScreenPadding));
        Height = Math.Clamp(DashboardDefaultHeight, MinHeight, Math.Max(MinHeight, work.Height - WindowScreenPadding));
        Left = work.Left + Math.Max(0, (work.Width - Width) / 2);
        Top = work.Top + Math.Max(0, (work.Height - Height) / 2);
        Dispatcher.InvokeAsync(() => Views.WindowLayout.KeepOnMonitor(this), System.Windows.Threading.DispatcherPriority.Loaded);
    }

    /// <summary>Back to the sign-in card: fixed size again.</summary>
    private void LeaveDashboardWindow()
    {
        _dashboardResizable = false;
        if (WindowState != WindowState.Normal) WindowState = WindowState.Normal;
        if (WindowChrome.GetWindowChrome(this) is { } chrome)
            chrome.ResizeBorderThickness = new Thickness(0);
    }

    private void UpdateDashboardBounds(Size area)
    {
        MinWidth = Math.Min(DashboardMinimumWidth, Math.Max(1, area.Width - WindowScreenPadding));
        MinHeight = Math.Min(DashboardMinimumHeight, Math.Max(1, area.Height - WindowScreenPadding));
    }

    private void MaximizeWindow_Click(object sender, RoutedEventArgs e)
    {
        if (!_dashboardResizable) return;
        WindowState = WindowState == WindowState.Maximized ? WindowState.Normal : WindowState.Maximized;
    }

    /// <summary>
    /// Maximized, the window covers exactly the work area of the monitor (see WM_GETMINMAXINFO in the window hook):
    /// only the caption button changes.
    /// </summary>
    private void UpdateMaximizedLayout()
    {
        bool maximized = WindowState == WindowState.Maximized;
        WindowRoot.Margin = new Thickness(0);

        MaximizeGlyph.Data = Geometry.Parse(maximized
            ? "M2.5,0.5 H9.5 V7.5 M0.5,2.5 H7.5 V9.5 H0.5 Z"
            : "M0.5,0.5 H9.5 V9.5 H0.5 Z");
        MaximizeWindowButton.SetResourceReference(System.Windows.Controls.ToolTipService.ToolTipProperty,
            maximized ? "NoxText.Restore" : "NoxText.Maximize");
    }


    // ------------------------------------------------------------------ background

    /// <summary>
    /// Closing the window while signed in keeps NOX running in the notification area (if the user wants it): chat
    /// messages keep arriving and are notified. Signed out, or with the option off, NOX exits.
    /// </summary>
    protected override void OnClosing(CancelEventArgs e)
    {
        if (!App.IsExiting && CanRunInBackground && _chatSession is not null && LoadSettingsSafely().KeepRunningInBackground)
        {
            e.Cancel = true;
            MediaViewer.Close(); // no video goes on playing in the background
            Hide();
            ShowBackgroundNoticeOnce();
            return;
        }

        if (!App.IsExiting)
        {
            // Last window closed for real: exit NOX (the application stays alive only on purpose).
            Dispatcher.BeginInvoke(App.ExitApplication);
        }
        base.OnClosing(e);
    }

    protected override void OnClosed(EventArgs e)
    {
        MediaViewer.Close(exiting: true);
        _ = StopChatAsync();
        base.OnClosed(e);
    }

    private void ShowBackgroundNoticeOnce()
    {
        ClientAppSettings settings = LoadSettingsSafely();
        if (settings.BackgroundNoticeShown) return;
        App.Tray?.ShowBalloon("NOX", Texts.T("NoxStillRunning"), sound: false, tag: null);
        settings.BackgroundNoticeShown = true;
        TrySaveSettings(settings);
    }

    /// <summary>Tray icon, notification, second start of NOX: show the window (on a conversation when given).</summary>
    internal void ShowFromBackground(string? conversation = null)
    {
        if (!IsVisible) Show();
        if (WindowState == WindowState.Minimized) WindowState = WindowState.Normal;
        Activate();
        Topmost = true;  // bring it in front of the other windows, then behave normally
        Topmost = false;
        Focus();
        if (conversation is not null && _chatSession is not null)
        {
            MediaViewer.Close();
            OpenConversation(conversation);
        }
    }

    private ClientAppSettings LoadSettingsSafely()
    {
        try { return _appSettingsService.Load(); }
        catch (Exception ex) when (ex is System.IO.IOException or UnauthorizedAccessException or System.Text.Json.JsonException)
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
        catch (Exception ex) when (ex is System.IO.IOException or UnauthorizedAccessException)
        {
            return false;
        }
    }

    // ------------------------------------------------------------------ notifications

    /// <summary>
    /// New messages: a system notification unless the user is looking at that conversation. The text is shown only
    /// when the user asked for previews (default: "New message from …").
    /// </summary>
    private void NotifyIncoming(IReadOnlyList<(ChatConversation Conversation, ChatMessage Message)> batch)
    {
        ClientAppSettings settings = LoadSettingsSafely();
        if (!settings.ShowNotifications || (App.Tray is null && NotificationSinkForTests is null)) return;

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
        if (NotificationSinkForTests is not null)
            NotificationSinkForTests(title, text.ReplaceLineEndings(" "));
        else
            App.Tray?.ShowBalloon(title, text.ReplaceLineEndings(" "), settings.NotificationSound, sender);
    }

    /// <summary>Unread messages: number on the taskbar button and in the tooltip of the tray icon.</summary>
    private void UpdateUnreadBadge()
    {
        int unread = _chatSession?.Store.Conversations.Sum(conversation => conversation.UnreadCount) ?? 0;
        if (unread == _shownUnread) return;
        _shownUnread = unread;

        if (App.Tray is not null)
            App.Tray.Tooltip = unread == 0 ? "NOX" : Texts.T("ChatUnreadTooltip", unread);

        TaskbarItemInfo ??= new TaskbarItemInfo();
        TaskbarItemInfo.Overlay = unread == 0 ? null : CreateBadge(unread);
        TaskbarItemInfo.Description = unread == 0 ? "NOX" : Texts.T("ChatUnreadTooltip", unread);
    }

    private static ImageSource CreateBadge(int count)
    {
        string text = count > 99 ? "99+" : count.ToString(CultureInfo.InvariantCulture);
        var visual = new DrawingVisual();
        using (DrawingContext context = visual.RenderOpen())
        {
            context.DrawEllipse(new SolidColorBrush(Color.FromRgb(0x4A, 0xDE, 0x9A)), null, new Point(16, 16), 16, 16);
            var formatted = new FormattedText(text, CultureInfo.InvariantCulture, FlowDirection.LeftToRight,
                new Typeface(new FontFamily("Segoe UI"), FontStyles.Normal, FontWeights.Bold, FontStretches.Normal),
                text.Length > 2 ? 12 : 17, new SolidColorBrush(Color.FromRgb(0x07, 0x13, 0x0D)), 1.0);
            context.DrawText(formatted, new Point(16 - formatted.Width / 2, 16 - formatted.Height / 2));
        }
        var bitmap = new RenderTargetBitmap(32, 32, 96, 96, PixelFormats.Pbgra32);
        bitmap.Render(visual);
        bitmap.Freeze();
        return bitmap;
    }
}
