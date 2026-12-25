using Avalonia.Interactivity;
using Avalonia.Media;
using Avalonia.Platform.Storage;
using Client.Core;
using Client.Core.Chat;
using Client.Core.Models;

namespace Client.MacOS;

/// <summary>Settings page: chat archive (path, show in Finder, export, import), notifications, background; photos and videos in MainWindow.Media.cs.</summary>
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
        OpenChatFolderButton.IsEnabled = ExportChatButton.IsEnabled = ImportChatButton.IsEnabled = store is not null;
        if (store is null)
        {
            // An archive that does not open can still be shown in its folder and set aside from here.
            OpenChatFolderButton.IsEnabled = _blockedChatArchive is not null;
            ChatArchivePathBox.Text = _blockedChatArchive ?? string.Empty;
            ChatArchiveStats.Text = _blockedChatArchive is null ? string.Empty : Texts.T("ChatArchiveBlockedTitle");
            return;
        }
        ChatArchivePathBox.Text = store.FilePath;
        ChatArchiveStats.Text = Texts.T("ChatArchiveStats", ChatFormat.FileSize(store.FileSize), store.Conversations.Count, store.MessageCount);
    }

    private void NotificationSetting_Changed(object? sender, RoutedEventArgs e)
    {
        if (_loadingSettings || ShowNotificationsCheckBox is null || KeepRunningCheckBox is null) return;
        ClientAppSettings settings = LoadSettingsSafely();
        settings.ShowNotifications = ShowNotificationsCheckBox.IsChecked == true;
        settings.ShowMessagePreview = ShowPreviewCheckBox.IsChecked == true;
        settings.NotificationSound = NotificationSoundCheckBox.IsChecked == true;
        settings.KeepRunningInBackground = KeepRunningCheckBox.IsChecked == true;
        ShowPreviewCheckBox.IsEnabled = NotificationSoundCheckBox.IsEnabled = settings.ShowNotifications;
        if (!TrySaveSettings(settings))
            SetArchiveStatus(Texts.T("CannotSaveLanguage"), error: true);
    }

    private void OpenChatFolderButton_Click(object? sender, RoutedEventArgs e)
    {
        string? path = _chatSession?.Store.FilePath ?? _blockedChatArchive;
        if (path is not null) ShowInFinder(path);
    }

    private async void ExportChatButton_Click(object? sender, RoutedEventArgs e)
    {
        if (_chatSession is null) return;
        IStorageFile? file = await StorageProvider.SaveFilePickerAsync(new FilePickerSaveOptions
        {
            Title = Texts.T("ChatExport"),
            SuggestedFileName = Path.GetFileName(_chatSession.Store.FilePath),
            DefaultExtension = ChatStore.FileExtension,
            FileTypeChoices = [new FilePickerFileType(Texts.T("ChatArchiveFilter")) { Patterns = ["*" + ChatStore.FileExtension] }]
        });
        if (file?.TryGetLocalPath() is not { } path || _chatSession is null) return;
        try
        {
            _chatSession.Store.ExportTo(path);
            SetArchiveStatus(Texts.T("ChatExportDone", path), error: false);
        }
        catch (Exception ex) when (ex is IOException or UnauthorizedAccessException)
        {
            SetArchiveStatus(GetUserFacingError(ex), error: true);
        }
    }

    private async void ImportChatButton_Click(object? sender, RoutedEventArgs e)
    {
        if (_chatSession is null) return;
        IReadOnlyList<IStorageFile> files = await StorageProvider.OpenFilePickerAsync(new FilePickerOpenOptions
        {
            Title = Texts.T("ChatImport"),
            FileTypeFilter = [new FilePickerFileType(Texts.T("ChatArchiveFilter")) { Patterns = ["*" + ChatStore.FileExtension] }]
        });
        if (files.Count > 0 && files[0].TryGetLocalPath() is { } path)
            ImportChatArchive(path);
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
        catch (Exception ex) when (ex is ChatStoreKeyException or ChatStoreFormatException)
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
        SetThemeBrush(ChatArchiveStatus, Avalonia.Controls.TextBlock.ForegroundProperty, error ? "NoxErrorTextBrush" : "NoxAccentInkBrush");
        ChatArchiveStatus.Text = text;
    }
}
