using Client.Core.Chat;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Input;
using System.Windows.Media;
using System.Windows.Threading;

namespace Client.Windows;

/// <summary>
/// The fingerprint check inside the conversation: a card in place of the composer, with the fingerprint (last 4
/// characters hidden) and a box for the 4 characters read out by the contact. It ends when they match, when it is
/// cancelled, or when another conversation is opened.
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
        FingerprintCheckHeading.SetResourceReference(TextBlock.ForegroundProperty, tone);
        FingerprintCheckIcon.SetResourceReference(System.Windows.Shapes.Shape.StrokeProperty, tone);
        FingerprintCheckIcon.SetResourceReference(System.Windows.Shapes.Path.DataProperty, isWarning ? "NoxIconAlert" : "NoxIconFingerprint");
        FingerprintCheckCard.SetResourceReference(Border.BorderBrushProperty, isWarning ? "NoxDangerBrush" : "NoxAccentBrush");
        FingerprintCheckSuffixBox.Text = string.Empty;
        FingerprintCheckError.Visibility = Visibility.Collapsed;

        IdentityChangedBanner.Visibility = Visibility.Collapsed;
        NewContactBanner.Visibility = Visibility.Collapsed;
        ComposerArea.Visibility = Visibility.Collapsed;
        FingerprintCheckPanel.Visibility = Visibility.Visible;
        Dispatcher.BeginInvoke(DispatcherPriority.Loaded, () => FingerprintCheckSuffixBox.Focus());
        return completion.Task;
    }

    /// <summary>Closes the check, if one is open, and gives its result to whoever is waiting.</summary>
    private void EndFingerprintCheck(bool verified)
    {
        TaskCompletionSource<bool>? completion = _fingerprintCheck;
        if (completion is null) return;
        _fingerprintCheck = null;
        _fingerprintCheckUser = null;
        FingerprintCheckPanel.Visibility = Visibility.Collapsed;
        ComposerArea.Visibility = Visibility.Visible;
        if (_openConversation is not null) UpdateConversationHeader();
        completion.TrySetResult(verified);
    }

    /// <summary>A conversation that does not exist yet: header and empty page, nothing stored.</summary>
    private void ShowConversationPreview(string username, string fingerprint)
    {
        CloseConversation();
        ChatHeaderName.Text = username;
        ChatHeaderInitials.Text = ChatFormat.Initials(username);
        ChatHeaderAvatar.Background = (Brush)new BrushConverter().ConvertFromString(ChatFormat.AvatarColor(username, fingerprint))!;
        ChatVerificationText.Text = Texts.T("ChatNotVerified");
        ChatVerificationText.SetResourceReference(TextBlock.ForegroundProperty, "NoxWarningBrush");
        ChatVerificationIcon.SetResourceReference(System.Windows.Shapes.Shape.StrokeProperty, "NoxWarningBrush");
        ChatVerificationButton.IsEnabled = false;
        ChatInfoBanner.Visibility = Visibility.Collapsed;
        NewMessagesButton.Visibility = Visibility.Collapsed;
        ChatEmptyState.Visibility = Visibility.Visible;
        ChatEmptyText.Text = Texts.T("ChatEmpty", username);
        WorkspaceTabs.SelectedItem = ChatTab;
    }

    private void FingerprintCheckConfirm_Click(object sender, RoutedEventArgs e)
    {
        if (!IsFingerprintCheckOpen) return;
        if (!string.Equals(FingerprintCheckSuffixBox.Text.Trim(), _fingerprintCheckSuffix, StringComparison.OrdinalIgnoreCase))
        {
            FingerprintCheckError.Visibility = Visibility.Visible;
            FingerprintCheckSuffixBox.Focus();
            FingerprintCheckSuffixBox.SelectAll();
            return;
        }
        EndFingerprintCheck(verified: true);
    }

    private void FingerprintCheckCancel_Click(object sender, RoutedEventArgs e)
    {
        if (!IsFingerprintCheckOpen) return;
        bool preview = _fingerprintCheckIsPreview;
        string? returnTo = _fingerprintCheckReturnTo;
        EndFingerprintCheck(verified: false);
        if (!preview) return;
        if (returnTo is not null && _chatSession?.Store.Find(returnTo) is not null)
            OpenConversation(returnTo);
        else
            ShowHome();
    }

    private void FingerprintCheckSuffixBox_TextChanged(object sender, TextChangedEventArgs e) =>
        FingerprintCheckError.Visibility = Visibility.Collapsed;

    private void FingerprintCheckPanel_PreviewKeyDown(object sender, KeyEventArgs e)
    {
        if (e.Key == Key.Enter && e.OriginalSource == FingerprintCheckSuffixBox)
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
