using Avalonia.Controls;
using Avalonia.Controls.Shapes;
using Avalonia.Input;
using Avalonia.Interactivity;
using Avalonia.Media;
using Avalonia.Threading;
using Client.Core;
using Client.Core.Chat;

namespace Client.MacOS;

/// <summary>
/// The fingerprint check inside the conversation, as on Windows: a card in place of the composer, with the
/// fingerprint (last 4 characters hidden) and a box for the 4 characters read out by the contact. It ends when they
/// match, when it is cancelled, or when another conversation or page is opened.
/// </summary>
public partial class MainWindow
{
    private const int FingerprintCheckGroupsPerRow = 8;

    private TaskCompletionSource<bool>? _fingerprintCheck;
    private string? _fingerprintCheckUser;
    private string _fingerprintCheckSuffix = string.Empty;
    // A contact without a conversation yet (new chat): the page shows only its header, and Cancel goes back.
    private bool _fingerprintCheckIsPreview;
    private string? _fingerprintCheckReturnTo;

    private bool IsFingerprintCheckOpen => _fingerprintCheck is not null;

    /// <summary>Shows the check in the conversation with <paramref name="username"/> and waits for its end.</summary>
    /// <returns>True when the 4 characters typed match the end of <paramref name="formattedFingerprint"/>.</returns>
    private Task<bool> CheckFingerprintInChatAsync(
        string username,
        string heading,
        string message,
        string formattedFingerprint,
        bool isWarning)
    {
        EndFingerprintCheck(verified: false);
        string? returnTo = _openConversation;
        bool preview = _chatSession?.Store.Find(username) is null;
        if (preview)
            ShowConversationPreview(username, formattedFingerprint);
        else if (!IsOpen(username))
            OpenConversation(username);

        var completion = new TaskCompletionSource<bool>(TaskCreationOptions.RunContinuationsAsynchronously);
        _fingerprintCheck = completion;
        _fingerprintCheckUser = username;
        _fingerprintCheckIsPreview = preview;
        _fingerprintCheckReturnTo = returnTo;
        _fingerprintCheckSuffix = formattedFingerprint.Replace(" ", string.Empty)[^4..];

        string masked = formattedFingerprint[..^4] + "****";
        FingerprintCheckValue.Text = string.Join(Environment.NewLine,
            masked.Split(' ', StringSplitOptions.RemoveEmptyEntries)
                .Chunk(FingerprintCheckGroupsPerRow)
                .Select(row => string.Join(" ", row)));
        FingerprintCheckHeading.Text = heading;
        FingerprintCheckMessage.Text = message;
        string tone = isWarning ? "NoxErrorTextBrush" : "NoxAccentInkBrush";
        SetThemeBrush(FingerprintCheckHeading, TextBlock.ForegroundProperty, tone);
        SetThemeBrush(FingerprintCheckIcon, Shape.StrokeProperty, tone);
        SetThemeBrush(FingerprintCheckCard, Border.BorderBrushProperty, isWarning ? "NoxDangerBrush" : "NoxAccentBrush");
        if (this.TryFindResource(isWarning ? "NoxIconAlert" : "NoxIconFingerprint", out object? icon) && icon is Geometry geometry)
            FingerprintCheckIcon.Data = geometry;
        FingerprintCheckSuffixBox.Text = string.Empty;
        FingerprintCheckError.IsVisible = false;

        IdentityChangedBanner.IsVisible = false;
        NewContactBanner.IsVisible = false;
        ComposerArea.IsVisible = false;
        FingerprintCheckPanel.IsVisible = true;
        Dispatcher.UIThread.Post(() => FingerprintCheckSuffixBox.Focus(), DispatcherPriority.Loaded);
        return completion.Task;
    }

    /// <summary>Closes the check, if one is open, and gives its result to whoever is waiting.</summary>
    private void EndFingerprintCheck(bool verified)
    {
        TaskCompletionSource<bool>? completion = _fingerprintCheck;
        if (completion is null) return;
        _fingerprintCheck = null;
        _fingerprintCheckUser = null;
        FingerprintCheckPanel.IsVisible = false;
        ComposerArea.IsVisible = true;
        if (_openConversation is not null) UpdateConversationHeader();
        completion.TrySetResult(verified);
    }

    /// <summary>A conversation that does not exist yet: header and empty page, nothing stored.</summary>
    private void ShowConversationPreview(string username, string fingerprint)
    {
        CloseConversation();
        ChatHeaderName.Text = username;
        ChatHeaderInitials.Text = ChatFormat.Initials(username);
        ChatHeaderAvatar.Background = new SolidColorBrush(Color.Parse(ChatFormat.AvatarColor(username, fingerprint)));
        ChatVerificationText.Text = Texts.T("ChatNotVerified");
        SetThemeBrush(ChatVerificationText, TextBlock.ForegroundProperty, "NoxWarningBrush");
        SetThemeBrush(ChatVerificationIcon, Shape.StrokeProperty, "NoxWarningBrush");
        ChatVerificationButton.IsEnabled = false;
        ChatInfoBanner.IsVisible = false;
        NewMessagesButton.IsVisible = false;
        ChatEmptyState.IsVisible = true;
        ChatEmptyText.Text = Texts.T("ChatEmpty", username);
        SelectPage(5);
    }

    private void FingerprintCheckConfirm_Click(object? sender, RoutedEventArgs e)
    {
        if (!IsFingerprintCheckOpen) return;
        if (!string.Equals((FingerprintCheckSuffixBox.Text ?? string.Empty).Trim(), _fingerprintCheckSuffix, StringComparison.OrdinalIgnoreCase))
        {
            FingerprintCheckError.IsVisible = true;
            FingerprintCheckSuffixBox.Focus();
            FingerprintCheckSuffixBox.SelectAll();
            return;
        }
        EndFingerprintCheck(verified: true);
    }

    private void FingerprintCheckCancel_Click(object? sender, RoutedEventArgs e)
    {
        if (!IsFingerprintCheckOpen) return;
        bool preview = _fingerprintCheckIsPreview;
        string? returnTo = _fingerprintCheckReturnTo;
        EndFingerprintCheck(verified: false);
        if (!preview) return;
        if (returnTo is not null && _chatSession?.Store.Find(returnTo) is not null)
            OpenConversation(returnTo);
        else
            SelectPage(0);
    }

    private void FingerprintCheckSuffixBox_TextChanged(object? sender, TextChangedEventArgs e) =>
        FingerprintCheckError.IsVisible = false;

    private void FingerprintCheckPanel_KeyDown(object? sender, KeyEventArgs e)
    {
        if (e.Key == Key.Enter && ReferenceEquals(e.Source, FingerprintCheckSuffixBox))
        {
            FingerprintCheckConfirm_Click(sender, e);
            e.Handled = true;
        }
        else if (e.Key == Key.Escape)
        {
            FingerprintCheckCancel_Click(sender, e);
            e.Handled = true;
        }
    }
}
