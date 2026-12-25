using System.IO;
using System.Security.Cryptography;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Input;
using System.Windows.Media;
using System.Windows.Media.Imaging;
using System.Windows.Threading;
using Client.Core;
using Client.Core.Chat;
using Client.Windows.Services;
using Microsoft.Win32;

namespace Client.Windows.Views;

/// <summary>
/// The photos and videos of a conversation, over the whole window: one at a time, with the arrows to the others, zoom
/// (wheel, double click, + and −), the player of the videos and "Save a copy". The files come from NOX's encrypted
/// media folder (<see cref="ChatMediaStore"/>), or from where the user has them for the ones sent from here.
/// </summary>
public partial class MediaViewer : UserControl
{
    /// <summary>Longest side of a decoded photo: enough to zoom, without the memory of a 100-megapixel picture.</summary>
    private const int MaximumPhotoSide = 5000;

    private readonly ViewerZoom _zoom = new();
    private readonly DispatcherTimer _videoTimer = new() { Interval = TimeSpan.FromMilliseconds(200) };
    private readonly DispatcherTimer _statusTimer = new() { Interval = TimeSpan.FromSeconds(4) };
    private ChatMediaStore? _store;
    private IReadOnlyList<ChatMediaItem> _items = [];
    private int _index;
    private CancellationTokenSource? _opening;
    private MediaElement? _video;
    private string? _videoPath;
    private bool _playing, _muted, _showingPosition;
    private Point? _dragFrom;
    private IInputElement? _focusBefore;

    public MediaViewer()
    {
        InitializeComponent();
        _videoTimer.Tick += (_, _) => ShowVideoPosition();
        _statusTimer.Tick += (_, _) => ShowStatus(null);
    }

    /// <summary>Folder the "Save a copy" dialog starts from; null for the last one used.</summary>
    internal Func<string?>? SaveFolder { get; set; }

    /// <summary>Chooses where to save a copy (replaced by the tests).</summary>
    internal Func<ChatMediaItem, string?>? ChooseDestination { get; set; }

    internal bool IsOpen => Visibility == Visibility.Visible;

    internal ChatMediaItem? Current => IsOpen && _index < _items.Count ? _items[_index] : null;

    internal void Open(ChatMediaStore store, IReadOnlyList<ChatMediaItem> items, int index)
    {
        if (items.Count == 0) return;
        if (!IsOpen) _focusBefore = Keyboard.FocusedElement;
        _store = store;
        _items = items;
        Visibility = Visibility.Visible;
        Focus();
        ShowItem(Math.Clamp(index, 0, items.Count - 1));
    }

    /// <param name="exiting">NOX is closing: the temporary copy of a video is deleted before going on.</param>
    internal void Close(bool exiting = false)
    {
        if (!IsOpen) return;
        string? playback = _videoPath;
        Clear();
        for (int attempt = 0; exiting && playback is not null && attempt < 20 && !_store!.ClosePlayback(playback); attempt++)
            Thread.Sleep(50);
        Visibility = Visibility.Collapsed;
        _items = [];
        if (_focusBefore is UIElement { IsVisible: true } before) before.Focus();
        _focusBefore = null;
    }

    // ------------------------------------------------------------------ one item

    private void Clear()
    {
        _opening?.Cancel();
        _opening = null;
        CloseVideo();
        Photo.Source = null;
        _dragFrom = null;
        if (Stage.IsMouseCaptured) Stage.ReleaseMouseCapture();
        MessagePanel.Visibility = Visibility.Collapsed;
        VideoBar.Visibility = Visibility.Collapsed;
        ShowStatus(null);
    }

    private async void ShowItem(int index)
    {
        Clear();
        _index = index;
        ChatMediaItem item = _items[index];
        NameText.Text = item.File.FileName;
        NameText.ToolTip = item.File.FileName;
        DetailsText.Text = item.Details;
        CounterText.Text = _items.Count > 1 ? $"{index + 1} / {_items.Count}" : string.Empty;
        PreviousButton.Visibility = index > 0 ? Visibility.Visible : Visibility.Collapsed;
        NextButton.Visibility = index < _items.Count - 1 ? Visibility.Visible : Visibility.Collapsed;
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
                    BitmapSource photo = await Task.Run(async () => Decode(await _store!.ReadAsync(item.File, token)), token);
                    if (token.IsCancellationRequested) return;
                    ShowPhoto(photo);
                    break;
                case ChatMedia.Video:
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
        catch (Exception ex) when (PhotoDecoder.IsUnreadable(ex) || ex is CryptographicException or OutOfMemoryException)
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
        MessageIcon.Visibility = failed is null ? Visibility.Collapsed : Visibility.Visible;
        if (failed is not null)
            MessageIconPath.Data = (Geometry)FindResource(failed.Kind switch { ChatMedia.Image => "NoxIconImage", ChatMedia.Video => "NoxIconVideo", _ => "NoxIconFile" });
        MessagePanel.Visibility = Visibility.Visible;
    }

    // ------------------------------------------------------------------ photo

    private static BitmapSource Decode(byte[] content)
    {
        try
        {
            return PhotoDecoder.Decode(new MemoryStream(content, writable: false), MaximumPhotoSide, colorProfile: true);
        }
        catch (Exception ex) when (PhotoDecoder.IsUnreadable(ex))
        {
            // A damaged colour profile is not a reason to refuse the photo.
            return PhotoDecoder.Decode(new MemoryStream(content, writable: false), MaximumPhotoSide);
        }
    }

    private void ShowPhoto(BitmapSource photo)
    {
        MessagePanel.Visibility = Visibility.Collapsed;
        _zoom.Reset();
        Photo.Source = photo;
        PlacePhoto();
    }

    /// <summary>The whole photo in view, never larger than its pixels; then the zoom.</summary>
    private void PlacePhoto()
    {
        if (Photo.Source is not BitmapSource photo || Stage.ActualWidth < 1 || Stage.ActualHeight < 1) return;
        double pixel = 1 / VisualTreeHelper.GetDpi(this).DpiScaleX, width = photo.PixelWidth * pixel, height = photo.PixelHeight * pixel;
        double fit = Math.Min(1, Math.Min(Stage.ActualWidth / width, Stage.ActualHeight / height));
        Photo.Width = width * fit;
        Photo.Height = height * fit;
        _zoom.SetSizes(Stage.ActualWidth, Stage.ActualHeight, Photo.Width, Photo.Height);
        ApplyZoom();
    }

    private void ApplyZoom()
    {
        PhotoScale.ScaleX = PhotoScale.ScaleY = _zoom.Zoom;
        PhotoMove.X = _zoom.X;
        PhotoMove.Y = _zoom.Y;
        Stage.Cursor = _zoom.IsZoomed && Photo.Source is not null ? Cursors.SizeAll : null;
    }

    private void Stage_SizeChanged(object sender, SizeChangedEventArgs e) => PlacePhoto();

    private Point FromCentre(MouseEventArgs e)
    {
        Point point = e.GetPosition(Stage);
        return new Point(point.X - Stage.ActualWidth / 2, point.Y - Stage.ActualHeight / 2);
    }

    private void Stage_MouseWheel(object sender, MouseWheelEventArgs e)
    {
        e.Handled = true;
        if (Photo.Source is null) return;
        Point point = FromCentre(e);
        _zoom.ZoomBy(e.Delta / 120.0, point.X, point.Y);
        ApplyZoom();
    }

    private void Stage_MouseLeftButtonDown(object sender, MouseButtonEventArgs e)
    {
        if (_video is not null)
        {
            TogglePlay();
            return;
        }
        if (Photo.Source is null) return;
        if (e.ClickCount == 2)
        {
            Point point = FromCentre(e);
            _zoom.Toggle(point.X, point.Y);
            ApplyZoom();
        }
        else if (_zoom.IsZoomed && Stage.CaptureMouse())
        {
            _dragFrom = e.GetPosition(Stage);
        }
    }

    private void Stage_MouseMove(object sender, MouseEventArgs e)
    {
        if (_dragFrom is not { } from) return;
        Point point = e.GetPosition(Stage);
        _dragFrom = point;
        _zoom.MoveBy(point.X - from.X, point.Y - from.Y);
        ApplyZoom();
    }

    private void Stage_MouseLeftButtonUp(object sender, MouseButtonEventArgs e) => Stage.ReleaseMouseCapture();

    private void Stage_LostMouseCapture(object sender, MouseEventArgs e) => _dragFrom = null;

    // ------------------------------------------------------------------ video

    private void ShowVideo(string path)
    {
        _videoPath = path;
        // A new player for every video: one that failed, or was closed, does not always start again.
        _video = new MediaElement
        {
            LoadedBehavior = MediaState.Manual,
            UnloadedBehavior = MediaState.Manual,
            ScrubbingEnabled = true,
            Stretch = Stretch.Uniform,
            Volume = 1, // the default is half
            IsMuted = _muted,
            Focusable = false
        };
        _video.MediaOpened += Video_Opened;
        _video.MediaEnded += Video_Ended;
        _video.MediaFailed += Video_Failed;
        VideoHost.Content = _video;
        _video.Source = new Uri(path);
        PositionText.Text = DurationText.Text = "0:00";
        SetSlider(0, 1);
        ShowMuted();
        _video.Play();
        SetPlaying(true);
    }

    private void Video_Opened(object sender, RoutedEventArgs e)
    {
        if (sender != _video) return;
        MessagePanel.Visibility = Visibility.Collapsed;
        VideoBar.Visibility = Visibility.Visible;
        if (_video!.NaturalDuration is { HasTimeSpan: true } duration)
        {
            SetSlider(0, Math.Max(0.1, duration.TimeSpan.TotalSeconds));
            DurationText.Text = Clock(duration.TimeSpan);
        }
        ShowVideoPosition();
    }

    /// <summary>At the end the video waits on its first frame.</summary>
    private void Video_Ended(object sender, RoutedEventArgs e)
    {
        if (sender != _video) return;
        _video!.Pause();
        _video.Position = TimeSpan.Zero;
        SetPlaying(false);
        ShowVideoPosition();
    }

    /// <summary>A format Windows has no codec for, or no media features at all (Windows N).</summary>
    private void Video_Failed(object? sender, ExceptionRoutedEventArgs e)
    {
        if (sender != _video || Current is not { } item) return;
        CloseVideo();
        VideoBar.Visibility = Visibility.Collapsed;
        ShowMessage(Texts.T("MediaCannotShow"), item);
    }

    private void CloseVideo()
    {
        _videoTimer.Stop();
        _playing = false;
        if (_video is { } video)
        {
            _video = null;
            video.Stop();
            video.Source = null;
            video.Close();
            VideoHost.Content = null;
        }
        if (_videoPath is { } path && _store is { } store)
        {
            _videoPath = null;
            _ = DeletePlaybackAsync(store, path);
        }
    }

    /// <summary>The player lets go of the file a little after it is closed.</summary>
    private static async Task DeletePlaybackAsync(ChatMediaStore store, string path)
    {
        for (int attempt = 0; attempt < 40 && !store.ClosePlayback(path); attempt++)
            await Task.Delay(250);
    }

    private void TogglePlay()
    {
        if (_video is null) return;
        if (_playing) _video.Pause();
        else _video.Play();
        SetPlaying(!_playing);
    }

    private void SetPlaying(bool playing)
    {
        _playing = playing;
        PlayGlyph.Data = Geometry.Parse(playing ? "M 0,0 H 5 V 16 H 0 Z M 9,0 H 14 V 16 H 9 Z" : "M 0,0 L 14,8 L 0,16 Z");
        SetText(PlayButton, playing ? "NoxText.MediaPause" : "NoxText.MediaPlay");
        if (playing) _videoTimer.Start();
        else _videoTimer.Stop();
    }

    private void ShowMuted()
    {
        SoundWaves.Visibility = _muted ? Visibility.Collapsed : Visibility.Visible;
        SoundOff.Visibility = _muted ? Visibility.Visible : Visibility.Collapsed;
        SetText(MuteButton, _muted ? "NoxText.MediaUnmute" : "NoxText.MediaMute");
    }

    private static void SetText(Button button, string key)
    {
        button.SetResourceReference(ToolTipProperty, key);
        button.SetResourceReference(System.Windows.Automation.AutomationProperties.NameProperty, key);
    }

    private void ShowVideoPosition()
    {
        if (_video is null) return;
        TimeSpan position = _video.Position;
        PositionText.Text = Clock(position);
        // Not while the user drags the knob.
        if (!PositionSlider.IsMouseCaptureWithin) SetSlider(position.TotalSeconds, PositionSlider.Maximum);
    }

    private void SetSlider(double value, double maximum)
    {
        _showingPosition = true;
        PositionSlider.Maximum = maximum;
        PositionSlider.Value = value;
        _showingPosition = false;
    }

    private void PositionSlider_ValueChanged(object sender, RoutedPropertyChangedEventArgs<double> e)
    {
        if (_showingPosition || _video is null) return;
        _video.Position = TimeSpan.FromSeconds(e.NewValue);
        PositionText.Text = Clock(_video.Position);
    }

    private static string Clock(TimeSpan time) =>
        time.TotalHours >= 1 ? time.ToString(@"h\:mm\:ss") : time.ToString(@"m\:ss");

    private void Play_Click(object sender, RoutedEventArgs e) => TogglePlay();

    private void Mute_Click(object sender, RoutedEventArgs e)
    {
        _muted = !_muted;
        if (_video is not null) _video.IsMuted = _muted;
        ShowMuted();
    }

    // ------------------------------------------------------------------ save a copy

    private void SaveCopy_Click(object sender, RoutedEventArgs e) => _ = SaveCopyAsync();

    private async Task SaveCopyAsync()
    {
        if (Current is not { } item || _store is not { } store) return;
        string? destination = (ChooseDestination ?? AskDestination)(item);
        if (destination is null) return;
        SaveCopyButton.IsEnabled = false;
        try
        {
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
        }
    }

    private string? AskDestination(ChatMediaItem item)
    {
        string extension = Path.GetExtension(item.File.FileName);
        var dialog = new SaveFileDialog
        {
            Title = Texts.T("MediaSaveCopy"),
            FileName = item.File.FileName,
            Filter = (extension.Length > 1 ? $"*{extension}|*{extension}|" : string.Empty) + "*.*|*.*"
        };
        if (SaveFolder?.Invoke() is { } folder && Directory.Exists(folder)) dialog.InitialDirectory = folder;
        return dialog.ShowDialog(Window.GetWindow(this)) == true ? dialog.FileName : null;
    }

    private void ShowStatus(string? text)
    {
        _statusTimer.Stop();
        StatusPanel.Visibility = text is null ? Visibility.Collapsed : Visibility.Visible;
        StatusText.Text = text ?? string.Empty;
        if (text is not null) _statusTimer.Start();
    }

    // ------------------------------------------------------------------ moving around

    private void Move(int step)
    {
        if (_index + step >= 0 && _index + step < _items.Count) ShowItem(_index + step);
    }

    private void Previous_Click(object sender, RoutedEventArgs e) => Move(-1);

    private void Next_Click(object sender, RoutedEventArgs e) => Move(1);

    private void Close_Click(object sender, RoutedEventArgs e) => Close();

    /// <summary>Keys no control of the viewer used (the position of the video takes the arrows while it has the focus).</summary>
    protected override void OnKeyDown(KeyEventArgs e)
    {
        base.OnKeyDown(e);
        if (e.Handled || e.Key == Key.System) return; // Alt+F4 and the like belong to the window
        bool control = (Keyboard.Modifiers & ModifierKeys.Control) != 0;
        switch (e.Key)
        {
            case Key.Escape: Close(); break;
            case Key.Left: Move(-1); break;
            case Key.Right: Move(1); break;
            case Key.Space when _video is not null: TogglePlay(); break;
            case Key.S when control: _ = SaveCopyAsync(); break;
            case Key.Add or Key.OemPlus when Photo.Source is not null: _zoom.ZoomBy(1); ApplyZoom(); break;
            case Key.Subtract or Key.OemMinus when Photo.Source is not null: _zoom.ZoomBy(-1); ApplyZoom(); break;
            case Key.D0 or Key.NumPad0 when Photo.Source is not null: _zoom.Reset(); ApplyZoom(); break;
            case Key.Tab: return; // between the buttons of the viewer
        }
        // Nothing typed here reaches the conversation behind.
        e.Handled = true;
    }
}
