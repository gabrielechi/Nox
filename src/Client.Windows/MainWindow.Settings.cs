using Client.Core.Chat;
using Client.Core.Models;
using Microsoft.Win32;
using System.Diagnostics;
using System.IO;
using System.Windows;
using System.Windows.Media;

namespace Client.Windows;

/// <summary>Settings page: chat archive (path, open folder, export, import), notifications, background; photos and videos in MainWindow.Media.cs.</summary>
public partial class MainWindow
{
    private bool _loadingSettings;

    private void UpdateSettingsPage()
    {
        _loadingSettings = true;
        try
        {
            ClientAppSettings settings = LoadSettingsSafely();
            ShowNotificationsCheckBox.IsChecked = settings.ShowNotifications;
            ShowPreviewCheckBox.IsChecked = settings.ShowMessagePreview;
            ShowPreviewCheckBox.IsEnabled = NotificationSoundCheckBox.IsEnabled = settings.ShowNotifications;
            NotificationSoundCheckBox.IsChecked = settings.NotificationSound;
            KeepRunningCheckBox.IsChecked = settings.KeepRunningInBackground;
            UpdateMediaCard(settings);
        }
        finally
        {
            _loadingSettings = false;
        }

        UpdateSavedPasswordCard();
        ChatStore? store = _chatSession?.Store;
        bool available = store is not null;
        OpenChatFolderButton.IsEnabled = ExportChatButton.IsEnabled = ImportChatButton.IsEnabled = available;
        if (store is null)
        {
            // An archive that does not open can still be shown in its folder and set aside from here.
            OpenChatFolderButton.IsEnabled = _blockedChatArchive is not null;
            ChatArchivePathBox.Text = _blockedChatArchive ?? string.Empty;
            ChatArchiveStats.Text = _blockedChatArchive is null ? string.Empty : Texts.T("ChatArchiveBlockedTitle");
            return;
        }

        ChatArchivePathBox.Text = store.FilePath;
        int conversations = store.Conversations.Count;
        ChatArchiveStats.Text = Texts.T("ChatArchiveStats", ChatFormat.FileSize(store.FileSize), conversations, store.MessageCount);
    }

    private void NotificationSetting_Changed(object sender, RoutedEventArgs e)
    {
        if (_loadingSettings || !IsLoaded) return;
        ClientAppSettings settings = LoadSettingsSafely();
        settings.ShowNotifications = ShowNotificationsCheckBox.IsChecked == true;
        settings.ShowMessagePreview = ShowPreviewCheckBox.IsChecked == true;
        settings.NotificationSound = NotificationSoundCheckBox.IsChecked == true;
        settings.KeepRunningInBackground = KeepRunningCheckBox.IsChecked == true;
        ShowPreviewCheckBox.IsEnabled = NotificationSoundCheckBox.IsEnabled = settings.ShowNotifications;
        if (!TrySaveSettings(settings))
            SetArchiveStatus(Texts.T("CannotSaveLanguage"), error: true);
    }

    private void OpenChatFolderButton_Click(object sender, RoutedEventArgs e)
    {
        string? path = _chatSession?.Store.FilePath ?? _blockedChatArchive;
        if (path is not null) ShowInExplorer(path);
    }

    private void ExportChatButton_Click(object sender, RoutedEventArgs e)
    {
        if (_chatSession is null) return;
        var dialog = new SaveFileDialog
        {
            Title = Texts.T("ChatExport"),
            FileName = Path.GetFileName(_chatSession.Store.FilePath),
            DefaultExt = ChatStore.FileExtension,
            Filter = Texts.T("ChatArchiveFilter") + "|*" + ChatStore.FileExtension
        };
        if (dialog.ShowDialog(this) != true) return;
        try
        {
            _chatSession.Store.ExportTo(dialog.FileName);
            SetArchiveStatus(Texts.T("ChatExportDone", dialog.FileName), error: false);
        }
        catch (Exception ex) when (ex is IOException or UnauthorizedAccessException)
        {
            SetArchiveStatus(GetUserFacingError(ex), error: true);
        }
    }

    private void ImportChatButton_Click(object sender, RoutedEventArgs e)
    {
        if (_chatSession is null) return;
        var dialog = new OpenFileDialog
        {
            Title = Texts.T("ChatImport"),
            Filter = Texts.T("ChatArchiveFilter") + "|*" + ChatStore.FileExtension
        };
        if (dialog.ShowDialog(this) != true) return;
        ImportChatArchive(dialog.FileName);
    }

    internal void ImportChatArchive(string path)
    {
        if (_chatSession is null) return;
        try
        {
            ChatImportResult result = _chatSession.Store.Import(path);
            SetArchiveStatus(Texts.T("ChatImportDone", result.Conversations, result.Messages, result.BackupPath), error: false);
            RefreshConversationList();
            if (_openConversation is not null) OpenConversation(_openConversation);
        }
        catch (ChatStoreKeyException ex)
        {
            SetArchiveStatus(ex.Message, error: true);
        }
        catch (ChatStoreFormatException ex)
        {
            SetArchiveStatus(ex.Message, error: true);
        }
        catch (Exception ex) when (ex is IOException or UnauthorizedAccessException)
        {
            SetArchiveStatus(GetUserFacingError(ex), error: true);
        }
        UpdateSettingsPage();
    }

    private void SetArchiveStatus(string text, bool error)
    {
        ChatArchiveStatus.SetResourceReference(System.Windows.Controls.TextBlock.ForegroundProperty, error ? "NoxErrorTextBrush" : "NoxAccentInkBrush");
        ChatArchiveStatus.Text = text;
    }
}
