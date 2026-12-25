using Client.Core.Chat;
using Client.Core.Models;
using Client.Core.Services;
using Microsoft.Win32;
using Shared.DTO.X3DH;
using System.Collections.ObjectModel;
using System.ComponentModel;
using System.Diagnostics;
using System.IO;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Controls.Primitives;
using System.Windows.Data;
using System.Windows.Input;
using System.Windows.Media;
using System.Windows.Threading;

namespace Client.Windows;

/// <summary>
/// The chat: conversation list in the sidebar, one conversation in the content area (bubbles, attachments,
/// banners, composer), the "New chat" dialog. Cryptography, storage and network live in Client.Core (ChatSession).
/// </summary>
public partial class MainWindow
{
    /// <summary>Folder of the chat archives (tests): null = the usual LocalApplicationData\NOX\Chats.</summary>
    internal static string? ChatBaseDirectoryOverride { get; set; }

    private VaultSession? _vaultSession;
    private ChatSession? _chatSession;
    private readonly ObservableCollection<ConversationItem> _conversationItems = [];
    private readonly ObservableCollection<ChatBubble> _bubbles = [];
    private readonly DispatcherTimer _chatProgressTimer = new() { Interval = TimeSpan.FromMilliseconds(200) };
    private ICollectionView? _conversationView;
    private string? _openConversation;
    private bool _suppressConversationSelection;
    private bool _chatUiReady;
    private bool _composerStatusIsLength;
    private bool _conversationListRefreshQueued;
    private ScrollViewer? _messagesScroll;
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
        ConversationListBox.ItemsSource = _conversationItems;
        _conversationView = CollectionViewSource.GetDefaultView(_conversationItems);
        _conversationView.SortDescriptions.Add(new SortDescription(nameof(ConversationItem.LastActivityUtc), ListSortDirection.Descending));
        _conversationView.Filter = item => item is ConversationItem conversation &&
            (string.IsNullOrWhiteSpace(ChatSearchBox.Text) ||
             conversation.Username.Contains(ChatSearchBox.Text.Trim(), StringComparison.OrdinalIgnoreCase));
        if (_conversationView is ICollectionViewLiveShaping live && live.CanChangeLiveSorting)
        {
            live.LiveSortingProperties.Add(nameof(ConversationItem.LastActivityUtc));
            live.IsLiveSorting = true;
        }
        ChatMessagesList.ItemsSource = _bubbles;
        ChatMessagesList.LayoutUpdated += ChatMessagesList_LayoutUpdated;
        InitializeMedia();
        _chatProgressTimer.Tick += (_, _) => UpdateTransferProgress();
        _highlightTimer.Tick += (_, _) => EndHighlight();
        Activated += (_, _) => MarkOpenConversationRead();
        StateChanged += (_, _) => UpdateMaximizedLayout();
    }

    // ------------------------------------------------------------------ session

    /// <summary>Starts the chat after sign-in: local archive, real-time notifications, first download of messages.</summary>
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
        ConversationListEmpty.SetResourceReference(TextBlock.TextProperty, "NoxText.ChatNoConversations");
        ChatService service = _chatSession.Service;
        service.MessageAdded += OnChatMessageAdded;
        service.MessageUpdated += OnChatMessageUpdated;
        service.MessagesReceived += NotifyIncoming;
        service.DownloadStateChanged += OnDownloadStateChanged;
        service.TamperedMediaRefused += (_, _) => ShowDataTamperingWarning(removedFromServer: true);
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
        if (HomeTab.IsSelected) FocusNewChatBar();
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
        _shownUnread = -1;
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
        HomePanel.Visibility = blocked ? Visibility.Collapsed : Visibility.Visible;
        HomeArchiveBlockedPanel.Visibility = StartNewChatArchiveButton.Visibility = blocked ? Visibility.Visible : Visibility.Collapsed;
        HomeArchiveStatus.Text = string.Empty;
    }

    /// <summary>Moves the archive that does not open next to it (nothing is deleted) and starts the chat with a new one.</summary>
    private void StartNewChatArchive_Click(object sender, RoutedEventArgs e)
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
        Dispatcher.BeginInvoke(DispatcherPriority.Background, () =>
        {
            _conversationListRefreshQueued = false;
            RefreshConversationList();
        });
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

        _conversationView?.Refresh();
        ConversationListEmpty.Visibility = _conversationItems.Count == 0 ? Visibility.Visible : Visibility.Collapsed;
        SelectConversationItem(_openConversation);
        UpdateUnreadBadge();
        if (SettingsTab.IsSelected) UpdateSettingsPage();
    }

    private string? FingerprintOf(string username) =>
        _vault?.TrustedContacts.FirstOrDefault(contact => string.Equals(contact.Username, username, StringComparison.OrdinalIgnoreCase))?.Fingerprint;

    private void SelectConversationItem(string? username)
    {
        _suppressConversationSelection = true;
        try
        {
            ConversationItem? item = username is null ? null
                : _conversationItems.FirstOrDefault(candidate => string.Equals(candidate.Username, username, StringComparison.OrdinalIgnoreCase));
            ConversationListBox.SelectedItem = item;
            foreach (ConversationItem candidate in _conversationItems)
                candidate.IsSelected = ReferenceEquals(candidate, item);
        }
        finally
        {
            _suppressConversationSelection = false;
        }
    }

    private void ConversationListBox_SelectionChanged(object sender, SelectionChangedEventArgs e)
    {
        if (_suppressConversationSelection) return;
        if (ConversationListBox.SelectedItem is ConversationItem item)
            OpenConversation(item.Username);
    }

    private void ChatSearchBox_TextChanged(object sender, TextChangedEventArgs e)
    {
        ChatSearchPlaceholder.Visibility = ChatSearchBox.Text.Length == 0 ? Visibility.Visible : Visibility.Collapsed;
        _conversationView?.Refresh();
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
            ComposerStatus.Text = string.Empty;
            _replyingTo = null;
        }

        ShowMessages(conversation.Messages);
        ShowReplyBar();
        UpdateConversationHeader();
        SelectConversationItem(conversation.Username);
        WorkspaceTabs.SelectedItem = ChatTab;
        ResetScrollButton();
        UpdateTransferTimer();
        PositionMessages(layOutPage: true);
        Dispatcher.BeginInvoke(DispatcherPriority.Loaded, () =>
        {
            PositionMessages();
            if (IsFingerprintCheckOpen) FingerprintCheckSuffixBox.Focus();
            else ComposerTextBox.Focus();
        });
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
        ShowHome();
    }

    /// <summary>Start page: no conversation open.</summary>
    private void ShowHome() => HomeTab.IsSelected = true;

    /// <summary>The recipient is already a trusted contact with exactly these identity keys.</summary>
    private bool IsRecipientAlreadyTrusted(PreKeyBundleResponse bundle) =>
        _vault?.TrustedContacts.Any(contact =>
            string.Equals(contact.Username, bundle.Username, StringComparison.OrdinalIgnoreCase) &&
            IdentityKeys.Matches(contact, bundle.X25519IdentityPublicKey, bundle.Ed25519IdentityPublicKey, bundle.MlDsaIdentityPublicKey)) == true;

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
        ChatHeaderAvatar.Background = (Brush)new BrushConverter().ConvertFromString(ChatFormat.AvatarColor(conversation.Username, FingerprintOf(conversation.Username)))!;
        bool verified = self || (conversation.Verified && conversation.PendingIdentity is null);
        ChatVerificationText.Text = self ? Texts.T("ChatYourDevicesOnly")
            : conversation.PendingIdentity is not null ? Texts.T("ChatIdentityChangedShort")
            : verified ? Texts.T("ChatVerified") : Texts.T("ChatNotVerified");
        string verificationBrush = verified ? "NoxAccentInkBrush"
            : conversation.PendingIdentity is not null ? "NoxErrorTextBrush"
            : "NoxWarningBrush";
        ChatVerificationText.SetResourceReference(TextBlock.ForegroundProperty, verificationBrush);
        ChatVerificationIcon.SetResourceReference(System.Windows.Shapes.Shape.StrokeProperty, verificationBrush);
        ChatVerificationButton.IsEnabled = !self;

        // While the fingerprint check is open its card replaces these banners.
        IdentityChangedBanner.Visibility = conversation.PendingIdentity is not null && !IsFingerprintCheckOpen ? Visibility.Visible : Visibility.Collapsed;
        IdentityChangedText.Text = Texts.T("ChatIdentityChangedBanner", conversation.Username);
        NewContactBanner.Visibility = !self && !conversation.Verified && conversation.PendingIdentity is null && !IsFingerprintCheckOpen
            ? Visibility.Visible : Visibility.Collapsed;
        // Someone who wrote first: readable, but no reply before the fingerprint check.
        bool awaitsVerification = !self && conversation.AwaitsVerification;
        NewContactBannerText.Text = !awaitsVerification ? Texts.T("ChatNewContactBanner")
            : conversation.NeedsReverification ? Texts.T("ChatReverifyBanner", conversation.Username)
            : Texts.T("ChatUnverifiedSenderBanner", conversation.Username);

        string? info = _chatUnavailable == ChatUnavailableReason.ServerOutdated ? Texts.T("ServerDoesNotSupportChat")
            : _outdatedRecipients.Contains(conversation.Username) ? Texts.T("RecipientMustUpdateNox", conversation.Username)
            : null;
        ChatInfoBanner.Visibility = info is null ? Visibility.Collapsed : Visibility.Visible;
        ChatInfoBannerText.Text = info ?? string.Empty;

        bool empty = !_bubbles.Any(bubble => bubble.IsMessage || bubble.IsNotice);
        ChatEmptyState.Visibility = empty ? Visibility.Visible : Visibility.Collapsed;
        ChatEmptyText.Text = self ? Texts.T("ChatEmptySelf") : Texts.T("ChatEmpty", conversation.Username);
        bool canWrite = _chatUnavailable is null && !awaitsVerification;
        ComposerTextBox.IsEnabled = AttachButton.IsEnabled = canWrite;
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
        ChatEmptyState.Visibility = Visibility.Collapsed;
        UpdateTransferTimer();

        if (message.Direction == ChatDirection.Outgoing || atEnd)
            Dispatcher.BeginInvoke(DispatcherPriority.Loaded, ScrollMessagesToEnd);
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
            if (message.IsVisible) OpenConversation(conversation.Username); // e.g. messages shown after "Verify and accept"
            return;
        }
        bool atEnd = !_messagesAwaitPosition && IsScrolledToEnd();
        bubble.Update(message);
        // A file now saved is taller: the last message stays in view if it was.
        if (atEnd) Dispatcher.BeginInvoke(DispatcherPriority.Loaded, ScrollMessagesToEnd);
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
                _chatUnavailable = ChatUnavailableReason.ServerOutdated;
                break;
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
        if (_chatSession is null || _openConversation is null || !ChatTab.IsSelected || !IsActive || !IsVisible) return;
        _chatSession.Service.MarkRead(_openConversation);
        QueueConversationListRefresh();
    }

    private void ComposerStatusFor(string text)
    {
        _composerStatusIsLength = false;
        ComposerStatus.SetResourceReference(TextBlock.ForegroundProperty, "NoxErrorTextBrush");
        ComposerStatus.Text = text;
    }

    // ------------------------------------------------------------------ scrolling

    private ScrollViewer? MessagesScroll => _messagesScroll ??=
        ChatMessagesList.Template?.FindName("PART_ScrollViewer", ChatMessagesList) as ScrollViewer;

    private bool IsScrolledToEnd() =>
        MessagesScroll is not { } scroll || scroll.ScrollableHeight - scroll.VerticalOffset < 40;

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
            if (!ChatMessagesList.IsVisible) return;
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

    private static bool IsAtEnd(ScrollViewer scroll) => scroll.VerticalOffset >= scroll.ScrollableHeight - 0.5;

    private void ChatMessagesList_LayoutUpdated(object? sender, EventArgs e)
    {
        if (!_messagesAwaitPosition || _messagesPositionQueued) return;
        _messagesPositionQueued = true;
        Dispatcher.BeginInvoke(DispatcherPriority.Loaded, () =>
        {
            _messagesPositionQueued = false;
            PositionMessages();
        });
    }

    private void ScrollMessagesToEnd()
    {
        if (_bubbles.Count == 0) return;
        ChatMessagesList.UpdateLayout();
        ChatMessagesList.ScrollIntoView(_bubbles[^1]);
        MessagesScroll?.ScrollToEnd();
        ResetScrollButton();
    }

    private void ChatMessagesScroll_ScrollChanged(object sender, ScrollChangedEventArgs e) => UpdateScrollButton();

    /// <summary>Bubbles up to about 72% of the conversation column (itself at most NoxConversationMaxWidth wide).</summary>
    private void ChatMessagesList_SizeChanged(object sender, SizeChangedEventArgs e)
    {
        double column = Math.Min(e.NewSize.Width - 48, (double)FindResource("NoxConversationMaxWidth"));
        Resources["ChatBubbleMaxWidth"] = Math.Clamp(column * 0.72, 240, 640);
    }

    // ------------------------------------------------------------------ composer

    private void ComposerTextBox_PreviewKeyDown(object sender, KeyEventArgs e)
    {
        // Enter sends, Shift+Enter starts a new line.
        if (e.Key == Key.Enter && (Keyboard.Modifiers & ModifierKeys.Shift) == 0)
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

    private void ComposerTextBox_TextChanged(object sender, TextChangedEventArgs e) => UpdateSendButton();

    private void UpdateSendButton()
    {
        int length = ComposerTextBox.Text.Length;
        bool tooLong = length > ChatService.MaximumTextLength;
        SendMessageButton.IsEnabled = _chatSession is not null && _openConversation is not null && _chatUnavailable is null &&
            !string.IsNullOrWhiteSpace(ComposerTextBox.Text) && !tooLong;

        // Near the limit a counter, beyond it a clear message; both go away with the text.
        if (tooLong)
        {
            ComposerStatusFor(Texts.T("ChatMessageTooLong", ChatService.MaximumTextLength) + " " +
                Texts.T("ChatCharacterCounter", length, ChatService.MaximumTextLength));
            _composerStatusIsLength = true;
        }
        else if (length > ChatService.MaximumTextLength - 1000)
        {
            ComposerStatus.SetResourceReference(TextBlock.ForegroundProperty, "NoxWarningBrush");
            ComposerStatus.Text = Texts.T("ChatCharacterCounter", length, ChatService.MaximumTextLength);
            _composerStatusIsLength = true;
        }
        else if (_composerStatusIsLength)
        {
            ComposerStatus.Text = string.Empty;
            _composerStatusIsLength = false;
        }
    }

    private void SendMessageButton_Click(object sender, RoutedEventArgs e) => _ = SendComposerTextAsync();

    private async Task SendComposerTextAsync()
    {
        if (_chatSession is null || _openConversation is null || !SendMessageButton.IsEnabled) return;
        string text = ComposerTextBox.Text.TrimEnd();
        if (string.IsNullOrWhiteSpace(text)) return;
        string conversation = _openConversation;
        Guid? replyTo = _replyingTo;
        CancelReply();
        ComposerTextBox.Text = string.Empty;
        ComposerStatus.Text = string.Empty;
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

    private void AttachButton_Click(object sender, RoutedEventArgs e)
    {
        var dialog = new OpenFileDialog { Multiselect = true, Title = Texts.T("ChatAttach") };
        if (dialog.ShowDialog(this) == true)
            _ = SendAttachmentsAsync(dialog.FileNames);
    }

    private const int MaximumFilesPerTransfer = 20;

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

    private void ChatPage_DragOver(object sender, DragEventArgs e)
    {
        bool files = e.Data.GetDataPresent(DataFormats.FileDrop) && _openConversation is not null && _chatUnavailable is null;
        e.Effects = files ? DragDropEffects.Copy : DragDropEffects.None;
        ChatDropOverlay.Visibility = files ? Visibility.Visible : Visibility.Collapsed;
        e.Handled = true;
    }

    private void ChatPage_DragLeave(object sender, DragEventArgs e) => ChatDropOverlay.Visibility = Visibility.Collapsed;

    private void ChatPage_Drop(object sender, DragEventArgs e)
    {
        ChatDropOverlay.Visibility = Visibility.Collapsed;
        if (e.Data.GetData(DataFormats.FileDrop) is string[] paths)
            _ = SendAttachmentsAsync(paths.Where(File.Exists).ToList());
    }

    // ------------------------------------------------------------------ bubbles

    private async void ChatMessagesList_ButtonClick(object sender, RoutedEventArgs e)
    {
        if (e.OriginalSource is not Button { Tag: string action, DataContext: ChatBubble bubble } || _chatSession is null) return;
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
                try { Process.Start(new ProcessStartInfo(path) { UseShellExecute = true }); }
                catch (Exception ex) when (ex is System.ComponentModel.Win32Exception or InvalidOperationException) { ComposerStatusFor(GetUserFacingError(ex)); }
                break;
            case "folder" when bubble.LocalPath is { } path:
                ShowInExplorer(path);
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
            var dialog = new OpenFolderDialog { Title = Texts.T("ChooseWhereToSaveTheDecrypted") };
            if (dialog.ShowDialog(this) != true) return;
            directory = dialog.FolderName;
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
            ShowDataTamperingWarning(removedFromServer: true);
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

    private static void ShowInExplorer(string path)
    {
        try
        {
            if (File.Exists(path))
                Process.Start("explorer.exe", $"/select,\"{path}\"");
            else if (Path.GetDirectoryName(path) is { } folder && Directory.Exists(folder))
                Process.Start("explorer.exe", $"\"{folder}\"");
        }
        catch (System.ComponentModel.Win32Exception) { }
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

    private void ChatMenuButton_Click(object sender, RoutedEventArgs e)
    {
        ChatMenu.PlacementTarget = ChatMenuButton;
        ChatMenu.Placement = PlacementMode.Bottom;
        ChatMenu.IsOpen = true;
    }

    private async void VerifyChatFingerprint_Click(object sender, RoutedEventArgs e)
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
            bool accepted = await CheckFingerprintInChatAsync(
                conversation.Username,
                heading: Texts.T("ChatVerifyIdentityOf", conversation.Username),
                message: Texts.T("ChatVerifyFingerprintMessage", conversation.Username),
                formattedFingerprint: unknown.Fingerprint,
                isWarning: false);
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
        bool verified = await CheckFingerprintInChatAsync(
            contact.Username,
            heading: Texts.T("ChatVerifyIdentityOf", contact.Username),
            message: Texts.T("ChatVerifyFingerprintMessage", contact.Username),
            formattedFingerprint: fingerprint,
            isWarning: false);
        if (!verified || _chatSession is null) return;
        _chatSession.Service.MarkVerified(conversation.Username);
        UpdateConversationHeader();
        QueueConversationListRefresh();
    }

    private async void AcceptIdentity_Click(object sender, RoutedEventArgs e)
    {
        if (_chatSession is null || _openConversation is null) return;
        ChatConversation? conversation = _chatSession.Store.Find(_openConversation);
        if (conversation?.PendingIdentity is not { } pending) return;
        bool trusted = await CheckFingerprintInChatAsync(
            conversation.Username,
            heading: Texts.T("ChatIdentityChanged", conversation.Username),
            message: Texts.T("RecipientKeysChanged", conversation.Username) + " " + Texts.T("VerifyTheNewFingerprintWithThe"),
            formattedFingerprint: pending.Fingerprint,
            isWarning: true);
        if (!trusted || _chatSession is null) return;
        try
        {
            await _chatSession.Service.AcceptPendingIdentityAsync(conversation.Username);
            _outdatedRecipients.Remove(conversation.Username);
            RefreshTrustedContactsList();
            OpenConversation(conversation.Username);
        }
        catch (Exception ex)
        {
            ComposerStatusFor(GetUserFacingError(ex));
        }
    }

    private void IgnoreIdentity_Click(object sender, RoutedEventArgs e)
    {
        if (_chatSession is null || _openConversation is null) return;
        _chatSession.Service.IgnorePendingIdentity(_openConversation);
        OpenConversation(_openConversation);
    }

    private void ClearChat_Click(object sender, RoutedEventArgs e)
    {
        if (_chatSession is null || _openConversation is null) return;
        if (!ConfirmAction(this, Texts.T("ChatClearConfirm", _openConversation), Texts.T("ChatClear"), Texts.T("ChatClear"))) return;
        _chatSession.Service.ClearConversation(_openConversation);
        OpenConversation(_openConversation);
    }

    private void DeleteChat_Click(object sender, RoutedEventArgs e)
    {
        if (_chatSession is null || _openConversation is null) return;
        if (!ConfirmAction(this, Texts.T("ChatDeleteConfirm", _openConversation), Texts.T("ChatDelete"), Texts.T("ChatDelete"))) return;
        _chatSession.Service.DeleteConversation(_openConversation);
        CloseConversation();
        ShowHome();
        RefreshConversationList();
    }

    // ------------------------------------------------------------------ new chat

    /// <summary>The "+" of the sidebar: back to "Your chats", with the focus in the username bar.</summary>
    private void NewChatButton_Click(object sender, RoutedEventArgs e)
    {
        if (_chatSession is null || _session is null || _vault is null) return;
        CloseConversation();
        ShowHome();
        FocusNewChatBar();
    }

    /// <summary>Puts the cursor in the "New chat" bar once "Your chats" is laid out.</summary>
    private void FocusNewChatBar() =>
        Dispatcher.BeginInvoke(DispatcherPriority.Input, () =>
        {
            if (!HomePanel.IsVisible || !NewChatUsernameBox.IsEnabled) return;
            NewChatUsernameBox.Focus();
            Keyboard.Focus(NewChatUsernameBox);
            NewChatUsernameBox.SelectAll();
        });

    private void NewChatUsernameBox_TextChanged(object sender, TextChangedEventArgs e)
    {
        string text = NewChatUsernameBox.Text;
        string cleaned = NewChatInput.Clean(text);
        if (cleaned != text)
        {
            int caret = Math.Max(0, NewChatUsernameBox.CaretIndex - (text.Length - cleaned.Length));
            NewChatUsernameBox.Text = cleaned; // raises TextChanged again with the clean text
            NewChatUsernameBox.CaretIndex = Math.Min(caret, cleaned.Length);
            return;
        }
        NewChatPlaceholder.Visibility = cleaned.Length == 0 ? Visibility.Visible : Visibility.Collapsed;
        NewChatStartButton.IsEnabled = cleaned.Length > 0 && !_newChatBusy;
        if (!_newChatBusy) SetNewChatStatus(null);
    }

    private void NewChatUsernameBox_PreviewKeyDown(object sender, KeyEventArgs e)
    {
        if (e.Key == Key.Enter)
        {
            e.Handled = true;
            if (NewChatStartButton.IsEnabled) _ = StartNewChatFromBarAsync();
        }
        else if (e.Key == Key.Escape && NewChatUsernameBox.Text.Length > 0)
        {
            e.Handled = true;
            NewChatUsernameBox.Clear();
        }
    }

    private void NewChatStartButton_Click(object sender, RoutedEventArgs e) => _ = StartNewChatFromBarAsync();

    private bool _newChatBusy;

    /// <summary>Starts the chat with the username of the bar; problems are shown under the bar, not in a dialog.</summary>
    private async Task StartNewChatFromBarAsync()
    {
        string username = NewChatInput.Clean(NewChatUsernameBox.Text);
        if (username.Length == 0 || _newChatBusy) return;
        _newChatBusy = true;
        NewChatUsernameBox.IsEnabled = NewChatStartButton.IsEnabled = false;
        NewChatStatus.Text = Texts.T("ChatNewChecking", username);
        NewChatStatus.SetResourceReference(TextBlock.ForegroundProperty, "NoxTextMutedBrush");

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
        if (HomePanel.IsVisible)
        {
            NewChatUsernameBox.Focus();
            NewChatUsernameBox.SelectAll();
        }
    }

    /// <summary>Under the bar: the explanation, or the problem of the last attempt.</summary>
    private void SetNewChatStatus(string? error)
    {
        NewChatStatus.Text = error ?? Texts.T("ChatNewExplanation");
        NewChatStatus.SetResourceReference(TextBlock.ForegroundProperty, error is null ? "NoxTextMutedBrush" : "NoxErrorTextBrush");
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
            // A contact trusted with the fingerprint dialog (now or earlier, e.g. for files) is verified;
            // one added automatically by an incoming message stays "to verify".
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
            ReportNewChatError(ex.Message, showError);
            return false;
        }
        catch (Exception ex)
        {
            ReportNewChatError(GetUserFacingError(ex), showError);
            return false;
        }
        finally
        {
            NewChatButton.IsEnabled = true;
        }
    }

    private void ReportNewChatError(string message, Action<string>? showError)
    {
        if (showError is not null) showError(message);
        else ShowNoticeDialog(Texts.T("ChatNew"), message);
    }

    /// <summary>Message with a single "Close" button, in the NOX style (not the Windows message box).</summary>
    private void ShowNoticeDialog(string title, string message)
    {
        var dialog = new Window
        {
            Owner = this,
            Title = title,
            Width = 400,
            SizeToContent = SizeToContent.Height,
            WindowStartupLocation = WindowStartupLocation.CenterOwner,
            ResizeMode = ResizeMode.NoResize,
            ShowInTaskbar = false,
            Background = (Brush)FindResource("AppBackgroundBrush"),
            Foreground = (Brush)FindResource("TextPrimaryBrush")
        };
        dialog.SourceInitialized += (_, _) => ApplyNativeTitleBarColors(dialog);
        var panel = new StackPanel { Margin = new Thickness(18) };
        panel.Children.Add(new TextBlock { Text = message, TextWrapping = TextWrapping.Wrap, FontSize = 15 });
        var close = new Button { Content = Texts.T("Close"), IsDefault = true, IsCancel = true, HorizontalAlignment = HorizontalAlignment.Right,
            Margin = new Thickness(0, 14, 0, 0), Padding = new Thickness(18, 0, 18, 0) };
        close.Click += (_, _) => dialog.Close();
        panel.Children.Add(close);
        Views.WindowLayout.FitDialog(dialog, panel);
        dialog.Loaded += (_, _) => close.Focus();
        dialog.ShowDialog();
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
        _shownUnread = -1;
        UpdateUnreadBadge();
        UpdateSettingsPage();
        NewChatStatus.Text = Texts.Refresh(NewChatStatus.Text);
    }
}
