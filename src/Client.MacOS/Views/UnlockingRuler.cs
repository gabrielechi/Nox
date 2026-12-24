using Avalonia;
using Avalonia.Controls;
using Avalonia.Media;
using Client.Core.Branding;
using Paper = Client.Core.Chat.GraphPaper;

namespace Client.MacOS.Views;

/// <summary>Millimetre ruler under the owl while the vault opens, with a mint cursor that runs back and forth.</summary>
public sealed class UnlockingRuler : Control
{
    private const double CursorThickness = 3;

    public static readonly StyledProperty<bool> IsLightProperty = AvaloniaProperty.Register<UnlockingRuler, bool>(nameof(IsLight));

    public static readonly StyledProperty<IBrush?> CursorBrushProperty = AvaloniaProperty.Register<UnlockingRuler, IBrush?>(nameof(CursorBrush));

    /// <summary>Position of the cursor in its run, from 0 to 1 (<see cref="UnlockingMotion.Turn"/>).</summary>
    public static readonly StyledProperty<double> TurnProperty = AvaloniaProperty.Register<UnlockingRuler, double>(nameof(Turn));

    static UnlockingRuler() => AffectsRender<UnlockingRuler>(IsLightProperty, CursorBrushProperty, TurnProperty);

    public UnlockingRuler() => IsHitTestVisible = false;

    public bool IsLight { get => GetValue(IsLightProperty); set => SetValue(IsLightProperty, value); }
    public IBrush? CursorBrush { get => GetValue(CursorBrushProperty); set => SetValue(CursorBrushProperty, value); }
    public double Turn { get => GetValue(TurnProperty); set => SetValue(TurnProperty, value); }

    public override void Render(DrawingContext context)
    {
        double width = Bounds.Width, height = Bounds.Height;
        if (width <= 0 || height <= 0) return;
        double scale = TopLevel.GetTopLevel(this)?.RenderScaling ?? 1;
        double pixel = 1 / scale;
        double Snap(double value) => Math.Round(value * scale) / scale + pixel / 2;

        byte ink = IsLight ? (byte)0 : (byte)255;
        var pen = new Pen(new SolidColorBrush(Color.FromArgb(Paper.Ink(IsLight).Ruler, ink, ink, ink)), pixel);
        double baseline = Snap(height - pixel);
        context.DrawLine(pen, new Point(0, baseline), new Point(width, baseline));
        foreach (var (x, isMajor) in Paper.Lines(0, width))
            context.DrawLine(pen, new Point(Snap(x), baseline), new Point(Snap(x), baseline - (isMajor ? Paper.LongTick : Paper.ShortTick)));

        var (center, length) = UnlockingMotion.RulerCursor(Turn, width);
        if (CursorBrush is { } cursor)
            context.FillRectangle(cursor, new Rect(center - length / 2, height - CursorThickness, length, CursorThickness));
    }
}
