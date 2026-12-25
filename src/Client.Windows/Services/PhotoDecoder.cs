using System.IO;
using System.Runtime.InteropServices;
using System.Windows;
using System.Windows.Media;
using System.Windows.Media.Imaging;

namespace Client.Windows.Services;

/// <summary>Decodes a photo with WIC, turned upright from its EXIF orientation. The result can be used on any thread.</summary>
internal static class PhotoDecoder
{
    /// <summary>
    /// The photo, decoded already reduced when its longest side is over <paramref name="maximumSide"/> pixels (fast, and
    /// without the memory of the whole picture).
    /// </summary>
    public static BitmapSource Decode(Stream content, int maximumSide, bool colorProfile = false)
    {
        Rotation rotation = Rotation.Rotate0;
        bool flip = false;
        BitmapFrame frame = BitmapDecoder.Create(content, BitmapCreateOptions.DelayCreation | BitmapCreateOptions.IgnoreColorProfile,
            BitmapCacheOption.None).Frames[0];
        int width = frame.PixelWidth, height = frame.PixelHeight;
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

        content.Position = 0;
        var image = new BitmapImage();
        image.BeginInit();
        image.StreamSource = content;
        image.CacheOption = BitmapCacheOption.OnLoad;
        image.CreateOptions = colorProfile ? BitmapCreateOptions.None : BitmapCreateOptions.IgnoreColorProfile;
        image.Rotation = rotation;
        if (width >= height) image.DecodePixelWidth = Math.Min(width, maximumSide);
        else image.DecodePixelHeight = Math.Min(height, maximumSide);
        image.EndInit();
        image.Freeze();
        if (!flip)
            return image;
        var mirrored = new TransformedBitmap(image, new ScaleTransform(-1, 1));
        mirrored.Freeze();
        return mirrored;
    }

    /// <summary>What an unreadable or unsupported picture throws.</summary>
    public static bool IsUnreadable(Exception exception) =>
        exception is IOException or NotSupportedException or FileFormatException or COMException or InvalidOperationException
            or ArgumentException or UnauthorizedAccessException or OverflowException;
}
