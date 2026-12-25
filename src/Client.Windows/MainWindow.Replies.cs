using Client.Core.Chat;
using System.Runtime.InteropServices;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Controls.Primitives;
using System.Windows.Input;
using System.Windows.Media;
using System.Windows.Threading;

namespace Client.Windows;

/// <summary>
/// Replies: the message being answered, shown above the composer; the way from a quote to the original and back; the
/// menu of a message.
/// </summary>
public partial class MainWindow
{
    private Guid? _replyingTo;
    private bool _newMessagesBelow;
    // Replies left by clicking their quotes, the last one at the end: the button at the bottom leads back to them.
    private readonly List<Guid> _replyTrail = [];
    private ChatBubble? _highlighted;
    private bool _movingMessages;
    private readonly DispatcherTimer _highlightTimer = new() { Interval = TimeSpan.FromSeconds(1.8) };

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

    private void ReplyCancel_Click(object sender, RoutedEventArgs e)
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

        Visibility visibility = message is null ? Visibility.Collapsed : Visibility.Visible;
        if (ReplyBar.Visibility == visibility) return;
        // The bar takes its height from the messages: the last one stays in view if it was.
        bool atEnd = !_messagesAwaitPosition && _bubbles.Count > 0 && IsScrolledToEnd();
        ReplyBar.Visibility = visibility;
        if (atEnd) ScrollMessagesToEnd();
    }

    // ------------------------------------------------------------------ to the original and back

    private void GoToQuoted(ChatBubble reply)
    {
        if (reply.QuotedId is not Guid quoted) return;
        if (!GoToMessage(quoted))
        {
            _composerStatusIsLength = false;
            ComposerStatus.SetResourceReference(TextBlock.ForegroundProperty, "NoxTextMutedBrush");
            ComposerStatus.Text = Texts.T("ChatQuoteNotHereExplanation");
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

    /// <summary>
    /// Puts a message in the middle of the list, before the next frame; one already in view stays where it is. The list
    /// is virtualized and the heights of the messages never laid out are estimates, so the position is corrected until
    /// it holds.
    /// </summary>
    private void ScrollToBubble(ChatBubble bubble)
    {
        ChatMessagesList.UpdateLayout();
        if (MessagesScroll is not { } scroll || BoundsInView(bubble) is { } shown && shown.Top >= 0 && shown.Bottom <= scroll.ViewportHeight)
            return;
        MoveMessages(() =>
        {
            for (int pass = 0; pass < 8; pass++)
            {
                if (BoundsInView(bubble) is not { } bounds)
                {
                    ChatMessagesList.ScrollIntoView(bubble);
                    ChatMessagesList.UpdateLayout();
                    continue;
                }
                // One taller than the list is read from its beginning.
                double wanted = Math.Max(12, (scroll.ViewportHeight - bounds.Height) / 2);
                double offset = Math.Clamp(scroll.VerticalOffset + bounds.Top - wanted, 0, scroll.ScrollableHeight);
                if (Math.Abs(offset - scroll.VerticalOffset) < 1) return;
                scroll.ScrollToVerticalOffset(offset);
                ChatMessagesList.UpdateLayout();
            }
        });
    }

    /// <summary>Scrolls in several steps: the button at the bottom ignores the positions on the way.</summary>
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
    }

    /// <summary>Where a message is relative to the visible part of the list, null when it is not laid out.</summary>
    private Rect? BoundsInView(ChatBubble bubble)
    {
        if (MessagesScroll is not { } scroll ||
            ChatMessagesList.ItemContainerGenerator.ContainerFromItem(bubble) is not FrameworkElement { IsVisible: true } container ||
            !scroll.IsAncestorOf(container))
            return null;
        // The padding of the list is around the visible part, not in it.
        return Rect.Offset(container.TransformToAncestor(scroll).TransformBounds(new Rect(container.RenderSize)), -scroll.Padding.Left, -scroll.Padding.Top);
    }

    private bool IsInView(Guid localId) =>
        FindBubble(localId) is { } bubble && BoundsInView(bubble) is { } bounds && MessagesScroll is { } scroll &&
        Math.Min(bounds.Bottom, scroll.ViewportHeight) - Math.Max(bounds.Top, 0) >= Math.Min(bounds.Height, 24);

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
        NewMessagesText.Visibility = _newMessagesBelow ? Visibility.Visible : Visibility.Collapsed;
        BackToReplyText.Visibility = _newMessagesBelow ? Visibility.Collapsed : Visibility.Visible;
        NewMessagesButton.Visibility = _newMessagesBelow || _replyTrail.Count > 0 ? Visibility.Visible : Visibility.Collapsed;
    }

    private void NewMessagesButton_Click(object sender, RoutedEventArgs e)
    {
        if (_newMessagesBelow || _replyTrail.Count == 0 || !GoToMessage(_replyTrail[^1]))
            ScrollMessagesToEnd();
        else
            UpdateScrollButton();
    }

    // ------------------------------------------------------------------ menu of a message

    /// <summary>"Reply" and "Copy" in place of the menu of the text box, which only copies the selection.</summary>
    private void ChatMessagesList_PreviewMouseRightButtonUp(object sender, MouseButtonEventArgs e)
    {
        if (e.OriginalSource is not DependencyObject source || BubbleOf(source) is not { IsMessage: true } bubble) return;
        e.Handled = true;

        var menu = new ContextMenu { PlacementTarget = ChatMessagesList, Placement = PlacementMode.MousePoint };
        if (bubble.CanReply && ComposerTextBox.IsEnabled)
            menu.Items.Add(BubbleMenuItem("ChatReply", "NoxIconReply", () => StartReply(bubble)));
        if (bubble.IsText)
        {
            string selection = AncestorOrSelf<TextBox>(source)?.SelectedText ?? string.Empty;
            menu.Items.Add(BubbleMenuItem("Copy", "NoxIconCopy", () => CopyText(selection.Length > 0 ? selection : bubble.Text)));
        }
        menu.IsOpen = menu.Items.Count > 0;
    }

    private MenuItem BubbleMenuItem(string textKey, string iconKey, Action action)
    {
        var icon = new System.Windows.Shapes.Path { Style = (Style)FindResource("NoxIconPath"), Data = (Geometry)FindResource(iconKey) };
        var item = new MenuItem { Header = Texts.T(textKey), Icon = new Viewbox { Child = icon } };
        item.Click += (_, _) => action();
        return item;
    }

    private void CopyText(string text)
    {
        try { Clipboard.SetText(text); }
        catch (COMException ex) { ComposerStatusFor(GetUserFacingError(ex)); } // another program holds the clipboard
    }

    private static ChatBubble? BubbleOf(DependencyObject source) =>
        (source as FrameworkElement)?.DataContext as ChatBubble ?? (source as FrameworkContentElement)?.DataContext as ChatBubble;

    private static T? AncestorOrSelf<T>(DependencyObject? element) where T : DependencyObject
    {
        while (element is not null and not T)
            element = element is Visual ? VisualTreeHelper.GetParent(element) : LogicalTreeHelper.GetParent(element);
        return element as T;
    }
}
