using System.Collections.ObjectModel;
using System.Diagnostics;
using Avalonia;
using Avalonia.Controls;
using Avalonia.Input;
using Avalonia.Interactivity;
using Avalonia.Layout;
using Avalonia.Media;
using Avalonia.Platform.Storage;
using Avalonia.Threading;
using Avalonia.VisualTree;
using Client.Core;
using Client.Core.Chat;
using Client.Core.Models;
using Client.Core.Services;
using Shared.DTO.X3DH;

namespace Client.MacOS;

/// <summary>
/// The chat, same design and behaviour as the Windows client: conversation list in the sidebar, one conversation
/// (bubbles, attachments, banners, composer), "New chat". Cryptography, storage and network are in Client.Core.
/// </summary>
public partial class MainWindow
{
    /// <summary>Folder of the chat archives (tests): null = the usual one, next to settings.json.</summary>
    internal static string? ChatBaseDirectoryOverride { get; set; }

    private VaultSession? _vaultSession;
    private ChatSession? _chatSession;
    private readonly ObservableCollection<ConversationItem> _conversationItems = [];
    private readonly ObservableCollection<ConversationItem> _visibleConversations = [];
    private readonly ObservableCollection<ChatBubble> _bubbles = [];
    private readonly DispatcherTimer _chatProgressTimer = new() { Interval = TimeSpan.FromMilliseconds(200) };
    private string? _openConversation;
    private bool _suppressConversationSelection;
    private bool _chatUiReady;
    private bool _conversationListRefreshQueued;
    private bool _composerStatusIsLength;
    private ChatUnavailableReason? _chatUnavailable;
    private readonly HashSet<string> _outdatedRecipients = new(StringComparer.OrdinalIgnoreCase);
    // Local archive that does not open with this account's keys, and the password to start the chat again once the
    // user sets it aside. Both are null while the chat works.
    private string? _blockedChatArchive;
    private string? _chatRetryPassword;
    // The message list was filled with another conversation and is not yet scrolled to its last message: it stays
    // transparent meanwhile (see ShowMessages).
    private bool _messagesAwaitPosition;
    private bool _messagesPositionQueued;
    private int _messagesPositionAttempts;

    private void InitializeChatUi()
    {
        if (_chatUiReady) return;
        _chatUiReady = true;
        ConversationListBox.ItemsSource = _visibleConversations;
        ConversationListBox.SelectionChanged += ConversationListBox_SelectionChanged;
        ChatSearchBox.TextChanged += (_, _) => ApplyConversationFilter();
        NewChatUsernameBox.TextChanged += NewChatUsernameBox_TextChanged;
        NewChatUsernameBox.AddHandler(KeyDownEvent, NewChatUsernameBox_KeyDown, RoutingStrategies.Tunnel);
        ChatMessagesList.ItemsSource = _bubbles;
        ChatMessagesList.AddHandler(Button.ClickEvent, ChatMessagesList_ButtonClick);
        // Bubbles up to about 72% of the conversation column (at most 980 px wide, see ListBox.messages).
        ChatMessagesList.SizeChanged += (_, e) => ChatMessagesList.Tag = Math.Clamp(Math.Min(e.NewSize.Width - 48, 980) * 0.72, 240, 640);
        ChatMessagesList.Tag = 520.0;
        ChatMessagesList.LayoutUpdated += ChatMessagesList_LayoutUpdated;
        InitializeMedia();
        ComposerTextBox.AddHandler(KeyDownEvent, ComposerTextBox_KeyDown, RoutingStrategies.Tunnel);
        ComposerTextBox.TextChanged += (_, _) => UpdateSendButton();
        ChatPage.AddHandler(DragDrop.DragEnterEvent, ChatPage_DragOver);
        ChatPage.AddHandler(DragDrop.DragOverEvent, ChatPage_DragOver);
        ChatPage.AddHandler(DragDrop.DragLeaveEvent, (_, _) => ChatDropOverlay.IsVisible = false);
        ChatPage.AddHandler(DragDrop.DropEvent, ChatPage_Drop);
        ChatMessagesList.AddHandler(ScrollViewer.ScrollChangedEvent, (_, _) => UpdateScrollButton());
        ChatMessagesList.AddHandler(ContextRequestedEvent, ChatMessagesList_ContextRequested, RoutingStrategies.Tunnel);
        _chatProgressTimer.Tick += (_, _) => UpdateTransferProgress();
        _highlightTimer.Tick += (_, _) => EndHighlight();
        Activated += (_, _) => MarkOpenConversationRead();
    }

    // ------------------------------------------------------------------ session

    private void StartChat(string password)
    {
        InitializeChatUi();
        if (_vaultSession is null) return;
        try
        {
            ChatThumbnails.Provider ??= Services.ChatThumbnailMaker.Create;
            _chatSession = ChatSession.Start(_apiClient, _vaultSession, password, _preKeyBootstrapService, ChatBaseDirectoryOverride,
                LoadSettingsSafely().AutoDownloadMedia);
        }
        catch (Exception ex) when (ex is IOException or UnauthorizedAccessException or ChatStoreKeyException or ChatStoreFormatException)
        {
            _chatSession = null;
            ChatSidebar.IsEnabled = false;
            ConversationListEmpty.Text = Texts.T("ChatArchiveUnavailable", ex.Message);
            if (ex is ChatStoreKeyException or ChatStoreFormatException)
            {
                // Typically the server's database was reset and the account created again: the archive on this
                // computer belongs to the old account. The user can set it aside and start a new one.
                _blockedChatArchive = ChatSession.ArchivePath(_vaultSession, ChatBaseDirectoryOverride);
                _chatRetryPassword = password;
            }
            ShowChatArchiveBlocked();
            UpdateSettingsPage();
            return;
        }

        _blockedChatArchive = null;
        _chatRetryPassword = null;
        ShowChatArchiveBlocked();

        ChatSidebar.IsEnabled = true;
        ConversationListEmpty.Bind(TextBlock.TextProperty, ConversationListEmpty.GetResourceObservable("NoxText.ChatNoConversations"));
        ChatService service = _chatSession.Service;
        service.MessageAdded += OnChatMessageAdded;
        service.MessageUpdated += OnChatMessageUpdated;
        service.MessagesReceived += NotifyIncoming;
        service.DownloadStateChanged += OnDownloadStateChanged;
        service.TamperedMediaRefused += (_, _) => _ = ShowDataTamperingWarningAsync(removedFromServer: true);
        service.IdentityChanged += conversation => { if (IsOpen(conversation.Username)) UpdateConversationHeader(); QueueConversationListRefresh(); };
        service.DeliveryFailed += OnDeliveryFailed;
        service.MessageRejected += sender => ComposerStatusFor(Texts.T("ChatMessageRejected", sender));
        _chatSession.Store.Changed += QueueConversationListRefresh;
        _chatSession.SignInExpired += error => OnSignInExpired();
        _chatSession.ServerWithoutChat += () =>
        {
            _chatUnavailable = ChatUnavailableReason.ServerOutdated;
            if (_openConversation is not null) UpdateConversationHeader();
        };
        // The server was updated while NOX was open: the chat works again without signing in.
        _chatSession.ServerChatAvailable += () =>
        {
            if (_chatUnavailable == ChatUnavailableReason.ServerOutdated) _chatUnavailable = null;
            if (_openConversation is not null) UpdateConversationHeader();
        };
        service.ExpireOldAttachments();
        RefreshConversationList();
        UpdateSettingsPage();
        // Right after signing in NOX shows "Your chats": ready to type a username.
        if (_currentPage == 0) FocusNewChatBar();
    }

    private async Task StopChatAsync()
    {
        ChatSession? session = _chatSession;
        _chatSession = null;
        MediaViewer.Close();
        _openConversation = null;
        _chatUnavailable = null;
        _blockedChatArchive = null;
        _chatRetryPassword = null;
        ShowChatArchiveBlocked();
        _outdatedRecipients.Clear();
        CancelReply();
        NewChatUsernameBox.Clear();
        SetNewChatStatus(null);
        _chatProgressTimer.Stop();
        _bubbles.Clear();
        _conversationItems.Clear();
        _visibleConversations.Clear();
        UpdateUnreadBadge();
        if (session is not null)
            await session.DisposeAsync();
        _vaultSession?.Dispose();
        _vaultSession = null;
    }

    /// <summary>Home shows the welcome, or the "archive cannot be opened" panel with its button.</summary>
    private void ShowChatArchiveBlocked()
    {
        bool blocked = _blockedChatArchive is not null;
        HomePanel.IsVisible = !blocked;
        HomeArchiveBlockedPanel.IsVisible = StartNewChatArchiveButton.IsVisible = blocked;
        HomeArchiveStatus.Text = string.Empty;
    }

    /// <summary>Moves the archive that does not open next to it (nothing is deleted) and starts the chat with a new one.</summary>
    private void StartNewChatArchive_Click(object? sender, RoutedEventArgs e)
    {
        if (_vaultSession is null || _blockedChatArchive is null || _chatRetryPassword is null) return;
        string oldArchive;
        try
        {
            oldArchive = ChatStore.SetAside(_blockedChatArchive);
        }
        catch (Exception ex) when (ex is IOException or UnauthorizedAccessException)
        {
            string error = Texts.T("ChatArchiveSetAsideFailed", ex.Message);
            HomeArchiveStatus.Text = error;
            SetArchiveStatus(error, error: true);
            return;
        }

        StartChat(_chatRetryPassword);
        if (_chatSession is not null)
            SetArchiveStatus(Texts.T("ChatArchiveSetAside", oldArchive), error: false);
    }

    private void OnSignInExpired()
    {
        if (_session is null) return;
        ShowFromBackground();
        Logout();
        AuthErrorTextBlock.Text = Texts.T("ChatSessionExpiredSignInAgain");
    }

    // ------------------------------------------------------------------ conversation list

    private void QueueConversationListRefresh()
    {
        if (_conversationListRefreshQueued) return;
        _conversationListRefreshQueued = true;
        Dispatcher.UIThread.Post(() =>
        {
            _conversationListRefreshQueued = false;
            RefreshConversationList();
        }, DispatcherPriority.Background);
    }

    private void RefreshConversationList()
    {
        if (_chatSession is null) return;
        var conversations = _chatSession.Store.Conversations;
        var byName = _conversationItems.ToDictionary(item => item.Username, StringComparer.OrdinalIgnoreCase);
        foreach (ChatConversation conversation in conversations)
        {
            if (!byName.TryGetValue(conversation.Username, out ConversationItem? item))
            {
                item = new ConversationItem(conversation.Username);
                _conversationItems.Add(item);
            }
            item.Update(conversation, _chatSession.Service.IsSelf(conversation.Username), FingerprintOf(conversation.Username));
        }
        foreach (ConversationItem stale in _conversationItems
                     .Where(item => !conversations.Any(c => string.Equals(c.Username, item.Username, StringComparison.OrdinalIgnoreCase))).ToList())
            _conversationItems.Remove(stale);

        ApplyConversationFilter();
        UpdateUnreadBadge();
        if (_currentPage == 4) UpdateSettingsPage();
    }

    /// <summary>Visible rows: most recent first, filtered by the search box (same order as Windows).</summary>
    private void ApplyConversationFilter()
    {
        string filter = (ChatSearchBox.Text ?? string.Empty).Trim();
        var wanted = _conversationItems
            .Where(item => filter.Length == 0 || item.Username.Contains(filter, StringComparison.OrdinalIgnoreCase))
            .OrderByDescending(item => item.LastActivityUtc).ToList();
        if (!wanted.SequenceEqual(_visibleConversations))
        {
            _suppressConversationSelection = true;
            try
            {
                _visibleConversations.Clear();
                foreach (ConversationItem item in wanted) _visibleConversations.Add(item);
            }
            finally
            {
                _suppressConversationSelection = false;
            }
        }
        ConversationListEmpty.IsVisible = _conversationItems.Count == 0;
        SelectConversationItem(_openConversation);
    }

    private string? FingerprintOf(string username) =>
        _vault?.TrustedContacts.FirstOrDefault(contact => string.Equals(contact.Username, username, StringComparison.OrdinalIgnoreCase))?.Fingerprint;

    private void SelectConversationItem(string? username)
    {
        _suppressConversationSelection = true;
        try
        {
            ConversationItem? item = username is null ? null
                : _visibleConversations.FirstOrDefault(candidate => string.Equals(candidate.Username, username, StringComparison.OrdinalIgnoreCase));
            ConversationListBox.SelectedItem = item;
            foreach (ConversationItem candidate in _conversationItems)
                candidate.IsSelected = ReferenceEquals(candidate, item);
        }
        finally
        {
            _suppressConversationSelection = false;
        }
    }

    private void ConversationListBox_SelectionChanged(object? sender, SelectionChangedEventArgs e)
    {
        if (_suppressConversationSelection) return;
        if (ConversationListBox.SelectedItem is ConversationItem item)
            OpenConversation(item.Username);
    }

    // ------------------------------------------------------------------ conversation page

    private bool IsOpen(string username) => string.Equals(_openConversation, username, StringComparison.OrdinalIgnoreCase);

    internal void OpenConversation(string username)
    {
        if (_chatSession is null) return;
        if (IsFingerprintCheckOpen && !string.Equals(_fingerprintCheckUser, username, StringComparison.OrdinalIgnoreCase))
            EndFingerprintCheck(verified: false);
        ChatConversation conversation = _chatSession.Service.OpenConversation(username, verified: false);
        bool switching = !IsOpen(conversation.Username);
        _openConversation = conversation.Username;
        if (switching)
        {
            MediaViewer.Close();
            ComposerTextBox.Text = string.Empty;
            SetComposerStatus(string.Empty, null);
            _replyingTo = null;
        }

        ShowMessages(conversation.Messages);
        ShowReplyBar();
        SelectPage(5);
        UpdateConversationHeader();
        SelectConversationItem(conversation.Username);
        ResetScrollButton();
        UpdateTransferTimer();
        PositionMessages(layOutPage: true);
        Dispatcher.UIThread.Post(() =>
        {
            PositionMessages();
            if (IsFingerprintCheckOpen) FingerprintCheckSuffixBox.Focus();
            else ComposerTextBox.Focus();
        }, DispatcherPriority.Loaded);
        MarkOpenConversationRead();
        if (_outdatedRecipients.Contains(conversation.Username))
            _ = RecheckOutdatedRecipientAsync(conversation.Username);
    }

    /// <summary>The recipient may have updated NOX since the last attempt: try again quietly.</summary>
    private async Task RecheckOutdatedRecipientAsync(string username)
    {
        if (_chatSession is null) return;
        try
        {
            await _chatSession.Service.CheckRecipientAsync(username);
            _outdatedRecipients.Remove(username);
            if (IsOpen(username)) UpdateConversationHeader();
        }
        catch (Exception)
        {
            // Still without chat keys, or offline: the banner stays.
        }
    }

    /// <summary>The "Chat" heading of the sidebar: back to the start page.</summary>
    private void ChatHeading_Click(object? sender, RoutedEventArgs e)
    {
        if (_chatSession is null) return;
        CloseConversation();
        SelectPage(0);
    }

    private void CloseConversation()
    {
        EndFingerprintCheck(verified: false);
        MediaViewer.Close();
        _openConversation = null;
        CancelReply();
        _bubbles.Clear();
        _messagesAwaitPosition = false;
        ChatMessagesList.Opacity = 1;
        _chatProgressTimer.Stop();
        SelectConversationItem(null);
    }

    private void UpdateConversationHeader()
    {
        if (_chatSession is null || _openConversation is null) return;
        ChatConversation? conversation = _chatSession.Store.Find(_openConversation);
        if (conversation is null) return;
        bool self = _chatSession.Service.IsSelf(conversation.Username);

        ChatHeaderName.Text = self ? Texts.T("ChatYourselfName", conversation.Username) : conversation.Username;
        ChatHeaderInitials.Text = ChatFormat.Initials(conversation.Username);
        ChatHeaderAvatar.Background = new SolidColorBrush(Color.Parse(ChatFormat.AvatarColor(conversation.Username, FingerprintOf(conversation.Username))));
        bool verified = self || (conversation.Verified && conversation.PendingIdentity is null);
        ChatVerificationText.Text = self ? Texts.T("ChatYourDevicesOnly")
            : conversation.PendingIdentity is not null ? Texts.T("ChatIdentityChangedShort")
            : verified ? Texts.T("ChatVerified") : Texts.T("ChatNotVerified");
        string color = verified ? "NoxAccentInkBrush" : conversation.PendingIdentity is not null ? "NoxErrorTextBrush" : "NoxWarningBrush";
        SetThemeBrush(ChatVerificationText, TextBlock.ForegroundProperty, color);
        SetThemeBrush(ChatVerificationIcon, Avalonia.Controls.Shapes.Shape.StrokeProperty, color);
        ChatVerificationButton.IsEnabled = !self;

        // While the fingerprint check is open its card replaces these banners.
        IdentityChangedBanner.IsVisible = conversation.PendingIdentity is not null && !IsFingerprintCheckOpen;
        IdentityChangedText.Text = Texts.T("ChatIdentityChangedBanner", conversation.Username);
        NewContactBanner.IsVisible = !self && !conversation.Verified && conversation.PendingIdentity is null && !IsFingerprintCheckOpen;
        // Someone who wrote first: readable, but no reply before the fingerprint check.
        bool awaitsVerification = !self && conversation.AwaitsVerification;
        NewContactBannerText.Text = !awaitsVerification ? Texts.T("ChatNewContactBanner")
            : conversation.NeedsReverification ? Texts.T("ChatReverifyBanner", conversation.Username)
            : Texts.T("ChatUnverifiedSenderBanner", conversation.Username);

        string? info = _chatUnavailable == ChatUnavailableReason.ServerOutdated ? Texts.T("ServerDoesNotSupportChat")
            : _outdatedRecipients.Contains(conversation.Username) ? Texts.T("RecipientMustUpdateNox", conversation.Username)
            : null;
        ChatInfoBanner.IsVisible = info is not null;
        ChatInfoBannerText.Text = info ?? string.Empty;

        ChatEmptyState.IsVisible = !_bubbles.Any(bubble => bubble.IsMessage || bubble.IsNotice);
        ChatEmptyText.Text = self ? Texts.T("ChatEmptySelf") : Texts.T("ChatEmpty", conversation.Username);
        ComposerTextBox.IsEnabled = AttachButton.IsEnabled = _chatUnavailable is null && !awaitsVerification;
        UpdateSendButton();
    }

    private void OnChatMessageAdded(ChatConversation conversation, ChatMessage message)
    {
        QueueConversationListRefresh();
        if (!IsOpen(conversation.Username) || !message.IsVisible) return;
        if (_bubbles.Any(bubble => bubble.LocalId == message.LocalId)) return;

        bool atEnd = IsScrolledToEnd();
        ChatBubble? previous = _bubbles.LastOrDefault();
        // Rare: a message stored before the last bubble (e.g. received while this device was sending) is placed by
        // rebuilding the list. The order uses only this device's clock, never the sender's.
        if (previous is not null && message.OrderUtc < previous.OrderUtc)
        {
            OpenConversation(conversation.Username);
            return;
        }
        if (ChatTimeline.NeedsSeparator(previous, message.OrderUtc))
            _bubbles.Add(ChatBubble.DaySeparator(message.OrderUtc));
        _bubbles.Add(ChatBubble.For(message, _chatSession?.Service.FindQuoted(message)));
        ChatEmptyState.IsVisible = false;
        UpdateTransferTimer();

        if (message.Direction == ChatDirection.Outgoing || atEnd)
            Dispatcher.UIThread.Post(ScrollMessagesToEnd, DispatcherPriority.Loaded);
        else
            ShowNewMessagesBelow();
        MarkOpenConversationRead();
    }

    private void OnChatMessageUpdated(ChatConversation conversation, ChatMessage message)
    {
        QueueConversationListRefresh();
        if (!IsOpen(conversation.Username)) return;
        ChatBubble? bubble = _bubbles.FirstOrDefault(candidate => candidate.LocalId == message.LocalId);
        if (bubble is null)
        {
            if (message.IsVisible) OpenConversation(conversation.Username);
            return;
        }
        bubble.Update(message);
        UpdateTransferTimer();
    }

    private void OnDeliveryFailed(ChatConversation conversation, ChatMessage message, Exception exception)
    {
        switch (exception)
        {
            case ChatUnavailableException { Reason: ChatUnavailableReason.RecipientOutdated }:
                _outdatedRecipients.Add(conversation.Username);
                break;
            case ChatUnavailableException:
            case ApiException { IsServerWithoutChat: true }:
                _chatUnavailable = ChatUnavailableReason.ServerOutdated;
                break;
            case ApiException { IsUnauthorized: true }:
                _ = _chatSession?.RenewSignInAsync();
                break;
        }
        if (IsOpen(conversation.Username)) UpdateConversationHeader();
    }

    private void MarkOpenConversationRead()
    {
        if (_chatSession is null || _openConversation is null || _currentPage != 5 || !IsActive || !IsVisible) return;
        _chatSession.Service.MarkRead(_openConversation);
        QueueConversationListRefresh();
    }

    private void SetComposerStatus(string text, string? brushKey)
    {
        ComposerStatus.Text = text;
        if (brushKey is not null) SetThemeBrush(ComposerStatus, TextBlock.ForegroundProperty, brushKey);
        ComposerStatus.IsVisible = text.Length > 0;
    }

    private void ComposerStatusFor(string text)
    {
        _composerStatusIsLength = false;
        SetComposerStatus(text, "NoxErrorTextBrush");
    }

    // ------------------------------------------------------------------ scrolling

    private ScrollViewer? MessagesScroll => ChatMessagesList.Scroll as ScrollViewer;

    private bool IsScrolledToEnd() =>
        MessagesScroll is not { } scroll || scroll.Extent.Height - scroll.Viewport.Height - scroll.Offset.Y < 40;

    /// <summary>
    /// Fills the message list with a conversation that is shown from its last message. The list keeps the scroll offset
    /// of the conversation shown before it, so a frame drawn before the scroll to the end would show older messages of
    /// this conversation (from another day, or what looks like another chat) and then jump. The list stays transparent
    /// until <see cref="PositionMessages"/> has scrolled it to the end.
    /// </summary>
    private void ShowMessages(IEnumerable<ChatMessage> messages)
    {
        _bubbles.Clear();
        foreach (ChatBubble bubble in ChatTimeline.Build(messages))
            _bubbles.Add(bubble);
        ShowDownloadsInProgress();
        _messagesAwaitPosition = true;
        _messagesPositionAttempts = 0;
        _reading = null;
        ChatMessagesList.Opacity = 0;
    }

    /// <summary>
    /// Lays out the list filled by <see cref="ShowMessages"/>, scrolls it to the end and shows it, before the next frame.
    /// While the list cannot be laid out (page or window not shown) it waits for a layout pass that can.
    /// </summary>
    private void PositionMessages(bool layOutPage = false)
    {
        if (!_messagesAwaitPosition) return;
        if (_bubbles.Count > 0)
        {
            // A page selected just now is laid out first, so that the list is in it. Not when called after a layout
            // pass: with the window hidden that layout would only start the next pass, and so on.
            if (layOutPage) ChatMessagesList.UpdateLayout();
            if (!ChatMessagesList.IsEffectivelyVisible) return;
            ChatMessagesList.UpdateLayout();
            if (MessagesScroll is not { } scroll) return;
            // Heights of the messages not laid out yet are estimates: the end moves as they are measured.
            for (int pass = 0; pass < 4 && !IsAtEnd(scroll); pass++)
            {
                scroll.ScrollToEnd();
                ChatMessagesList.UpdateLayout();
            }
            if (!IsAtEnd(scroll) && ++_messagesPositionAttempts < 10) return;
        }
        _messagesAwaitPosition = false;
        ChatMessagesList.Opacity = 1;
        ResetScrollButton();
    }

    private static bool IsAtEnd(ScrollViewer scroll) => scroll.Offset.Y >= scroll.Extent.Height - scroll.Viewport.Height - 0.5;

    private void ChatMessagesList_LayoutUpdated(object? sender, EventArgs e)
    {
        KeepReadingPosition();
        if (!_messagesAwaitPosition || _messagesPositionQueued) return;
        _messagesPositionQueued = true;
        Dispatcher.UIThread.Post(() =>
        {
            _messagesPositionQueued = false;
            PositionMessages();
        }, DispatcherPriority.Loaded);
    }

    private void ScrollMessagesToEnd()
    {
        if (_bubbles.Count == 0) return;
        MoveMessages(ScrollToEndOfMessages);
        ResetScrollButton();
    }

    private void ScrollToEndOfMessages()
    {
        ChatMessagesList.ScrollIntoView(_bubbles.Count - 1);
        // From far away (the original of a reply) the end moves as the messages on the way are measured.
        for (int pass = 0; pass < 8 && MessagesScroll is { } scroll; pass++)
        {
            scroll.ScrollToEnd();
            ChatMessagesList.UpdateLayout();
            if (IsAtEnd(scroll) && BoundsInView(_bubbles[^1]) is not null) return;
        }
    }

    // ------------------------------------------------------------------ composer

    private void ComposerTextBox_KeyDown(object? sender, KeyEventArgs e)
    {
        // Return sends, Shift+Return starts a new line.
        if (e.Key == Key.Enter && (e.KeyModifiers & KeyModifiers.Shift) == 0)
        {
            e.Handled = true;
            _ = SendComposerTextAsync();
        }
        else if (e.Key == Key.Escape && _replyingTo is not null)
        {
            e.Handled = true;
            CancelReply();
        }
    }

    private void UpdateSendButton()
    {
        string text = ComposerTextBox.Text ?? string.Empty;
        int length = text.Length;
        bool tooLong = length > ChatService.MaximumTextLength;
        SendMessageButton.IsEnabled = _chatSession is not null && _openConversation is not null && _chatUnavailable is null &&
            !string.IsNullOrWhiteSpace(text) && !tooLong;

        if (tooLong)
        {
            ComposerStatusFor(Texts.T("ChatMessageTooLong", ChatService.MaximumTextLength) + " " +
                Texts.T("ChatCharacterCounter", length, ChatService.MaximumTextLength));
            _composerStatusIsLength = true;
        }
        else if (length > ChatService.MaximumTextLength - 1000)
        {
            SetComposerStatus(Texts.T("ChatCharacterCounter", length, ChatService.MaximumTextLength), "NoxWarningBrush");
            _composerStatusIsLength = true;
        }
        else if (_composerStatusIsLength)
        {
            SetComposerStatus(string.Empty, null);
            _composerStatusIsLength = false;
        }
    }

    private void SendMessageButton_Click(object? sender, RoutedEventArgs e) => _ = SendComposerTextAsync();

    private async Task SendComposerTextAsync()
    {
        if (_chatSession is null || _openConversation is null || !SendMessageButton.IsEnabled) return;
        string text = (ComposerTextBox.Text ?? string.Empty).TrimEnd();
        if (string.IsNullOrWhiteSpace(text)) return;
        string conversation = _openConversation;
        Guid? replyTo = _replyingTo;
        CancelReply();
        ComposerTextBox.Text = string.Empty;
        SetComposerStatus(string.Empty, null);
        try
        {
            await _chatSession.Service.SendTextAsync(conversation, text, replyTo);
        }
        catch (ArgumentException ex)
        {
            ComposerTextBox.Text = text;
            _replyingTo = replyTo;
            ShowReplyBar();
            ComposerStatusFor(Texts.ErrorOr(ex.Message, "ChatSendFailed"));
        }
    }

    private async void AttachButton_Click(object? sender, RoutedEventArgs e)
    {
        IReadOnlyList<IStorageFile> files = await StorageProvider.OpenFilePickerAsync(new FilePickerOpenOptions
        {
            Title = Texts.T("ChatAttach"),
            AllowMultiple = true
        });
        var paths = files.Select(file => file.TryGetLocalPath()).OfType<string>().ToList();
        if (paths.Count > 0)
            await SendAttachmentsAsync(paths);
    }

    private async Task SendAttachmentsAsync(IReadOnlyList<string> paths)
    {
        if (_chatSession is null || _openConversation is null || paths.Count == 0) return;
        if (_chatSession.Store.Find(_openConversation)?.AwaitsVerification == true)
        {
            ComposerStatusFor(Texts.T("ChatUnverifiedSenderBanner", _openConversation));
            return;
        }
        if (paths.Count > MaximumFilesPerTransfer)
        {
            ComposerStatusFor(Texts.T("YouCanSendUpToFiles", MaximumFilesPerTransfer));
            return;
        }
        Guid? replyTo = _replyingTo;
        CancelReply();
        try
        {
            await _chatSession.Service.SendFilesAsync(_openConversation, paths, replyTo);
        }
        catch (Exception ex) when (ex is ArgumentException or IOException)
        {
            ComposerStatusFor(GetUserFacingError(ex));
        }
    }

    private void ChatPage_DragOver(object? sender, DragEventArgs e)
    {
        bool files = e.DataTransfer.Contains(DataFormat.File) && _openConversation is not null && _chatUnavailable is null;
        e.DragEffects = files ? DragDropEffects.Copy : DragDropEffects.None;
        ChatDropOverlay.IsVisible = files;
        e.Handled = true;
    }

    private void ChatPage_Drop(object? sender, DragEventArgs e)
    {
        ChatDropOverlay.IsVisible = false;
        var paths = e.DataTransfer.TryGetFiles()?.Select(item => item.TryGetLocalPath()).OfType<string>().Where(File.Exists).ToList() ?? [];
        _ = SendAttachmentsAsync(paths);
    }

    // ------------------------------------------------------------------ bubbles

    private async void ChatMessagesList_ButtonClick(object? sender, RoutedEventArgs e)
    {
        if (e.Source is not Control source || _chatSession is null) return;
        Button? button = source as Button ?? source.FindAncestorOfType<Button>();
        if (button is not { Tag: string action, DataContext: ChatBubble bubble }) return;
        e.Handled = true;
        switch (action)
        {
            case "reply":
                StartReply(bubble);
                break;
            case "quote":
                GoToQuoted(bubble);
                break;
            case "retry":
                await _chatSession.Service.RetryAsync(bubble.LocalId);
                break;
            case "download" or "preview" when bubble.IsMedia && bubble.CanDownload:
                await DownloadMediaAsync(bubble);
                break;
            case "open" or "preview" when bubble.IsMedia && !bubble.IsExpired && !bubble.IsTransferring:
                OpenMedia(bubble);
                break;
            case "preview":
                break;
            case "download":
                await DownloadAttachmentAsync(bubble);
                break;
            case "open" when bubble.LocalPath is { } path && File.Exists(path):
                OpenWithSystem(path);
                break;
            case "folder" when bubble.LocalPath is { } path:
                ShowInFinder(path);
                break;
            case "open" or "folder":
                ComposerStatusFor(Texts.T("ChatFileNoLongerOnDevice"));
                break;
        }
    }

    private async Task DownloadAttachmentAsync(ChatBubble bubble)
    {
        if (_chatSession is null) return;
        string? directory = UseDefaultDownloadDirectoryCheckBox.IsChecked == true ? GetDefaultDownloadDirectoryFromTextBox() : null;
        if (string.IsNullOrWhiteSpace(directory) || !Directory.Exists(directory))
        {
            directory = await PickFolderAsync(Texts.T("ChooseWhereToSaveTheDecrypted"), null);
            if (directory is null) return;
        }

        bubble.AttachmentState = BubbleAttachmentState.Transferring;
        bubble.Progress = 0;
        UpdateTransferTimer();
        try
        {
            await _chatSession.Service.DownloadAttachmentAsync(bubble.LocalId, directory);
        }
        catch (System.Security.Cryptography.AuthenticationTagMismatchException)
        {
            await ShowDataTamperingWarningAsync(removedFromServer: true);
        }
        catch (Exception ex)
        {
            ComposerStatusFor(GetUserFacingError(ex));
        }
        finally
        {
            if (_chatSession?.Store.FindMessage(bubble.LocalId) is { } message)
            {
                bubble.AttachmentState = BubbleAttachmentState.None;
                bubble.Update(message);
            }
            UpdateTransferTimer();
        }
    }

    private static void OpenWithSystem(string path)
    {
        try
        {
            if (OperatingSystem.IsMacOS())
            {
                var start = new ProcessStartInfo("/usr/bin/open") { UseShellExecute = false };
                start.ArgumentList.Add(path);
                Process.Start(start)?.Dispose();
            }
            else
            {
                Process.Start(new ProcessStartInfo(path) { UseShellExecute = true })?.Dispose();
            }
        }
        catch (Exception) { }
    }

    /// <summary>Finder with the file selected (<c>open -R</c>).</summary>
    private static void ShowInFinder(string path)
    {
        try
        {
            if (OperatingSystem.IsMacOS())
            {
                var start = new ProcessStartInfo("/usr/bin/open") { UseShellExecute = false };
                start.ArgumentList.Add("-R");
                start.ArgumentList.Add(path);
                Process.Start(start)?.Dispose();
            }
            else if (OperatingSystem.IsWindows())
            {
                Process.Start("explorer.exe", $"/select,\"{path}\"")?.Dispose();
            }
        }
        catch (Exception) { }
    }

    private void UpdateTransferTimer()
    {
        bool busy = _bubbles.Any(bubble => bubble.IsTransferring);
        if (busy && !_chatProgressTimer.IsEnabled) _chatProgressTimer.Start();
        else if (!busy && _chatProgressTimer.IsEnabled) _chatProgressTimer.Stop();
    }

    private void UpdateTransferProgress()
    {
        if (_chatSession is null) return;
        foreach (ChatBubble bubble in _bubbles.Where(bubble => bubble.IsTransferring))
            if (_chatSession.Service.GetProgress(bubble.LocalId) is { } progress)
                bubble.Progress = Math.Min(99, progress.Percent);
    }

    // ------------------------------------------------------------------ header actions

    private async void VerifyChatFingerprint_Click(object? sender, RoutedEventArgs e)
    {
        if (_chatSession is null || _openConversation is null || _vault is null) return;
        ChatConversation? conversation = _chatSession.Store.Find(_openConversation);
        if (conversation is null || _chatSession.Service.IsSelf(conversation.Username)) return;
        if (conversation.PendingIdentity is not null)
        {
            AcceptIdentity_Click(sender, e);
            return;
        }

        if (conversation.UnverifiedIdentity is { } unknown && !conversation.Verified)
        {
            // Someone who wrote first: compared now, added to the trusted contacts only if the fingerprints match.
            bool accepted = await CheckFingerprintInChatAsync(conversation.Username,
                Texts.T("ChatVerifyIdentityOf", conversation.Username),
                Texts.T("ChatVerifyFingerprintMessage", conversation.Username), unknown.Fingerprint, isWarning: false);
            if (!accepted || _chatSession is null) return;
            try
            {
                await _chatSession.Service.AcceptUnverifiedIdentityAsync(conversation.Username);
                RefreshTrustedContactsList();
                UpdateConversationHeader();
                QueueConversationListRefresh();
            }
            catch (Exception ex)
            {
                ComposerStatusFor(GetUserFacingError(ex));
            }
            return;
        }

        TrustedContact? contact = _vault.TrustedContacts.FirstOrDefault(candidate =>
            string.Equals(candidate.Username, conversation.Username, StringComparison.OrdinalIgnoreCase));
        if (contact is not { MlDsaIdentityPublicKey: not null } || conversation.NeedsReverification)
        {
            // No trusted keys of NOX 5.0 (e.g. a contact verified with NOX 4.x): the keys come from the server and are
            // compared as for a new chat, which also marks the conversation verified.
            await StartNewChatAsync(conversation.Username);
            return;
        }
        string fingerprint = IdentityKeys.Fingerprint(contact);
        bool verified = await CheckFingerprintInChatAsync(contact.Username,
            Texts.T("ChatVerifyIdentityOf", contact.Username),
            Texts.T("ChatVerifyFingerprintMessage", contact.Username), fingerprint, isWarning: false);
        if (!verified || _chatSession is null) return;
        _chatSession.Service.MarkVerified(conversation.Username);
        UpdateConversationHeader();
        QueueConversationListRefresh();
    }

    private async void AcceptIdentity_Click(object? sender, RoutedEventArgs e)
    {
        if (_chatSession is null || _openConversation is null) return;
        ChatConversation? conversation = _chatSession.Store.Find(_openConversation);
        if (conversation?.PendingIdentity is not { } pending) return;
        bool trusted = await CheckFingerprintInChatAsync(conversation.Username,
            Texts.T("ChatIdentityChanged", conversation.Username),
            Texts.T("RecipientKeysChanged", conversation.Username) + " " + Texts.T("VerifyTheNewFingerprintWithThe"),
            pending.Fingerprint, isWarning: true);
        if (!trusted || _chatSession is null) return;
        try
        {
            await _chatSession.Service.AcceptPendingIdentityAsync(conversation.Username);
            _outdatedRecipients.Remove(conversation.Username);
            OpenConversation(conversation.Username);
        }
        catch (Exception ex)
        {
            ComposerStatusFor(GetUserFacingError(ex));
        }
    }

    private void IgnoreIdentity_Click(object? sender, RoutedEventArgs e)
    {
        if (_chatSession is null || _openConversation is null) return;
        _chatSession.Service.IgnorePendingIdentity(_openConversation);
        OpenConversation(_openConversation);
    }

    private async void ClearChat_Click(object? sender, RoutedEventArgs e)
    {
        if (_chatSession is null || _openConversation is null) return;
        string username = _openConversation;
        if (!await ConfirmActionAsync(this, Texts.T("ChatClearConfirm", username), Texts.T("ChatClear"), Texts.T("ChatClear"))) return;
        _chatSession?.Service.ClearConversation(username);
        OpenConversation(username);
    }

    private async void DeleteChat_Click(object? sender, RoutedEventArgs e)
    {
        if (_chatSession is null || _openConversation is null) return;
        string username = _openConversation;
        if (!await ConfirmActionAsync(this, Texts.T("ChatDeleteConfirm", username), Texts.T("ChatDelete"), Texts.T("ChatDelete"))) return;
        _chatSession?.Service.DeleteConversation(username);
        CloseConversation();
        SelectPage(0);
        RefreshConversationList();
    }

    // ------------------------------------------------------------------ new chat

    /// <summary>The "+" of the sidebar: back to "Your chats", with the focus in the username bar.</summary>
    private void NewChatButton_Click(object? sender, RoutedEventArgs e)
    {
        if (_chatSession is null || _session is null || _vault is null) return;
        CloseConversation();
        SelectPage(0);
        FocusNewChatBar();
    }

    /// <summary>Puts the cursor in the "New chat" bar once "Your chats" is laid out.</summary>
    private void FocusNewChatBar() =>
        Dispatcher.UIThread.Post(() =>
        {
            if (!HomePanel.IsEffectivelyVisible || !NewChatUsernameBox.IsEnabled) return;
            NewChatUsernameBox.Focus();
            NewChatUsernameBox.SelectAll();
        }, DispatcherPriority.Input);

    private bool _newChatBusy;

    private void NewChatUsernameBox_TextChanged(object? sender, TextChangedEventArgs e)
    {
        string text = NewChatUsernameBox.Text ?? string.Empty;
        string cleaned = NewChatInput.Clean(text);
        if (cleaned != text)
        {
            int caret = Math.Max(0, NewChatUsernameBox.CaretIndex - (text.Length - cleaned.Length));
            NewChatUsernameBox.Text = cleaned; // raises TextChanged again with the clean text
            NewChatUsernameBox.CaretIndex = Math.Min(caret, cleaned.Length);
            return;
        }
        NewChatStartButton.IsEnabled = cleaned.Length > 0 && !_newChatBusy;
        if (!_newChatBusy) SetNewChatStatus(null);
    }

    private void NewChatUsernameBox_KeyDown(object? sender, KeyEventArgs e)
    {
        if (e.Key == Key.Enter)
        {
            e.Handled = true;
            if (NewChatStartButton.IsEnabled) _ = StartNewChatFromBarAsync();
        }
        else if (e.Key == Key.Escape && !string.IsNullOrEmpty(NewChatUsernameBox.Text))
        {
            e.Handled = true;
            NewChatUsernameBox.Clear();
        }
    }

    private void NewChatStartButton_Click(object? sender, RoutedEventArgs e) => _ = StartNewChatFromBarAsync();

    /// <summary>Starts the chat with the username of the bar; problems are shown under the bar, not in a dialog.</summary>
    private async Task StartNewChatFromBarAsync()
    {
        string username = NewChatInput.Clean(NewChatUsernameBox.Text);
        if (username.Length == 0 || _newChatBusy) return;
        _newChatBusy = true;
        NewChatUsernameBox.IsEnabled = NewChatStartButton.IsEnabled = false;
        NewChatStatus.Text = Texts.T("ChatNewChecking", username);
        SetThemeBrush(NewChatStatus, TextBlock.ForegroundProperty, "NoxTextMutedBrush");

        string? error = null;
        bool barFree = false;
        void FreeBar(bool clear)
        {
            if (barFree) return;
            barFree = true;
            _newChatBusy = false;
            NewChatUsernameBox.IsEnabled = true;
            if (clear) NewChatUsernameBox.Clear();
            NewChatStartButton.IsEnabled = NewChatInput.Clean(NewChatUsernameBox.Text).Length > 0;
            SetNewChatStatus(null);
        }

        bool started = false;
        try
        {
            // Keys found: the bar is free again while the fingerprint is compared in the conversation.
            started = await StartNewChatAsync(username, message => error = message, () => FreeBar(clear: true));
        }
        finally
        {
            FreeBar(clear: started);
        }
        if (error is null) return;
        SetNewChatStatus(error);
        if (HomePanel.IsEffectivelyVisible)
        {
            NewChatUsernameBox.Focus();
            NewChatUsernameBox.SelectAll();
        }
    }

    /// <summary>Under the bar: the explanation, or the problem of the last attempt.</summary>
    private void SetNewChatStatus(string? error)
    {
        NewChatStatus.Text = error ?? Texts.T("ChatNewExplanation");
        SetThemeBrush(NewChatStatus, TextBlock.ForegroundProperty, error is null ? "NoxTextMutedBrush" : "NoxErrorTextBrush");
    }

    private async Task ReportNewChatErrorAsync(string message, Action<string>? showError)
    {
        if (showError is not null) showError(message);
        else await ShowInfoAsync(message, Texts.T("ChatNew"));
    }

    /// <summary>
    /// Checks the user and its fingerprint (compared in the conversation), then opens the conversation.
    /// Without <paramref name="showError"/> problems are shown in a dialog; <paramref name="keysFound"/> runs once the
    /// user's keys have arrived, before the fingerprint check.
    /// </summary>
    internal async Task<bool> StartNewChatAsync(string username, Action<string>? showError = null, Action? keysFound = null)
    {
        if (_chatSession is null || _session is null || _vault is null) return false;
        ChatService service = _chatSession.Service;
        try
        {
            NewChatButton.IsEnabled = false;
            if (service.IsSelf(username))
            {
                OpenConversation(_session.Username);
                return true;
            }

            PreKeyBundleResponse bundle = await service.CheckRecipientAsync(username);
            bool existed = _vault.TrustedContacts.Any(contact => string.Equals(contact.Username, bundle.Username, StringComparison.OrdinalIgnoreCase));
            bool alreadyTrusted = IsRecipientAlreadyTrusted(bundle);
            string fingerprint = service.Fingerprint(bundle.Username, bundle.X25519IdentityPublicKey, bundle.Ed25519IdentityPublicKey, bundle.MlDsaIdentityPublicKey!);
            NewChatButton.IsEnabled = true; // the check below can stay open: another chat can still be started
            keysFound?.Invoke();
            if (!await EnsureRecipientTrustedAsync(bundle, fingerprint) || _chatSession is null || _vault is null)
                return false;
            if (!alreadyTrusted && _sessionPassword is not null)
                await SaveVaultAsync(_sessionPassword);

            ChatConversation? existing = _chatSession.Store.Find(bundle.Username);
            bool verified = !alreadyTrusted || (existed && existing is null) || existing?.Verified == true;
            service.OpenConversation(bundle.Username, verified);
            if (verified) service.MarkVerified(bundle.Username);
            _outdatedRecipients.Remove(bundle.Username);
            OpenConversation(bundle.Username);
            return true;
        }
        catch (ChatUnavailableException ex)
        {
            if (ex.Reason == ChatUnavailableReason.ServerOutdated) _chatUnavailable = ChatUnavailableReason.ServerOutdated;
            await ReportNewChatErrorAsync(ex.Message, showError);
            return false;
        }
        catch (Exception ex)
        {
            await ReportNewChatErrorAsync(GetUserFacingError(ex), showError);
            return false;
        }
        finally
        {
            NewChatButton.IsEnabled = true;
        }
    }

    // ------------------------------------------------------------------ language

    private void RelocalizeChat()
    {
        if (_chatSession is null) return;
        foreach (ConversationItem item in _conversationItems)
            if (_chatSession.Store.Find(item.Username) is { } conversation)
                item.Update(conversation, _chatSession.Service.IsSelf(item.Username), FingerprintOf(item.Username));
        foreach (ChatBubble bubble in _bubbles)
            bubble.Relocalize(bubble.IsDaySeparator ? null : _chatSession.Store.FindMessage(bubble.LocalId));
        ShowReplyBar();
        if (_openConversation is not null) UpdateConversationHeader();
        UpdateUnreadBadge();
        UpdateSettingsPage();
        NewChatStatus.Text = Texts.Refresh(NewChatStatus.Text ?? string.Empty);
        string status = Texts.Refresh(ComposerStatus.Text ?? string.Empty);
        if (status != ComposerStatus.Text) ComposerStatus.Text = status;
    }
}
