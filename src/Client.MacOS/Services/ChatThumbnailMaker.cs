using System.Diagnostics;
using Client.Core.Chat;
using SkiaSharp;

namespace Client.MacOS.Services;

/// <summary>
/// Previews of the photos and videos sent in the chat (see <see cref="ChatThumbnails"/>). On macOS the picture comes
/// from Quick Look (<c>qlmanage</c>, the thumbnails of Finder: photos turned upright, HEIC, a frame of the videos);
/// elsewhere, or when Quick Look gives nothing for a photo, the photo is decoded with Skia following its EXIF
/// orientation. The result is a JPEG of at most 320 px on a dark background (transparent images).
/// </summary>
internal static class ChatThumbnailMaker
{
    private static readonly SKColor Background = new(0x1B, 0x21, 0x28);

    public static byte[]? Create(string path, string mediaKind)
    {
        try
        {
            if (OperatingSystem.IsMacOS() && QuickLook(path) is { } preview)
                return Encode(preview, SKEncodedOrigin.TopLeft);
            if (mediaKind != "image")
                return null;
            using SKCodec? codec = SKCodec.Create(path);
            if (codec is null)
                return null;
            return Encode(DecodeSmall(codec), codec.EncodedOrigin);
        }
        catch (Exception ex) when (ex is IOException or UnauthorizedAccessException or InvalidOperationException
                                       or ArgumentException or System.ComponentModel.Win32Exception)
        {
            return null;
        }
    }

    /// <summary>Thumbnail made by Quick Look, decoded (null when it has none for this file).</summary>
    private static SKBitmap? QuickLook(string path)
    {
        string folder = Path.Combine(Path.GetTempPath(), "nox-preview-" + Guid.NewGuid().ToString("N"));
        Directory.CreateDirectory(folder);
        try
        {
            var start = new ProcessStartInfo("/usr/bin/qlmanage")
            {
                RedirectStandardOutput = true,
                RedirectStandardError = true,
                UseShellExecute = false,
                CreateNoWindow = true
            };
            foreach (string argument in new[] { "-t", "-s", (ChatThumbnails.MaximumSide * 2).ToString(), "-o", folder, path })
                start.ArgumentList.Add(argument);
            using Process? process = Process.Start(start);
            if (process is null)
                return null;
            _ = process.StandardOutput.ReadToEndAsync();
            _ = process.StandardError.ReadToEndAsync();
            if (!process.WaitForExit(10_000))
            {
                try { process.Kill(); } catch (InvalidOperationException) { }
                return null;
            }
            string? image = Directory.EnumerateFiles(folder).FirstOrDefault();
            return image is null ? null : SKBitmap.Decode(image);
        }
        finally
        {
            try { Directory.Delete(folder, recursive: true); } catch (IOException) { } catch (UnauthorizedAccessException) { }
        }
    }

    /// <summary>The photo decoded already reduced when the format allows it (JPEG: 1/2, 1/4, 1/8).</summary>
    private static SKBitmap DecodeSmall(SKCodec codec)
    {
        int longest = Math.Max(codec.Info.Width, codec.Info.Height);
        float scale = Math.Min(1f, ChatThumbnails.MaximumSide * 2f / longest);
        SKSizeI size = codec.GetScaledDimensions(scale);
        var info = new SKImageInfo(size.Width, size.Height, SKColorType.Rgba8888, SKAlphaType.Premul);
        var bitmap = new SKBitmap(info);
        SKCodecResult result = codec.GetPixels(info, bitmap.GetPixels());
        if (result is not (SKCodecResult.Success or SKCodecResult.IncompleteInput))
        {
            bitmap.Dispose();
            bitmap = SKBitmap.Decode(codec) ?? throw new InvalidOperationException("Unreadable image.");
        }
        return bitmap;
    }

    private static byte[]? Encode(SKBitmap? source, SKEncodedOrigin origin)
    {
        if (source is null)
            return null;
        using (source)
        {
            bool swapped = origin is SKEncodedOrigin.LeftTop or SKEncodedOrigin.RightTop or SKEncodedOrigin.RightBottom or SKEncodedOrigin.LeftBottom;
            foreach ((int side, int quality) in new[] { (ChatThumbnails.MaximumSide, 78), (ChatThumbnails.MaximumSide, 62), (240, 55), (180, 50) })
            {
                float scale = Math.Min(1f, (float)side / Math.Max(source.Width, source.Height));
                float w = Math.Max(1, MathF.Round(source.Width * scale));
                float h = Math.Max(1, MathF.Round(source.Height * scale));
                int targetWidth = (int)(swapped ? h : w), targetHeight = (int)(swapped ? w : h);

                using var surface = SKSurface.Create(new SKImageInfo(targetWidth, targetHeight, SKColorType.Rgba8888, SKAlphaType.Premul));
                SKCanvas canvas = surface.Canvas;
                canvas.Clear(Background);
                canvas.SetMatrix(Orientation(origin, w, h));
                using (var paint = new SKPaint { FilterQuality = SKFilterQuality.High, IsAntialias = true })
                    canvas.DrawBitmap(source, new SKRect(0, 0, w, h), paint);
                canvas.Flush();

                using SKImage image = surface.Snapshot();
                using SKData? data = image.Encode(SKEncodedImageFormat.Jpeg, quality);
                if (data is not null && data.Size <= ChatThumbnails.MaximumBytes)
                    return data.ToArray();
            }
            return null;
        }
    }

    /// <summary>Matrix that turns the stored pixels (drawn in a <paramref name="w"/>×<paramref name="h"/> box) upright.</summary>
    private static SKMatrix Orientation(SKEncodedOrigin origin, float w, float h) => origin switch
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
