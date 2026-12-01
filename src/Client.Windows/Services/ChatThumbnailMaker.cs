using System.IO;
using System.Runtime.InteropServices;
using System.Windows;
using System.Windows.Interop;
using System.Windows.Media;
using System.Windows.Media.Imaging;
using Client.Core.Chat;

namespace Client.Windows.Services;

/// <summary>
/// Previews of the photos and videos sent in the chat (see <see cref="ChatThumbnails"/>). Photos are decoded with WIC,
/// turned upright from their EXIF orientation; videos use the thumbnail Windows shows in Explorer (a frame of the
/// video). The result is a JPEG of at most 320 px on a dark background (transparent images).
/// </summary>
internal static class ChatThumbnailMaker
{
    private static readonly Color Background = Color.FromRgb(0x1B, 0x21, 0x28);

    public static byte[]? Create(string path, string mediaKind)
    {
        byte[]? result = null;
        // WIC, WPF imaging and the shell thumbnail providers want an STA thread.
        var thread = new Thread(() =>
        {
            try
            {
                BitmapSource? source = mediaKind == "video" ? ShellThumbnail(path) : DecodeImage(path);
                if (source is not null)
                    result = Encode(source);
            }
            catch (Exception ex) when (ex is IOException or NotSupportedException or FileFormatException or COMException
                                           or InvalidOperationException or ArgumentException or UnauthorizedAccessException or OverflowException)
            {
                result = null;
            }
        });
        thread.SetApartmentState(ApartmentState.STA);
        thread.IsBackground = true;
        thread.Start();
        return thread.Join(TimeSpan.FromSeconds(12)) ? result : null;
    }

    private static BitmapSource? DecodeImage(string path)
    {
        Rotation rotation = Rotation.Rotate0;
        bool flip = false;
        int width, height;
        using (var stream = File.OpenRead(path))
        {
            BitmapFrame frame = BitmapDecoder.Create(stream, BitmapCreateOptions.DelayCreation | BitmapCreateOptions.IgnoreColorProfile,
                BitmapCacheOption.None).Frames[0];
            width = frame.PixelWidth;
            height = frame.PixelHeight;
            try
            {
                if (frame.Metadata is BitmapMetadata metadata && metadata.GetQuery("System.Photo.Orientation") is ushort orientation)
                    (rotation, flip) = orientation switch
                    {
                        2 => (Rotation.Rotate0, true),
                        3 => (Rotation.Rotate180, false),
                        4 => (Rotation.Rotate180, true),
                        5 => (Rotation.Rotate90, true),
                        6 => (Rotation.Rotate90, false),
                        7 => (Rotation.Rotate270, true),
                        8 => (Rotation.Rotate270, false),
                        _ => (Rotation.Rotate0, false)
                    };
            }
            catch (NotSupportedException) { } // formats without metadata
        }

        // Decoded already small (fast for big photos): twice the preview, the final resize smooths it.
        var image = new BitmapImage();
        image.BeginInit();
        image.UriSource = new Uri(path);
        image.CacheOption = BitmapCacheOption.OnLoad;
        image.CreateOptions = BitmapCreateOptions.IgnoreColorProfile | BitmapCreateOptions.IgnoreImageCache;
        image.Rotation = rotation;
        if (width >= height) image.DecodePixelWidth = Math.Min(width, ChatThumbnails.MaximumSide * 2);
        else image.DecodePixelHeight = Math.Min(height, ChatThumbnails.MaximumSide * 2);
        image.EndInit();
        image.Freeze();
        if (!flip)
            return image;
        var mirrored = new TransformedBitmap(image, new ScaleTransform(-1, 1));
        mirrored.Freeze();
        return mirrored;
    }

    private static byte[]? Encode(BitmapSource source)
    {
        foreach ((int side, int quality) in new[] { (ChatThumbnails.MaximumSide, 78), (ChatThumbnails.MaximumSide, 62), (240, 55), (180, 50) })
        {
            double scale = Math.Min(1.0, (double)side / Math.Max(source.PixelWidth, source.PixelHeight));
            int width = Math.Max(1, (int)Math.Round(source.PixelWidth * scale));
            int height = Math.Max(1, (int)Math.Round(source.PixelHeight * scale));

            var visual = new DrawingVisual();
            RenderOptions.SetBitmapScalingMode(visual, BitmapScalingMode.HighQuality);
            using (DrawingContext context = visual.RenderOpen())
            {
                context.DrawRectangle(new SolidColorBrush(Background), null, new Rect(0, 0, width, height));
                context.DrawImage(source, new Rect(0, 0, width, height));
            }
            var target = new RenderTargetBitmap(width, height, 96, 96, PixelFormats.Pbgra32);
            target.Render(visual);

            var encoder = new JpegBitmapEncoder { QualityLevel = quality };
            encoder.Frames.Add(BitmapFrame.Create(target));
            using var output = new MemoryStream();
            encoder.Save(output);
            if (output.Length <= ChatThumbnails.MaximumBytes)
                return output.ToArray();
        }
        return null;
    }

    // ------------------------------------------------------------------ Explorer thumbnail (videos)

    private static BitmapSource? ShellThumbnail(string path)
    {
        Guid iid = typeof(IShellItemImageFactory).GUID;
        if (SHCreateItemFromParsingName(path, IntPtr.Zero, ref iid, out IShellItemImageFactory? factory) != 0 || factory is null)
            return null;
        try
        {
            var size = new NativeSize { Width = ChatThumbnails.MaximumSide, Height = ChatThumbnails.MaximumSide };
            if (factory.GetImage(size, ThumbnailOnly, out IntPtr bitmap) != 0 || bitmap == IntPtr.Zero)
                return null;
            try
            {
                BitmapSource source = Imaging.CreateBitmapSourceFromHBitmap(bitmap, IntPtr.Zero, Int32Rect.Empty, BitmapSizeOptions.FromEmptyOptions());
                // The frame of a video has no transparency: drop the alpha channel the shell leaves empty.
                var opaque = new FormatConvertedBitmap(source, PixelFormats.Bgr32, null, 0);
                opaque.Freeze();
                return opaque;
            }
            finally
            {
                DeleteObject(bitmap);
            }
        }
        finally
        {
            Marshal.ReleaseComObject(factory);
        }
    }

    /// <summary>SIIGBF_THUMBNAILONLY: a real thumbnail or nothing (never the generic icon of the file type).</summary>
    private const int ThumbnailOnly = 0x8;

    [StructLayout(LayoutKind.Sequential)]
    private struct NativeSize
    {
        public int Width;
        public int Height;
    }

    [ComImport, Guid("bcc18b79-ba16-442f-80c4-8a59c30c463b"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    private interface IShellItemImageFactory
    {
        [PreserveSig]
        int GetImage(NativeSize size, int flags, out IntPtr bitmap);
    }

    [DllImport("shell32.dll", CharSet = CharSet.Unicode)]
    private static extern int SHCreateItemFromParsingName(string path, IntPtr bindContext, ref Guid iid,
        [MarshalAs(UnmanagedType.Interface)] out IShellItemImageFactory? item);

    [DllImport("gdi32.dll")]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool DeleteObject(IntPtr handle);
}
