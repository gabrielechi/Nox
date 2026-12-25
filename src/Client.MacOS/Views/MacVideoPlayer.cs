using Avalonia.Controls;
using Avalonia.Platform;
using Client.MacOS.Services;

namespace Client.MacOS.Views;

/// <summary>
/// A video in the player of macOS: an <c>AVPlayerView</c> (AVKit) inside the window, with its own controls. It plays what
/// QuickTime Player plays; on other systems (development) it is not available.
/// </summary>
internal sealed class MacVideoPlayer(string path) : NativeControlHost
{
    internal enum PlayerState { Loading, Ready, Failed }

    private static readonly Lazy<bool> Available = new(() =>
        OperatingSystem.IsMacOS() && MacRuntime.Load("AVFoundation") && MacRuntime.Load("AVKit") && MacRuntime.Class("AVPlayerView") != IntPtr.Zero);

    private IntPtr _view, _player;

    public static bool IsAvailable => Available.Value;

    /// <summary>AVPlayerItem.status: 0 not known yet, 1 ready, 2 the file cannot be played.</summary>
    public PlayerState State
    {
        get
        {
            if (_player == IntPtr.Zero) return PlayerState.Loading;
            IntPtr item = MacRuntime.Send(_player, "currentItem");
            return item == IntPtr.Zero ? PlayerState.Failed : (long)MacRuntime.Send(item, "status") switch { 0 => PlayerState.Loading, 1 => PlayerState.Ready, _ => PlayerState.Failed };
        }
    }

    protected override IPlatformHandle CreateNativeControlCore(IPlatformHandle parent)
    {
        if (!IsAvailable) return base.CreateNativeControlCore(parent);
        IntPtr pool = MacRuntime.PushPool();
        try
        {
            IntPtr url = MacRuntime.Send(MacRuntime.Class("NSURL"), "fileURLWithPath:", MacRuntime.String(path));
            _player = MacRuntime.Send(MacRuntime.Send(MacRuntime.Class("AVPlayer"), "alloc"), "initWithURL:", url);
            _view = MacRuntime.Send(MacRuntime.Send(MacRuntime.Class("AVPlayerView"), "alloc"), "init");
            MacRuntime.Send(_view, "setPlayer:", _player);
            // Nothing about a video of the chat in the "Now playing" of the system.
            MacRuntime.Send(_view, "setUpdatesNowPlayingInfoCenter:", IntPtr.Zero);
            MacRuntime.Send(_player, "play");
            return new PlatformHandle(_view, "NSView");
        }
        finally
        {
            MacRuntime.PopPool(pool);
        }
    }

    protected override void DestroyNativeControlCore(IPlatformHandle control)
    {
        if (_view == IntPtr.Zero)
        {
            base.DestroyNativeControlCore(control);
            return;
        }
        Stop();
        MacRuntime.Send(_view, "setPlayer:", IntPtr.Zero);
        MacRuntime.Send(_view, "release");
        MacRuntime.Send(_player, "release");
        _view = _player = IntPtr.Zero;
    }

    public void Stop()
    {
        if (_player != IntPtr.Zero) MacRuntime.Send(_player, "pause");
    }

    public void TogglePlay()
    {
        if (_player == IntPtr.Zero) return;
        MacRuntime.Send(_player, MacRuntime.SendFloat(_player, "rate") > 0 ? "pause" : "play");
    }
}
