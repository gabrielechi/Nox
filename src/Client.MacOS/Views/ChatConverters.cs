using System.Globalization;
using Avalonia;
using Avalonia.Controls;
using Avalonia.Data.Converters;
using Avalonia.Media;

namespace Client.MacOS.Views;

/// <summary>"#RRGGBB" (avatar colour of a conversation) to a brush.</summary>
public sealed class HexBrushConverter : IValueConverter
{
    public object? Convert(object? value, Type targetType, object? parameter, CultureInfo culture) =>
        value is string text && Color.TryParse(text, out Color color) ? new SolidColorBrush(color) : Brushes.Transparent;

    public object? ConvertBack(object? value, Type targetType, object? parameter, CultureInfo culture) =>
        throw new NotSupportedException();
}

/// <summary>JPEG preview of a chat attachment (bytes) to a bitmap for the bubble.</summary>
public sealed class ThumbnailImageConverter : IValueConverter
{
    public object? Convert(object? value, Type targetType, object? parameter, CultureInfo culture)
    {
        if (value is not byte[] { Length: > 0 } jpeg)
            return null;
        try
        {
            using var stream = new MemoryStream(jpeg, writable: false);
            return new Avalonia.Media.Imaging.Bitmap(stream);
        }
        catch (Exception ex) when (ex is ArgumentException or InvalidOperationException or IOException or NotSupportedException)
        {
            return null;
        }
    }

    public object? ConvertBack(object? value, Type targetType, object? parameter, CultureInfo culture) =>
        throw new NotSupportedException();
}

/// <summary>Icon key of a file (pdf, image, video…) to the matching icon geometry of the theme.</summary>
public sealed class FileIconConverter : IValueConverter
{
    public object? Convert(object? value, Type targetType, object? parameter, CultureInfo culture)
    {
        string key = (value as string) switch
        {
            "pdf" => "NoxIconFilePdf",
            "image" => "NoxIconImage",
            "video" => "NoxIconVideo",
            "music" => "NoxIconMusic",
            "archive" => "NoxIconArchive",
            "table" => "NoxIconTable",
            "code" => "NoxIconCode",
            "text" => "NoxIconFileText",
            _ => "NoxIconFile"
        };
        return Application.Current?.TryFindResource(key, out object? geometry) == true ? geometry : null;
    }

    public object? ConvertBack(object? value, Type targetType, object? parameter, CultureInfo culture) =>
        throw new NotSupportedException();
}
