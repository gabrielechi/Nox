using Client.Core.Chat;
using Client.Core.Models;
using System.Diagnostics;
using System.IO;
using System.Windows;

namespace Client.Windows;

/// <summary>
/// Photos and videos of the chat: downloaded into NOX's media folder (by themselves, if the user wants it, or with a
/// click), opened in the viewer; their card in the settings.
/// </summary>
public partial class MainWindow
{
    private void InitializeMedia() =>
        MediaViewer.SaveFolder = () => UseDefaultDownloadDirectoryCheckBox.IsChecked == true ? GetDefaultDownloadDirectoryFromTextBox() : null;

    /// <summary>Opens the viewer on the files of this message; the arrows go through the whole conversation.</summary>
    private void OpenMedia(ChatBubble bubble)
    {
        if (_chatSession is null || _openConversation is null || _chatSession.Store.Find(_openConversation) is not { } conversation) return;
        List<ChatMediaItem> items = ChatMedia.Gallery(conversation, _chatSession.Service.Media);
        int index = items.FindIndex(item => item.Message.LocalId == bubble.LocalId);
        if (index < 0)
        {
            ComposerStatusFor(Texts.T("ChatFileNoLongerOnDevice"));
            return;
        }
        MediaViewer.Open(_chatSession.Service.Media, items, index);
    }

    private async Task DownloadMediaAsync(ChatBubble bubble)
    {
        if (_chatSession is null || _chatSession.Service.IsDownloading(bubble.LocalId)) return;
        try
        {
            await _chatSession.Service.DownloadMediaAsync(bubble.LocalId);
        }
        catch (System.Security.Cryptography.AuthenticationTagMismatchException)
        {
            ShowDataTamperingWarning(removedFromServer: true);
        }
        catch (Exception ex)
        {
            ComposerStatusFor(GetUserFacingError(ex));
        }
    }

    /// <summary>A download started or ended, also one NOX started by itself: the bubble shows it.</summary>
    private void OnDownloadStateChanged(ChatConversation conversation, ChatMessage message)
    {
        if (!IsOpen(conversation.Username)) return;
        if (_bubbles.FirstOrDefault(candidate => candidate.LocalId == message.LocalId) is { } bubble)
            ShowDownloadState(bubble, message);
        UpdateTransferTimer();
    }

    private void ShowDownloadState(ChatBubble bubble, ChatMessage message)
    {
        if (_chatSession is null || !bubble.IsFile || bubble.IsOutgoing) return;
        if (_chatSession.Service.IsDownloading(message.LocalId))
        {
            if (bubble.IsTransferring) return;
            bubble.AttachmentState = BubbleAttachmentState.Transferring;
            bubble.Progress = 0;
        }
        else if (bubble.IsTransferring)
        {
            bubble.AttachmentState = BubbleAttachmentState.None;
            bubble.Update(message);
        }
    }

    /// <summary>Bubbles just built: the downloads that were already in progress.</summary>
    private void ShowDownloadsInProgress()
    {
        if (_chatSession is null) return;
        foreach (ChatBubble bubble in _bubbles)
            if (bubble.CanDownload && _chatSession.Service.IsDownloading(bubble.LocalId) && _chatSession.Store.FindMessage(bubble.LocalId) is { } message)
                ShowDownloadState(bubble, message);
    }

    // ------------------------------------------------------------------ settings

    private void UpdateMediaCard(ClientAppSettings settings)
    {
        AutoDownloadMediaCheckBox.IsChecked = settings.AutoDownloadMedia;
        ChatMediaStore? media = _chatSession?.Service.Media;
        OpenMediaFolderButton.IsEnabled = media is not null;
        MediaFolderPathBox.Text = media?.DirectoryPath ?? string.Empty;
        (int files, long bytes) = media?.Usage() ?? default;
        MediaFolderStats.Text = media is null ? string.Empty : Texts.T("MediaStats", ChatFormat.FileSize(bytes), files);
    }

    private void AutoDownloadMedia_Changed(object sender, RoutedEventArgs e)
    {
        if (_loadingSettings || !IsLoaded) return;
        ClientAppSettings settings = LoadSettingsSafely();
        settings.AutoDownloadMedia = AutoDownloadMediaCheckBox.IsChecked == true;
        if (!TrySaveSettings(settings))
            SetArchiveStatus(Texts.T("CannotSaveLanguage"), error: true);
        _chatSession?.SetAutoDownloadMedia(settings.AutoDownloadMedia);
    }

    private void OpenMediaFolderButton_Click(object sender, RoutedEventArgs e)
    {
        if (_chatSession?.Service.Media.DirectoryPath is not { } folder) return;
        try
        {
            Directory.CreateDirectory(folder);
            Process.Start("explorer.exe", $"\"{folder}\"");
        }
        catch (Exception ex) when (ex is System.ComponentModel.Win32Exception or IOException or UnauthorizedAccessException) { }
    }
}
