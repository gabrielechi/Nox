using System.IO;
using System.Runtime.InteropServices;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Interop;

namespace Client.Windows.Services;

/// <summary>
/// NOX icon in the notification area: double click opens the window, right click shows the menu, balloon
/// notifications (shown as toasts by Windows 10/11) can be clicked. Written on Shell_NotifyIcon directly
/// (no Windows Forms) so a notification can be silent when the user turned the sound off.
/// </summary>
internal sealed class TrayIcon : IDisposable
{
    private const int WmApp = 0x8000;
    private const int CallbackMessage = WmApp + 1;
    private const int NimAdd = 0, NimModify = 1, NimDelete = 2, NimSetVersion = 4;
    private const int NifMessage = 0x1, NifIcon = 0x2, NifTip = 0x4, NifInfo = 0x10, NifShowTip = 0x80;
    private const int NiifUser = 0x4, NiifNoSound = 0x10, NiifLargeIcon = 0x20;
    private const int NotifyIconVersion4 = 4;
    private const int WmLButtonDblClk = 0x0203, WmRButtonUp = 0x0205, WmContextMenu = 0x007B;
    private const int NinSelect = 0x400, NinKeySelect = 0x401, NinBalloonUserClick = 0x405;
    private const int IconId = 1;

    private readonly HwndSource _window;
    private readonly int _taskbarCreated;
    private readonly IntPtr _icon;
    private string _tooltip;
    private bool _added;
    private object? _balloonTag;

    public TrayIcon(string tooltip)
    {
        _tooltip = tooltip;
        _icon = LoadNoxIcon();
        // Message-only window that receives the clicks on the icon.
        _window = new HwndSource(new HwndSourceParameters("NOX tray") { ParentWindow = new IntPtr(-3), WindowStyle = 0 });
        _window.AddHook(WindowProc);
        _taskbarCreated = RegisterWindowMessage("TaskbarCreated");
        Add();
    }

    /// <summary>Double click on the icon, or "Open NOX" in the menu.</summary>
    public event Action? OpenRequested;

    /// <summary>Click on a notification: its tag (e.g. the conversation) is passed back.</summary>
    public event Action<object?>? BalloonClicked;

    /// <summary>Menu shown with a right click.</summary>
    public ContextMenu? Menu { get; set; }

    public string Tooltip
    {
        get => _tooltip;
        set
        {
            _tooltip = value;
            if (!_added) return;
            var data = NewData(NifTip | NifShowTip);
            Shell_NotifyIcon(NimModify, ref data);
        }
    }

    public void ShowBalloon(string title, string text, bool sound, object? tag)
    {
        if (!_added) Add();
        _balloonTag = tag;
        var data = NewData(NifInfo);
        data.szInfoTitle = Truncate(title, 63);
        data.szInfo = Truncate(text, 255);
        data.dwInfoFlags = NiifUser | NiifLargeIcon | (sound ? 0 : NiifNoSound);
        data.hBalloonIcon = _icon;
        Shell_NotifyIcon(NimModify, ref data);
    }

    private void Add()
    {
        var data = NewData(NifMessage | NifIcon | NifTip | NifShowTip);
        _added = Shell_NotifyIcon(NimAdd, ref data);
        data.uVersion = NotifyIconVersion4;
        Shell_NotifyIcon(NimSetVersion, ref data);
    }

    private NotifyIconData NewData(int flags) => new()
    {
        cbSize = Marshal.SizeOf<NotifyIconData>(),
        hWnd = _window.Handle,
        uID = IconId,
        uFlags = flags,
        uCallbackMessage = CallbackMessage,
        hIcon = _icon,
        szTip = Truncate(_tooltip, 127),
        szInfo = string.Empty,
        szInfoTitle = string.Empty
    };

    private IntPtr WindowProc(IntPtr hwnd, int message, IntPtr wParam, IntPtr lParam, ref bool handled)
    {
        if (message == _taskbarCreated)
        {
            // Explorer restarted: the icon must be added again.
            _added = false;
            Add();
            return IntPtr.Zero;
        }

        if (message != CallbackMessage)
            return IntPtr.Zero;

        int notification = (int)(lParam.ToInt64() & 0xFFFF);
        switch (notification)
        {
            case WmLButtonDblClk:
            case NinSelect:
            case NinKeySelect:
                OpenRequested?.Invoke();
                break;
            case WmRButtonUp:
            case WmContextMenu:
                ShowMenu();
                break;
            case NinBalloonUserClick:
                BalloonClicked?.Invoke(_balloonTag);
                break;
        }
        handled = true;
        return IntPtr.Zero;
    }

    private void ShowMenu()
    {
        if (Menu is null) return;
        Menu.Placement = System.Windows.Controls.Primitives.PlacementMode.MousePoint;
        Menu.IsOpen = true;
        // The menu must own the foreground, otherwise it does not close when the user clicks elsewhere.
        if (PresentationSource.FromVisual(Menu) is HwndSource source)
            SetForegroundWindow(source.Handle);
    }

    /// <summary>The application icon (Assets/NoxWindows.ico), 32 px.</summary>
    private static IntPtr LoadNoxIcon()
    {
        try
        {
            var resource = Application.GetResourceStream(new Uri("pack://application:,,,/NOX;component/Assets/NoxWindows.ico"));
            if (resource is null) return IntPtr.Zero;
            using var stream = resource.Stream;
            using var memory = new MemoryStream();
            stream.CopyTo(memory);
            byte[] ico = memory.ToArray();
            int count = BitConverter.ToUInt16(ico, 4);
            int best = -1, bestSize = 0;
            for (int i = 0; i < count; i++)
            {
                int entry = 6 + i * 16;
                int size = ico[entry] == 0 ? 256 : ico[entry];
                if (best < 0 || Math.Abs(size - 32) < Math.Abs(bestSize - 32)) { best = entry; bestSize = size; }
            }
            if (best < 0) return IntPtr.Zero;
            int length = BitConverter.ToInt32(ico, best + 8);
            int offset = BitConverter.ToInt32(ico, best + 12);
            byte[] image = new byte[length];
            Array.Copy(ico, offset, image, 0, length);
            return CreateIconFromResourceEx(image, length, true, 0x00030000, bestSize, bestSize, 0);
        }
        catch (Exception ex) when (ex is IOException or ArgumentException or IndexOutOfRangeException)
        {
            return IntPtr.Zero;
        }
    }

    private static string Truncate(string value, int length) => value.Length <= length ? value : value[..length];

    public void Dispose()
    {
        if (_added)
        {
            var data = NewData(0);
            Shell_NotifyIcon(NimDelete, ref data);
            _added = false;
        }
        _window.Dispose();
        if (_icon != IntPtr.Zero) DestroyIcon(_icon);
    }

    [StructLayout(LayoutKind.Sequential, CharSet = CharSet.Unicode)]
    private struct NotifyIconData
    {
        public int cbSize;
        public IntPtr hWnd;
        public int uID;
        public int uFlags;
        public int uCallbackMessage;
        public IntPtr hIcon;
        [MarshalAs(UnmanagedType.ByValTStr, SizeConst = 128)] public string szTip;
        public int dwState;
        public int dwStateMask;
        [MarshalAs(UnmanagedType.ByValTStr, SizeConst = 256)] public string szInfo;
        public int uVersion;
        [MarshalAs(UnmanagedType.ByValTStr, SizeConst = 64)] public string szInfoTitle;
        public int dwInfoFlags;
        public Guid guidItem;
        public IntPtr hBalloonIcon;
    }

    [DllImport("shell32.dll", CharSet = CharSet.Unicode)]
    private static extern bool Shell_NotifyIcon(int message, ref NotifyIconData data);

    [DllImport("user32.dll", CharSet = CharSet.Unicode)]
    private static extern int RegisterWindowMessage(string message);

    [DllImport("user32.dll")]
    private static extern bool SetForegroundWindow(IntPtr hwnd);

    [DllImport("user32.dll")]
    private static extern IntPtr CreateIconFromResourceEx(byte[] data, int size, bool icon, int version, int width, int height, int flags);

    [DllImport("user32.dll")]
    private static extern bool DestroyIcon(IntPtr icon);
}
