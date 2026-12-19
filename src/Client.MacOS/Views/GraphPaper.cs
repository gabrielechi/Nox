using Avalonia;
using Avalonia.Controls;
using Avalonia.Media;
using Paper = Client.Core.Chat.GraphPaper;

namespace Client.MacOS.Views;

/// <summary>
/// Graph paper with an optional millimetre ruler (see <see cref="Paper"/>), drawn on whole device pixels so the
/// hairlines stay sharp at every display scale.
/// </summary>
public sealed class GraphPaper : Control
{
    public static readonly StyledProperty<bool> IsLightProperty = AvaloniaProperty.Register<GraphPaper, bool>(nameof(IsLight));

    /// <summary>How far below the paper's zero this control starts (to continue a strip drawn above it).</summary>
    public static readonly StyledProperty<double> OriginYProperty = AvaloniaProperty.Register<GraphPaper, double>(nameof(OriginY));

    /// <summary>Height of the ruler's baseline, ticks going up from it; NaN for no ruler.</summary>
    public static readonly StyledProperty<double> RulerYProperty = AvaloniaProperty.Register<GraphPaper, double>(nameof(RulerY), double.NaN);

    static GraphPaper() => AffectsRender<GraphPaper>(IsLightProperty, OriginYProperty, RulerYProperty);

    public GraphPaper() => IsHitTestVisible = false;

    public bool IsLight { get => GetValue(IsLightProperty); set => SetValue(IsLightProperty, value); }
    public double OriginY { get => GetValue(OriginYProperty); set => SetValue(OriginYProperty, value); }
    public double RulerY { get => GetValue(RulerYProperty); set => SetValue(RulerYProperty, value); }

    public override void Render(DrawingContext context)
    {
        double width = Bounds.Width, height = Bounds.Height;
        if (width <= 0 || height <= 0) return;
        double scale = TopLevel.GetTopLevel(this)?.RenderScaling ?? 1;
        double pixel = 1 / scale;
        double Snap(double value) => Math.Round(value * scale) / scale + pixel / 2;

        var (minorInk, majorInk, rulerInk) = Paper.Ink(IsLight);
        byte ink = IsLight ? (byte)0 : (byte)255;
        Pen Pen(byte alpha) => new(new SolidColorBrush(Color.FromArgb(alpha, ink, ink, ink)), pixel);
        Pen minor = Pen(minorInk), major = Pen(majorInk), ruler = Pen(rulerInk);

        foreach (var (x, isMajor) in Paper.Lines(0, width))
            context.DrawLine(isMajor ? major : minor, new Point(Snap(x), 0), new Point(Snap(x), height));
        foreach (var (y, isMajor) in Paper.Lines(OriginY, height))
            context.DrawLine(isMajor ? major : minor, new Point(0, Snap(y)), new Point(width, Snap(y)));

        if (double.IsNaN(RulerY)) return;
        double baseline = Snap(Math.Min(RulerY, height) - pixel);
        context.DrawLine(ruler, new Point(0, baseline), new Point(width, baseline));
        foreach (var (x, isMajor) in Paper.Lines(0, width))
            context.DrawLine(ruler, new Point(Snap(x), baseline), new Point(Snap(x), baseline - (isMajor ? Paper.LongTick : Paper.ShortTick)));
    }
}
