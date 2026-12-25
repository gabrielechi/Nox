using Avalonia;
using Avalonia.Controls;
using Avalonia.Media;

namespace Client.MacOS.Views;

/// <summary>
/// Top-left edge of a surface that looks carved out of the block around it: the corner is rounded off with the colour
/// of the block, a line follows the edge and a soft shadow falls inwards. It lies over the content and ignores the mouse.
/// </summary>
public sealed class CarvedEdge : Control
{
    private const double Radius = 14;
    private const double ShadowDepth = 11;

    public static readonly StyledProperty<IBrush?> SurfaceProperty = AvaloniaProperty.Register<CarvedEdge, IBrush?>(nameof(Surface));
    public static readonly StyledProperty<IBrush?> EdgeProperty = AvaloniaProperty.Register<CarvedEdge, IBrush?>(nameof(Edge));
    public static readonly StyledProperty<IBrush?> ShadowProperty = AvaloniaProperty.Register<CarvedEdge, IBrush?>(nameof(Shadow));

    static CarvedEdge() => AffectsRender<CarvedEdge>(SurfaceProperty, EdgeProperty, ShadowProperty);

    public CarvedEdge() => IsHitTestVisible = false;

    /// <summary>Colour of the block around.</summary>
    public IBrush? Surface { get => GetValue(SurfaceProperty); set => SetValue(SurfaceProperty, value); }
    public IBrush? Edge { get => GetValue(EdgeProperty); set => SetValue(EdgeProperty, value); }
    /// <summary>The shadow where it is darkest, next to the edge.</summary>
    public IBrush? Shadow { get => GetValue(ShadowProperty); set => SetValue(ShadowProperty, value); }

    public override void Render(DrawingContext context)
    {
        double width = Bounds.Width, height = Bounds.Height;
        if (width <= Radius || height <= Radius) return;
        double scale = TopLevel.GetTopLevel(this)?.RenderScaling ?? 1;
        double pixel = 1 / scale, line = Math.Max(1, Math.Round(scale)) * pixel;

        // Rings one device pixel wide, each fainter than the one before.
        int rings = (int)Math.Round(ShadowDepth * scale);
        for (int i = 0; i < rings; i++)
        {
            double left = 1 - (double)i / rings;
            using (context.PushOpacity(left * left))
                context.DrawGeometry(null, new Pen(Shadow, pixel), Outline(line + (i + .5) * pixel, width, height));
        }
        context.DrawGeometry(Surface, null, Corner());
        context.DrawGeometry(null, new Pen(Edge, line), Outline(line / 2, width, height));
    }

    /// <summary>The edge moved inwards by <paramref name="inset"/>: up the left side, round the corner, along the top.</summary>
    private static StreamGeometry Outline(double inset, double width, double height)
    {
        var geometry = new StreamGeometry();
        using StreamGeometryContext path = geometry.Open();
        path.BeginFigure(new Point(inset, height), false);
        path.LineTo(new Point(inset, Radius));
        path.ArcTo(new Point(Radius, inset), new Size(Radius - inset, Radius - inset), 0, false, SweepDirection.Clockwise);
        path.LineTo(new Point(width, inset));
        path.EndFigure(false);
        return geometry;
    }

    /// <summary>What the rounding leaves outside the edge.</summary>
    private static StreamGeometry Corner()
    {
        var geometry = new StreamGeometry();
        using StreamGeometryContext path = geometry.Open();
        path.BeginFigure(new Point(0, 0), true);
        path.LineTo(new Point(0, Radius));
        path.ArcTo(new Point(Radius, 0), new Size(Radius, Radius), 0, false, SweepDirection.Clockwise);
        path.EndFigure(true);
        return geometry;
    }
}
