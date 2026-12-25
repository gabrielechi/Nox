using System.Security.Cryptography;
using Avalonia;
using Avalonia.Controls;
using Avalonia.Input;
using Avalonia.Interactivity;
using Avalonia.Media;
using Avalonia.Media.Imaging;
using Avalonia.Platform.Storage;
using Avalonia.Threading;
using Client.Core;
using Client.Core.Chat;
using Client.MacOS.Services;

namespace Client.MacOS.Views;

/// <summary>
/// The photos and videos of a conversation, over the whole window, same behaviour as the Windows viewer: one at a time,
/// with the arrows to the others, zoom (wheel, pinch, double click, + and −) and "Save a copy". Videos play in the player
/// of macOS (<see cref="MacVideoPlayer"/>), with its own controls.
/// </summary>
public partial class MediaViewer : UserControl
{
    private readonly ViewerZoom _zoom = new();
    private readonly DispatcherTimer _videoTimer = new() { Interval = TimeSpan.FromMilliseconds(250) };
    private readonly DispatcherTimer _statusTimer = new() { Interval = TimeSpan.FromSeconds(4) };
    private ChatMediaStore? _store;
    private IReadOnlyList<ChatMediaItem> _items = [];
    private int _index;
    private CancellationTokenSource? _opening;
    private MacVideoPlayer? _video;
    private string? _videoPath;
    private Point? _dragFrom;
    private IInputElement? _focusBefore;

    public MediaViewer()
    {
        InitializeComponent();
        _videoTimer.Tick += (_, _) => CheckVideo();
        _statusTimer.Tick += (_, _) => ShowStatus(null);
        Stage.SizeChanged += (_, _) => PlacePhoto();
        Stage.PointerWheelChanged += Stage_PointerWheelChanged;
        Stage.PointerPressed += Stage_PointerPressed;
        Stage.PointerMoved += Stage_PointerMoved;
        Stage.PointerReleased += (_, e) => e.Pointer.Capture(null);
        Stage.PointerCaptureLost += (_, _) => _dragFrom = null;
        Stage.AddHandler(Gestures.PointerTouchPadGestureMagnifyEvent, Stage_Magnify);
    }

    /// <summary>Folder the "Save a copy" dialog starts from; null for the last one used.</summary>
    internal Func<string?>? SaveFolder { get; set; }

    /// <summary>Chooses where to save a copy (replaced by the tests).</summary>
    internal Func<ChatMediaItem, Task<string?>>? ChooseDestination { get; set; }

    internal bool IsOpen => IsVisible;

    internal ChatMediaItem? Current => IsOpen && _index < _items.Count ? _items[_index] : null;

    internal void Open(ChatMediaStore store, IReadOnlyList<ChatMediaItem> items, int index)
    {
        if (items.Count == 0) return;
        if (!IsOpen) _focusBefore = TopLevel.GetTopLevel(this)?.FocusManager?.GetFocusedElement();
        _store = store;
        _items = items;
        IsVisible = true;
        Focus();
        ShowItem(Math.Clamp(index, 0, items.Count - 1));
    }

    internal void Close()
    {
        if (!IsOpen) return;
        Clear();
        IsVisible = false;
        _items = [];
        if (_focusBefore is Control { IsEffectivelyVisible: true } before) before.Focus();
        _focusBefore = null;
    }

    // ------------------------------------------------------------------ one item

    private void Clear()
    {
        _opening?.Cancel();
        _opening = null;
        CloseVideo();
        var photo = Photo.Source as IDisposable;
        Photo.Source = null;
        photo?.Dispose();
        _dragFrom = null;
        Stage.Cursor = null;
        MessagePanel.IsVisible = false;
        ShowStatus(null);
    }

    private async void ShowItem(int index)
    {
        Clear();
        _index = index;
        ChatMediaItem item = _items[index];
        NameText.Text = item.File.FileName;
        ToolTip.SetTip(NameText, item.File.FileName);
        DetailsText.Text = item.Details;
        CounterText.Text = _items.Count > 1 ? $"{index + 1} / {_items.Count}" : string.Empty;
        PreviousButton.IsVisible = index > 0;
        NextButton.IsVisible = index < _items.Count - 1;
        // An arrow that just went away had the focus: the keyboard keeps working.
        if (!IsKeyboardFocusWithin) Focus();

        var opening = _opening = new CancellationTokenSource();
        CancellationToken token = opening.Token;
        try
        {
            _ = ShowOpeningAsync(token);
            switch (item.Kind)
            {
                case ChatMedia.Image:
                    Bitmap photo = await Task.Run(async () => PhotoDecoder.Decode(await _store!.ReadAsync(item.File, token)), token);
                    if (token.IsCancellationRequested)
                    {
                        photo.Dispose();
                        return;
                    }
                    ShowPhoto(photo);
                    break;
                case ChatMedia.Video when MacVideoPlayer.IsAvailable:
                    string path = await _store!.OpenForPlaybackAsync(item.File, token);
                    if (token.IsCancellationRequested)
                    {
                        _store.ClosePlayback(path);
                        return;
                    }
                    ShowVideo(path);
                    break;
                default:
                    ShowMessage(Texts.T("MediaCannotShow"), item);
                    break;
            }
        }
        catch (OperationCanceledException) { }
        catch (Exception ex) when (ex is IOException or UnauthorizedAccessException or CryptographicException or InvalidOperationException
                                       or OutOfMemoryException or ArgumentException)
        {
            if (token.IsCancellationRequested) return;
            ShowMessage(ex is FileNotFoundException or DirectoryNotFoundException ? Texts.T("ChatFileNoLongerOnDevice")
                : Texts.ErrorOr(ex.Message, "MediaCannotShow"), item);
        }
        finally
        {
            // Ends "Opening…"; the item itself is shown by now.
            if (_opening == opening) _opening = null;
            await opening.CancelAsync();
        }
    }

    /// <summary>A big file takes a moment: said only then, without a flash for the others.</summary>
    private async Task ShowOpeningAsync(CancellationToken token)
    {
        try { await Task.Delay(300, token); }
        catch (OperationCanceledException) { return; }
        ShowMessage(Texts.T("MediaOpening"), null);
    }

    private void ShowMessage(string text, ChatMediaItem? failed)
    {
        MessageText.Text = text;
        MessageIcon.IsVisible = failed is not null;
        if (failed is not null &&
            this.TryFindResource(failed.Kind switch { ChatMedia.Image => "NoxIconImage", ChatMedia.Video => "NoxIconVideo", _ => "NoxIconFile" }, out object? icon))
            MessageIconPath.Data = icon as Geometry;
        MessagePanel.IsVisible = true;
    }

    // ------------------------------------------------------------------ photo

    private void ShowPhoto(Bitmap photo)
    {
        MessagePanel.IsVisible = false;
        _zoom.Reset();
        Photo.Source = photo;
        PlacePhoto();
    }

    /// <summary>The whole photo in view, never larger than its pixels; then the zoom.</summary>
    private void PlacePhoto()
    {
        if (Photo.Source is not Bitmap photo || Stage.Bounds.Width < 1 || Stage.Bounds.Height < 1) return;
        double pixel = 1 / (TopLevel.GetTopLevel(this)?.RenderScaling ?? 1), width = photo.PixelSize.Width * pixel, height = photo.PixelSize.Height * pixel;
        double fit = Math.Min(1, Math.Min(Stage.Bounds.Width / width, Stage.Bounds.Height / height));
        Photo.Width = width * fit;
        Photo.Height = height * fit;
        _zoom.SetSizes(Stage.Bounds.Width, Stage.Bounds.Height, Photo.Width, Photo.Height);
        ApplyZoom();
    }

    private void ApplyZoom()
    {
        Photo.RenderTransform = new MatrixTransform(Matrix.CreateScale(_zoom.Zoom, _zoom.Zoom) * Matrix.CreateTranslation(_zoom.X, _zoom.Y));
        Stage.Cursor = _zoom.IsZoomed && Photo.Source is not null ? new Cursor(StandardCursorType.SizeAll) : null;
    }

    private Point FromCentre(PointerEventArgs e)
    {
        Point point = e.GetPosition(Stage);
        return new Point(point.X - Stage.Bounds.Width / 2, point.Y - Stage.Bounds.Height / 2);
    }

    private void Stage_PointerWheelChanged(object? sender, PointerWheelEventArgs e)
    {
        e.Handled = true;
        if (Photo.Source is null) return;
        Point point = FromCentre(e);
        _zoom.ZoomBy(e.Delta.Y, point.X, point.Y);
        ApplyZoom();
    }

    /// <summary>Two fingers opening or closing on the trackpad.</summary>
    private void Stage_Magnify(object? sender, PointerDeltaEventArgs e)
    {
        e.Handled = true;
        if (Photo.Source is null) return;
        Point point = FromCentre(e);
        _zoom.ZoomTo(_zoom.Zoom * Math.Max(0.1, 1 + e.Delta.X), point.X, point.Y);
        ApplyZoom();
    }

    private void Stage_PointerPressed(object? sender, PointerPressedEventArgs e)
    {
        if (Photo.Source is null || !e.GetCurrentPoint(Stage).Properties.IsLeftButtonPressed) return;
        if (e.ClickCount == 2)
        {
            Point point = FromCentre(e);
            _zoom.Toggle(point.X, point.Y);
            ApplyZoom();
        }
        else if (_zoom.IsZoomed)
        {
            e.Pointer.Capture(Stage);
            _dragFrom = e.GetPosition(Stage);
        }
    }

    private void Stage_PointerMoved(object? sender, PointerEventArgs e)
    {
        if (_dragFrom is not { } from) return;
        Point point = e.GetPosition(Stage);
        _dragFrom = point;
        _zoom.MoveBy(point.X - from.X, point.Y - from.Y);
        ApplyZoom();
    }

    // ------------------------------------------------------------------ video

    private void ShowVideo(string path)
    {
        MessagePanel.IsVisible = false;
        _videoPath = path;
        VideoHost.Child = _video = new MacVideoPlayer(path);
        _videoTimer.Start();
    }

    /// <summary>A format macOS does not play (AVI, MKV, WMV, …) is known only once the player has read the file.</summary>
    private void CheckVideo()
    {
        if (_video?.State is not { } state || state == MacVideoPlayer.PlayerState.Loading) return;
        _videoTimer.Stop();
        if (state != MacVideoPlayer.PlayerState.Failed || Current is not { } item) return;
        CloseVideo();
        ShowMessage(Texts.T("MediaCannotShow"), item);
    }

    private void CloseVideo()
    {
        _videoTimer.Stop();
        _video?.Stop();
        _video = null;
        VideoHost.Child = null;
        if (_videoPath is { } path)
        {
            // On macOS and Linux a file can be deleted while the player still has it open.
            _videoPath = null;
            _store?.ClosePlayback(path);
        }
    }

    // ------------------------------------------------------------------ save a copy

    private void SaveCopy_Click(object? sender, RoutedEventArgs e) => _ = SaveCopyAsync();

    private async Task SaveCopyAsync()
    {
        if (Current is not { } item || _store is not { } store || !SaveCopyButton.IsEnabled) return;
        SaveCopyButton.IsEnabled = false;
        try
        {
            if (await (ChooseDestination ?? AskDestinationAsync)(item) is not { } destination) return;
            await store.CopyToAsync(item.File, destination);
            ShowStatus(Texts.T("MediaCopySaved", destination));
        }
        catch (Exception ex) when (ex is IOException or UnauthorizedAccessException or CryptographicException or InvalidOperationException)
        {
            ShowStatus(ex is FileNotFoundException ? Texts.T("ChatFileNoLongerOnDevice") : Texts.T("MediaCopyFailed", ex.Message));
        }
        finally
        {
            SaveCopyButton.IsEnabled = true;
            if (IsOpen && !IsKeyboardFocusWithin) Focus();
        }
    }

    private async Task<string?> AskDestinationAsync(ChatMediaItem item)
    {
        if (TopLevel.GetTopLevel(this)?.StorageProvider is not { } storage) return null;
        IStorageFile? file = await storage.SaveFilePickerAsync(new FilePickerSaveOptions
        {
            Title = Texts.T("MediaSaveCopy"),
            SuggestedFileName = item.File.FileName,
            SuggestedStartLocation = SaveFolder?.Invoke() is { } folder ? await storage.TryGetFolderFromPathAsync(folder) : null
        });
        return file?.TryGetLocalPath();
    }

    private void ShowStatus(string? text)
    {
        _statusTimer.Stop();
        StatusPanel.IsVisible = text is not null && IsOpen;
        StatusText.Text = text ?? string.Empty;
        if (text is not null) _statusTimer.Start();
    }

    // ------------------------------------------------------------------ moving around

    private void Move(int step)
    {
        if (_index + step >= 0 && _index + step < _items.Count) ShowItem(_index + step);
    }

    private void Previous_Click(object? sender, RoutedEventArgs e) => Move(-1);

    private void Next_Click(object? sender, RoutedEventArgs e) => Move(1);

    private void Close_Click(object? sender, RoutedEventArgs e) => Close();

    protected override void OnKeyDown(KeyEventArgs e)
    {
        base.OnKeyDown(e);
        if (e.Handled) return;
        bool command = (e.KeyModifiers & (KeyModifiers.Meta | KeyModifiers.Control)) != 0, photo = Photo.Source is not null;
        switch (e.Key)
        {
            case Key.S when command: _ = SaveCopyAsync(); break;
            case Key.Add or Key.OemPlus when photo: _zoom.ZoomBy(1); ApplyZoom(); break;
            case Key.Subtract or Key.OemMinus when photo: _zoom.ZoomBy(-1); ApplyZoom(); break;
            case Key.D0 or Key.NumPad0 when photo: _zoom.Reset(); ApplyZoom(); break;
            case var _ when command: return; // the shortcuts of macOS belong to the window
            case Key.Escape: Close(); break;
            case Key.Left: Move(-1); break;
            case Key.Right: Move(1); break;
            case Key.Space when _video is not null: _video.TogglePlay(); break;
            case Key.Tab: return; // between the buttons of the viewer
        }
        // Nothing typed here reaches the conversation behind.
        e.Handled = true;
    }
}
