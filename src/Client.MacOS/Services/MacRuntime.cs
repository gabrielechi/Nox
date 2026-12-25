using System.Runtime.InteropServices;

namespace Client.MacOS.Services;

/// <summary>The few calls to the Objective-C runtime used to play videos and to read the photos Skia does not know (HEIC).</summary>
internal static class MacRuntime
{
    private const string ObjC = "/usr/lib/libobjc.A.dylib";

    [DllImport(ObjC, EntryPoint = "objc_getClass")] public static extern IntPtr Class(string name);
    [DllImport(ObjC, EntryPoint = "sel_registerName")] private static extern IntPtr Selector(string name);
    [DllImport(ObjC, EntryPoint = "objc_msgSend")] private static extern IntPtr SendCore(IntPtr target, IntPtr selector);
    [DllImport(ObjC, EntryPoint = "objc_msgSend")] private static extern IntPtr SendCore(IntPtr target, IntPtr selector, IntPtr a);
    [DllImport(ObjC, EntryPoint = "objc_msgSend")] private static extern IntPtr SendCore(IntPtr target, IntPtr selector, IntPtr a, IntPtr b);
    [DllImport(ObjC, EntryPoint = "objc_msgSend")] private static extern float SendFloatCore(IntPtr target, IntPtr selector);
    [DllImport(ObjC, EntryPoint = "objc_autoreleasePoolPush")] public static extern IntPtr PushPool();
    [DllImport(ObjC, EntryPoint = "objc_autoreleasePoolPop")] public static extern void PopPool(IntPtr pool);

    public static IntPtr Send(IntPtr target, string selector) => SendCore(target, Selector(selector));
    public static IntPtr Send(IntPtr target, string selector, IntPtr a) => SendCore(target, Selector(selector), a);
    public static IntPtr Send(IntPtr target, string selector, IntPtr a, IntPtr b) => SendCore(target, Selector(selector), a, b);
    public static float SendFloat(IntPtr target, string selector) => SendFloatCore(target, Selector(selector));

    /// <summary>An autoreleased NSString.</summary>
    public static IntPtr String(string value)
    {
        IntPtr utf8 = Marshal.StringToCoTaskMemUTF8(value);
        try { return Send(Class("NSString"), "stringWithUTF8String:", utf8); }
        finally { Marshal.FreeCoTaskMem(utf8); }
    }

    /// <summary>Loads a framework of the system; false where there is none.</summary>
    public static bool Load(string framework) =>
        NativeLibrary.TryLoad($"/System/Library/Frameworks/{framework}.framework/{framework}", out _);

    /// <summary>Value of a constant exported by a framework (e.g. the key of an option).</summary>
    public static IntPtr Constant(string framework, string name) =>
        Marshal.ReadIntPtr(NativeLibrary.GetExport(NativeLibrary.Load($"/System/Library/Frameworks/{framework}.framework/{framework}"), name));
}
