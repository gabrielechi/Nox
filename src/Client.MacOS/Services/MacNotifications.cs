using System.Diagnostics;
using System.Runtime.InteropServices;

namespace Client.MacOS.Services;

/// <summary>
/// macOS notifications. First choice: the User Notifications framework (UNUserNotificationCenter), through the
/// Objective-C runtime, asking for permission the first time. If it is not available (e.g. NOX not started as an
/// .app bundle) the fallback is <c>osascript -e 'display notification …'</c>, with the texts passed as arguments
/// (never put inside the script), so nothing typed by a contact can run as a command.
/// On other systems (development on Windows) notifications are ignored.
/// </summary>
internal static class MacNotifications
{
    private static bool _authorizationRequested;
    private static bool _userNotificationsUnavailable;

    public static void Show(string title, string text, bool sound)
    {
        if (!OperatingSystem.IsMacOS()) return;
        try
        {
            if (!_userNotificationsUnavailable && TryUserNotifications(title, text, sound))
                return;
        }
        catch (Exception)
        {
            _userNotificationsUnavailable = true;
        }
        ShowWithAppleScript(title, text, sound);
    }

    // ---------------------------------------------------------------- UserNotifications.framework

    private const string ObjC = "/usr/lib/libobjc.A.dylib";

    [DllImport(ObjC)] private static extern IntPtr objc_getClass(string name);
    [DllImport(ObjC)] private static extern IntPtr sel_registerName(string name);
    [DllImport(ObjC, EntryPoint = "objc_msgSend")] private static extern IntPtr Send(IntPtr target, IntPtr selector);
    [DllImport(ObjC, EntryPoint = "objc_msgSend")] private static extern IntPtr Send(IntPtr target, IntPtr selector, IntPtr argument);
    [DllImport(ObjC, EntryPoint = "objc_msgSend")] private static extern IntPtr Send(IntPtr target, IntPtr selector, IntPtr a, IntPtr b);
    [DllImport(ObjC, EntryPoint = "objc_msgSend")] private static extern IntPtr Send(IntPtr target, IntPtr selector, IntPtr a, IntPtr b, IntPtr c);
    [DllImport(ObjC, EntryPoint = "objc_msgSend")] private static extern IntPtr SendLong(IntPtr target, IntPtr selector, long a, IntPtr b);
    [DllImport("/usr/lib/libSystem.dylib")] private static extern IntPtr dlopen(string path, int mode);

    private static bool TryUserNotifications(string title, string text, bool sound)
    {
        // A notification center exists only for a real .app bundle with an identifier.
        dlopen("/System/Library/Frameworks/UserNotifications.framework/UserNotifications", 1);
        IntPtr centerClass = objc_getClass("UNUserNotificationCenter");
        IntPtr bundle = Send(objc_getClass("NSBundle"), sel_registerName("mainBundle"));
        if (centerClass == IntPtr.Zero || bundle == IntPtr.Zero || Send(bundle, sel_registerName("bundleIdentifier")) == IntPtr.Zero)
        {
            _userNotificationsUnavailable = true;
            return false;
        }

        IntPtr center = Send(centerClass, sel_registerName("currentNotificationCenter"));
        if (!_authorizationRequested)
        {
            _authorizationRequested = true;
            // UNAuthorizationOptionBadge | Sound | Alert = 7. The completion handler must be a real block.
            SendLong(center, sel_registerName("requestAuthorizationWithOptions:completionHandler:"), 7, AuthorizationBlock());
        }

        IntPtr content = Send(Send(objc_getClass("UNMutableNotificationContent"), sel_registerName("alloc")), sel_registerName("init"));
        Send(content, sel_registerName("setTitle:"), NSString(title));
        Send(content, sel_registerName("setBody:"), NSString(text));
        if (sound)
            Send(content, sel_registerName("setSound:"), Send(objc_getClass("UNNotificationSound"), sel_registerName("defaultSound")));

        IntPtr request = Send(objc_getClass("UNNotificationRequest"), sel_registerName("requestWithIdentifier:content:trigger:"),
            NSString(Guid.NewGuid().ToString()), content, IntPtr.Zero);
        Send(center, sel_registerName("addNotificationRequest:withCompletionHandler:"), request, IntPtr.Zero);
        return true;
    }

    private static IntPtr _authorizationBlock;

    /// <summary>
    /// A global Objective-C block (no captured variables) whose body does nothing: the answer of the user is read by
    /// the system itself, NOX only needs to ask. Layout from the Clang block ABI.
    /// </summary>
    private static unsafe IntPtr AuthorizationBlock()
    {
        if (_authorizationBlock != IntPtr.Zero) return _authorizationBlock;
        IntPtr system = dlopen("/usr/lib/libSystem.dylib", 1);
        IntPtr globalBlockClass = dlsym(system, "_NSConcreteGlobalBlock");
        if (globalBlockClass == IntPtr.Zero) throw new InvalidOperationException("Blocks runtime not found.");

        IntPtr descriptor = Marshal.AllocHGlobal(16);
        Marshal.WriteInt64(descriptor, 0, 0);   // reserved
        Marshal.WriteInt64(descriptor, 8, 32);  // size of the block literal
        IntPtr block = Marshal.AllocHGlobal(32);
        Marshal.WriteIntPtr(block, 0, globalBlockClass);       // isa
        Marshal.WriteInt32(block, 8, 1 << 28);                 // BLOCK_IS_GLOBAL
        Marshal.WriteInt32(block, 12, 0);                      // reserved
        delegate* unmanaged<IntPtr, byte, IntPtr, void> invoke = &AuthorizationAnswered;
        Marshal.WriteIntPtr(block, 16, (IntPtr)invoke);        // invoke
        Marshal.WriteIntPtr(block, 24, descriptor);            // descriptor
        _authorizationBlock = block;
        return block;
    }

    [UnmanagedCallersOnly]
    private static void AuthorizationAnswered(IntPtr block, byte granted, IntPtr error) { }

    [DllImport("/usr/lib/libSystem.dylib")] private static extern IntPtr dlsym(IntPtr handle, string symbol);

    private static IntPtr NSString(string value)
    {
        IntPtr utf8 = Marshal.StringToCoTaskMemUTF8(value);
        try
        {
            return Send(objc_getClass("NSString"), sel_registerName("stringWithUTF8String:"), utf8);
        }
        finally
        {
            Marshal.FreeCoTaskMem(utf8);
        }
    }

    // ---------------------------------------------------------------- AppleScript fallback

    private static void ShowWithAppleScript(string title, string text, bool sound)
    {
        try
        {
            var start = new ProcessStartInfo("/usr/bin/osascript") { UseShellExecute = false, CreateNoWindow = true };
            // The script reads its texts from "argv": they are data, never part of the script.
            start.ArgumentList.Add("-e");
            start.ArgumentList.Add(sound
                ? "on run argv\ndisplay notification (item 2 of argv) with title (item 1 of argv) sound name \"default\"\nend run"
                : "on run argv\ndisplay notification (item 2 of argv) with title (item 1 of argv)\nend run");
            start.ArgumentList.Add(title);
            start.ArgumentList.Add(text);
            Process.Start(start)?.Dispose();
        }
        catch (Exception)
        {
            // No notification is better than an error while chatting.
        }
    }

    /// <summary>Number of unread messages on the Dock icon (empty = no badge).</summary>
    public static void SetDockBadge(int unread)
    {
        if (!OperatingSystem.IsMacOS()) return;
        try
        {
            IntPtr app = Send(objc_getClass("NSApplication"), sel_registerName("sharedApplication"));
            IntPtr tile = Send(app, sel_registerName("dockTile"));
            Send(tile, sel_registerName("setBadgeLabel:"), unread > 0 ? NSString(unread > 99 ? "99+" : unread.ToString()) : IntPtr.Zero);
        }
        catch (Exception)
        {
        }
    }
}
