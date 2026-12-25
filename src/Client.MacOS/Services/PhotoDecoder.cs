using System.Runtime.InteropServices;
using Avalonia;
using Avalonia.Media.Imaging;
using Avalonia.Platform;
using SkiaSharp;

namespace Client.MacOS.Services;

/// <summary>
/// A photo for the viewer, upright (EXIF orientation), in sRGB and at most <see cref="MaximumSide"/> px long. Skia reads
/// JPEG, PNG, GIF, WebP and BMP; on macOS the others (HEIC, TIFF, AVIF, …) are read by ImageIO, as Preview does.
/// </summary>
internal static class PhotoDecoder
{
    /// <summary>Enough to zoom, without the memory of a 100-megapixel picture.</summary>
    private const int MaximumSide = 5000;

    /// <exception cref="InvalidOperationException">The content is not a photo that can be read here.</exception>
    public static Bitmap Decode(byte[] content)
    {
        using var data = SKData.CreateCopy(content);
        using SKCodec? codec = SKCodec.Create(data);
        if (codec is not null) return DecodeWithSkia(codec);
        if (OperatingSystem.IsMacOS() && DecodeWithImageIO(content) is { } photo) return photo;
        throw new InvalidOperationException();
    }

    private static WriteableBitmap DecodeWithSkia(SKCodec codec)
    {
        // JPEGs are decoded already reduced (1/2, 1/4, 1/8) when they are larger than needed.
        float reduce = Math.Min(1f, (float)MaximumSide / Math.Max(codec.Info.Width, codec.Info.Height));
        SKSizeI size = codec.GetScaledDimensions(reduce);
        using var sRgb = SKColorSpace.CreateSrgb();
        using var pixels = new SKBitmap(new SKImageInfo(size.Width, size.Height, SKColorType.Bgra8888, SKAlphaType.Premul, sRgb));
        if (codec.GetPixels(pixels.Info, pixels.GetPixels()) is not (SKCodecResult.Success or SKCodecResult.IncompleteInput))
            throw new InvalidOperationException();

        float scale = Math.Min(1f, (float)MaximumSide / Math.Max(size.Width, size.Height));
        float width = Math.Max(1, MathF.Round(size.Width * scale)), height = Math.Max(1, MathF.Round(size.Height * scale));
        SKEncodedOrigin origin = codec.EncodedOrigin;
        bool swapped = PhotoOrientation.SwapsSides(origin);
        return Draw((int)(swapped ? height : width), (int)(swapped ? width : height), (address, rowBytes, info) =>
        {
            using SKSurface surface = SKSurface.Create(info.WithColorSpace(sRgb), address, rowBytes) ?? throw new InvalidOperationException();
            surface.Canvas.Clear(SKColors.Transparent);
            surface.Canvas.SetMatrix(PhotoOrientation.Upright(origin, width, height));
            using var paint = new SKPaint { FilterQuality = scale < 1 ? SKFilterQuality.High : SKFilterQuality.None };
            surface.Canvas.DrawBitmap(pixels, new SKRect(0, 0, width, height), paint);
            surface.Canvas.Flush();
        });
    }

    private static WriteableBitmap Draw(int width, int height, Action<IntPtr, int, SKImageInfo> draw)
    {
        var bitmap = new WriteableBitmap(new PixelSize(width, height), new Vector(96, 96), PixelFormat.Bgra8888, AlphaFormat.Premul);
        try
        {
            using ILockedFramebuffer frame = bitmap.Lock();
            draw(frame.Address, frame.RowBytes, new SKImageInfo(width, height, SKColorType.Bgra8888, SKAlphaType.Premul));
            return bitmap;
        }
        catch
        {
            bitmap.Dispose();
            throw;
        }
    }

    // ---------------------------------------------------------------- ImageIO

    private const string ImageIO = "/System/Library/Frameworks/ImageIO.framework/ImageIO";
    private const string CoreGraphics = "/System/Library/Frameworks/CoreGraphics.framework/CoreGraphics";
    private const string CoreFoundation = "/System/Library/Frameworks/CoreFoundation.framework/CoreFoundation";

    [StructLayout(LayoutKind.Sequential)]
    private struct CGRect { public double X, Y, Width, Height; }

    [DllImport(ImageIO)] private static extern IntPtr CGImageSourceCreateWithData(IntPtr data, IntPtr options);
    [DllImport(ImageIO)] private static extern IntPtr CGImageSourceCreateThumbnailAtIndex(IntPtr source, nuint index, IntPtr options);
    [DllImport(CoreGraphics)] private static extern nuint CGImageGetWidth(IntPtr image);
    [DllImport(CoreGraphics)] private static extern nuint CGImageGetHeight(IntPtr image);
    [DllImport(CoreGraphics)] private static extern IntPtr CGColorSpaceCreateWithName(IntPtr name);
    [DllImport(CoreGraphics)] private static extern IntPtr CGBitmapContextCreate(IntPtr data, nuint width, nuint height, nuint bitsPerComponent, nuint bytesPerRow, IntPtr space, uint info);
    [DllImport(CoreGraphics)] private static extern void CGContextClearRect(IntPtr context, CGRect rect);
    [DllImport(CoreGraphics)] private static extern void CGContextDrawImage(IntPtr context, CGRect rect, IntPtr image);
    [DllImport(CoreFoundation)] private static extern void CFRelease(IntPtr value);

    private static unsafe WriteableBitmap? DecodeWithImageIO(byte[] content)
    {
        IntPtr pool = MacRuntime.PushPool(), source = IntPtr.Zero, image = IntPtr.Zero, space = IntPtr.Zero;
        try
        {
            IntPtr data;
            fixed (byte* bytes = content)
                data = MacRuntime.Send(MacRuntime.Class("NSData"), "dataWithBytes:length:", (IntPtr)bytes, content.Length);
            source = CGImageSourceCreateWithData(data, IntPtr.Zero);
            if (source == IntPtr.Zero) return null;

            // The "thumbnail" is made from the whole photo, upright and at most MaximumSide long.
            IntPtr number = MacRuntime.Class("NSNumber"), yes = MacRuntime.Send(number, "numberWithBool:", 1);
            IntPtr options = MacRuntime.Send(MacRuntime.Class("NSMutableDictionary"), "dictionary");
            MacRuntime.Send(options, "setObject:forKey:", yes, MacRuntime.Constant("ImageIO", "kCGImageSourceCreateThumbnailFromImageAlways"));
            MacRuntime.Send(options, "setObject:forKey:", yes, MacRuntime.Constant("ImageIO", "kCGImageSourceCreateThumbnailWithTransform"));
            MacRuntime.Send(options, "setObject:forKey:", MacRuntime.Send(number, "numberWithInt:", MaximumSide), MacRuntime.Constant("ImageIO", "kCGImageSourceThumbnailMaxPixelSize"));
            image = CGImageSourceCreateThumbnailAtIndex(source, 0, options);
            if (image == IntPtr.Zero) return null;

            space = CGColorSpaceCreateWithName(MacRuntime.Constant("CoreGraphics", "kCGColorSpaceSRGB"));
            int width = (int)CGImageGetWidth(image), height = (int)CGImageGetHeight(image);
            return Draw(width, height, (address, rowBytes, _) =>
            {
                const uint premultipliedFirst = 2, littleEndian32 = 2 << 12; // B, G, R, A in memory
                IntPtr context = CGBitmapContextCreate(address, (nuint)width, (nuint)height, 8, (nuint)rowBytes, space, premultipliedFirst | littleEndian32);
                if (context == IntPtr.Zero) throw new InvalidOperationException();
                var all = new CGRect { Width = width, Height = height };
                CGContextClearRect(context, all);
                CGContextDrawImage(context, all, image);
                CFRelease(context);
            });
        }
        finally
        {
            if (space != IntPtr.Zero) CFRelease(space);
            if (image != IntPtr.Zero) CFRelease(image);
            if (source != IntPtr.Zero) CFRelease(source);
            MacRuntime.PopPool(pool);
        }
    }
}

/// <summary>EXIF orientation of a photo decoded with Skia.</summary>
internal static class PhotoOrientation
{
    public static bool SwapsSides(SKEncodedOrigin origin) =>
        origin is SKEncodedOrigin.LeftTop or SKEncodedOrigin.RightTop or SKEncodedOrigin.RightBottom or SKEncodedOrigin.LeftBottom;

    /// <summary>Matrix that turns the stored pixels (drawn in a <paramref name="w"/>×<paramref name="h"/> box) upright.</summary>
    public static SKMatrix Upright(SKEncodedOrigin origin, float w, float h) => origin switch
    {
        SKEncodedOrigin.TopRight => new SKMatrix(-1, 0, w, 0, 1, 0, 0, 0, 1),
        SKEncodedOrigin.BottomRight => new SKMatrix(-1, 0, w, 0, -1, h, 0, 0, 1),
        SKEncodedOrigin.BottomLeft => new SKMatrix(1, 0, 0, 0, -1, h, 0, 0, 1),
        SKEncodedOrigin.LeftTop => new SKMatrix(0, 1, 0, 1, 0, 0, 0, 0, 1),
        SKEncodedOrigin.RightTop => new SKMatrix(0, -1, h, 1, 0, 0, 0, 0, 1),
        SKEncodedOrigin.RightBottom => new SKMatrix(0, -1, h, -1, 0, w, 0, 0, 1),
        SKEncodedOrigin.LeftBottom => new SKMatrix(0, 1, 0, -1, 0, w, 0, 0, 1),
        _ => SKMatrix.Identity
    };
}
