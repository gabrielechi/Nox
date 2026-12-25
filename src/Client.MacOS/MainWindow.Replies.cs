using Avalonia;
using Avalonia.Controls;
using Avalonia.Input;
using Avalonia.Interactivity;
using Avalonia.Media;
using Avalonia.Threading;
using Avalonia.VisualTree;
using Client.Core;
using Client.Core.Chat;

namespace Client.MacOS;

/// <summary>
/// Replies: the message being answered, shown above the composer; the way from a quote to the original and back; the
/// menu of a message. Same behaviour as the Windows client.
/// </summary>
public partial class MainWindow
{
    private Guid? _replyingTo;
    private bool _newMessagesBelow;
    // Replies left by clicking their quotes, the last one at the end: the button at the bottom leads back to them.
    private readonly List<Guid> _replyTrail = [];
    private ChatBubble? _highlighted;
    private readonly DispatcherTimer _highlightTimer = new() { Interval = TimeSpan.FromSeconds(1.8) };
    // The place being read: a message and where it starts in the list (no message: the end), at a scroll offset.
    private (ChatBubble? Bubble, double Top, double Offset)? _reading;
    private bool _movingMessages;

    // ------------------------------------------------------------------ answering

    private void StartReply(ChatBubble bubble)
    {
        if (!bubble.CanReply || !ComposerTextBox.IsEnabled) return;
        _replyingTo = bubble.LocalId;
        ShowReplyBar();
        ComposerTextBox.Focus();
    }

    private void CancelReply()
    {
        _replyingTo = null;
        ShowReplyBar();
    }

    private void ReplyCancel_Click(object? sender, RoutedEventArgs e)
    {
        CancelReply();
        ComposerTextBox.Focus();
    }

    /// <summary>Shows the message being answered, or hides the bar (also when that message was cleared meanwhile).</summary>
    private void ShowReplyBar()
    {
        ChatMessage? message = _replyingTo is Guid id ? _chatSession?.Store.FindMessage(id) : null;
        if (message is null) _replyingTo = null;
        else
        {
            ChatQuote quote = ChatQuote.Of(message, _chatSession!.Service.IsSelf(message.Conversation));
            ReplyBarTitle.Text = quote.FromMe ? Texts.T("ChatReplyToYourself") : Texts.T("ChatReplyTo", message.Conversation);
            ReplyBarText.Text = ChatFormat.QuoteText(quote);
        }

        if (ReplyBar.IsVisible == message is not null) return;
        // The bar takes its height from the messages: the last one stays in view if it was.
        bool atEnd = !_messagesAwaitPosition && _bubbles.Count > 0 && IsScrolledToEnd();
        ReplyBar.IsVisible = message is not null;
        if (atEnd) ScrollMessagesToEnd();
    }

    // ------------------------------------------------------------------ to the original and back

    private void GoToQuoted(ChatBubble reply)
    {
        if (reply.QuotedId is not Guid quoted) return;
        if (!GoToMessage(quoted))
        {
            _composerStatusIsLength = false;
            SetComposerStatus(Texts.T("ChatQuoteNotHereExplanation"), "NoxTextMutedBrush");
            return;
        }
        _replyTrail.Remove(reply.LocalId);
        _replyTrail.Add(reply.LocalId);
        UpdateScrollButton();
    }

    /// <summary>Scrolls to a message of the open conversation and lights it up. False when it is not in the list.</summary>
    private bool GoToMessage(Guid localId)
    {
        if (FindBubble(localId) is not { } bubble) return false;
        ScrollToBubble(bubble);
        EndHighlight();
        _highlighted = bubble;
        bubble.IsHighlighted = true;
        _highlightTimer.Start();
        return true;
    }

    private void EndHighlight()
    {
        _highlightTimer.Stop();
        if (_highlighted is not null) _highlighted.IsHighlighted = false;
        _highlighted = null;
    }

    private ChatBubble? FindBubble(Guid localId) =>
        _bubbles.FirstOrDefault(bubble => bubble.IsMessage && bubble.LocalId == localId);

    /// <summary>Puts a message in the middle of the list, before the next frame; one already in view stays where it is.</summary>
    private void ScrollToBubble(ChatBubble bubble)
    {
        ChatMessagesList.UpdateLayout();
        if (MessagesScroll is not { } scroll || BoundsInView(bubble) is { } shown && shown.Top >= 0 && shown.Bottom <= scroll.Viewport.Height)
            return;
        // One taller than the list is read from its beginning.
        MoveMessages(() => PlaceBubble(bubble, height => Math.Max(12, (scroll.Viewport.Height - height) / 2)));
    }

    /// <summary>
    /// Scrolls until a message starts at the wanted distance from the top of the list. The list is virtualized and the
    /// heights of the messages never laid out are estimates, so the position is corrected until it holds.
    /// </summary>
    private void PlaceBubble(ChatBubble bubble, Func<double, double> wantedTop)
    {
        int index = _bubbles.IndexOf(bubble);
        if (index < 0 || MessagesScroll is not { } scroll) return;
        for (int pass = 0; pass < 10; pass++)
        {
            if (BoundsInView(bubble) is not { } bounds)
            {
                // The panel guesses the position from the messages on screen: from far away the error can put it before
                // the beginning of the list, where it cannot scroll. So it first goes roughly there.
                scroll.Offset = scroll.Offset.WithY(Math.Max(0, scroll.Extent.Height * index / _bubbles.Count - scroll.Viewport.Height / 2));
                ChatMessagesList.UpdateLayout();
                ChatMessagesList.ScrollIntoView(index);
                ChatMessagesList.UpdateLayout();
                continue;
            }
            if (scroll.Offset.Y + bounds.Top < -1)
            {
                // Ended there all the same: laid out again from the first message.
                scroll.Offset = scroll.Offset.WithY(0);
                ChatMessagesList.ItemsPanelRoot?.InvalidateMeasure();
                ChatMessagesList.UpdateLayout();
                continue;
            }
            double offset = Math.Clamp(scroll.Offset.Y + bounds.Top - wantedTop(bounds.Height), 0, Math.Max(0, scroll.Extent.Height - scroll.Viewport.Height));
            if (Math.Abs(offset - scroll.Offset.Y) < 1) return;
            scroll.Offset = scroll.Offset.WithY(offset);
            ChatMessagesList.UpdateLayout();
        }
    }

    // ------------------------------------------------------------------ reading position

    /// <summary>Scrolls in several steps: the positions on the way are nobody's reading position.</summary>
    private void MoveMessages(Action scroll)
    {
        _movingMessages = true;
        try
        {
            scroll();
        }
        finally
        {
            _movingMessages = false;
        }
        KeepReadingPosition();
    }

    /// <summary>
    /// When messages on screen change height (window resized, a file now saved) the panel guesses its position again from
    /// the average height, and in a long conversation can end hundreds of messages away. So after every layout the place
    /// being read is remembered, and put back if it moved without a scroll.
    /// </summary>
    private void KeepReadingPosition()
    {
        if (_movingMessages || _messagesAwaitPosition || _bubbles.Count == 0 || !ChatMessagesList.IsEffectivelyVisible || MessagesScroll is not { } scroll) return;
        if (_reading is { } reading && Math.Abs(reading.Offset - scroll.Offset.Y) < 0.5 && (reading.Bubble is null || _bubbles.Contains(reading.Bubble)))
        {
            bool moved = reading.Bubble is null ? !IsAtEnd(scroll)
                : BoundsInView(reading.Bubble) is not { } bounds || Math.Abs(bounds.Top - reading.Top) > 1;
            if (!moved) return;
            _reading = null;
            MoveMessages(() =>
            {
                if (reading.Bubble is null) ScrollToEndOfMessages();
                else PlaceBubble(reading.Bubble, _ => reading.Top);
            });
            UpdateScrollButton();
            return;
        }
        if (IsAtEnd(scroll))
        {
            _reading = (null, 0, scroll.Offset.Y);
            return;
        }
        // The first message that starts in view; the one that fills it when none does.
        var inView = ChatMessagesList.GetRealizedContainers().Select(container => container.DataContext).OfType<ChatBubble>()
            .Select(bubble => (Bubble: bubble, Bounds: BoundsInView(bubble)))
            .Where(item => item.Bounds is { } bounds && bounds.Bottom > 0 && bounds.Top < scroll.Viewport.Height)
            .OrderBy(item => item.Bounds!.Value.Top < 0).ThenBy(item => item.Bounds!.Value.Top).ToList();
        _reading = inView.Count == 0 ? null : (inView[0].Bubble, inView[0].Bounds!.Value.Top, scroll.Offset.Y);
    }

    /// <summary>Where a message is relative to the visible part of the list, null when it is not laid out.</summary>
    private Rect? BoundsInView(ChatBubble bubble)
    {
        if (MessagesScroll is not { } scroll || ChatMessagesList.ContainerFromItem(bubble) is not { IsEffectivelyVisible: true } container ||
            container.TranslatePoint(default, scroll) is not { } origin)
            return null;
        return new Rect(origin, container.Bounds.Size);
    }

    private bool IsInView(Guid localId) =>
        FindBubble(localId) is { } bubble && BoundsInView(bubble) is { } bounds && MessagesScroll is { } scroll &&
        Math.Min(bounds.Bottom, scroll.Viewport.Height) - Math.Max(bounds.Top, 0) >= Math.Min(bounds.Height, 24);

    // ------------------------------------------------------------------ button at the bottom of the messages

    private void ShowNewMessagesBelow()
    {
        _newMessagesBelow = true;
        UpdateScrollButton();
    }

    private void ResetScrollButton()
    {
        _newMessagesBelow = false;
        _replyTrail.Clear();
        UpdateScrollButton();
    }

    /// <summary>"New messages", or "Back to the reply" while the reply left through its quote is out of sight.</summary>
    private void UpdateScrollButton()
    {
        if (_movingMessages) return;
        if (_newMessagesBelow || _replyTrail.Count > 0)
        {
            if (IsScrolledToEnd())
            {
                _newMessagesBelow = false;
                _replyTrail.Clear();
            }
            while (_replyTrail.Count > 0 && IsInView(_replyTrail[^1]))
                _replyTrail.RemoveAt(_replyTrail.Count - 1);
        }
        NewMessagesText.IsVisible = _newMessagesBelow;
        BackToReplyText.IsVisible = !_newMessagesBelow;
        NewMessagesButton.IsVisible = _newMessagesBelow || _replyTrail.Count > 0;
    }

    private void NewMessagesButton_Click(object? sender, RoutedEventArgs e)
    {
        if (_newMessagesBelow || _replyTrail.Count == 0 || !GoToMessage(_replyTrail[^1]))
            ScrollMessagesToEnd();
        else
            UpdateScrollButton();
    }

    // ------------------------------------------------------------------ menu of a message

    /// <summary>"Reply" and "Copy" in place of the menu of the text, which only copies the selection.</summary>
    private void ChatMessagesList_ContextRequested(object? sender, ContextRequestedEventArgs e)
    {
        if (e.Source is not Control { DataContext: ChatBubble { IsMessage: true } bubble } source) return;
        e.Handled = true;

        var menu = new MenuFlyout();
        if (bubble.CanReply && ComposerTextBox.IsEnabled)
            menu.Items.Add(BubbleMenuItem("ChatReply", () => StartReply(bubble)));
        if (bubble.IsText)
        {
            SelectableTextBlock? text = source as SelectableTextBlock ?? source.FindAncestorOfType<SelectableTextBlock>();
            string selection = text?.SelectedText ?? string.Empty;
            menu.Items.Add(BubbleMenuItem("Copy", () => _ = Clipboard?.SetTextAsync(selection.Length > 0 ? selection : bubble.Text)));
        }
        if (menu.Items.Count > 0) menu.ShowAt(source, showAtPointer: true);
    }

    private static MenuItem BubbleMenuItem(string textKey, Action action)
    {
        var item = new MenuItem { Header = Texts.T(textKey) };
        item.Click += (_, _) => action();
        return item;
    }
}
