using Avalonia;
using Avalonia.Controls;
using Avalonia.Media;
using Client.Core.Branding;

namespace Client.MacOS.Views;

/// <summary>The owl of NOX drawn from its faces (<see cref="OwlFaces"/>), as wide as the control.</summary>
public sealed class OwlLogo : Control
{
    private static readonly Geometry[] Faces = [.. OwlFaces.All.Select(face => Geometry.Parse(face.Data))];
    private static readonly Geometry[] Features = [.. OwlFaces.Features.Select(Geometry.Parse)];

    /// <summary>Ink of the faces that are not lit.</summary>
    public static readonly StyledProperty<ISolidColorBrush?> LineBrushProperty = AvaloniaProperty.Register<OwlLogo, ISolidColorBrush?>(nameof(LineBrush));

    static OwlLogo() => AffectsRender<OwlLogo>(LineBrushProperty);

    public OwlLogo() => IsHitTestVisible = false;

    public ISolidColorBrush? LineBrush { get => GetValue(LineBrushProperty); set => SetValue(LineBrushProperty, value); }

    /// <summary>How lit each face is, from 0 (only its outline) to 1 (full color); all lit when null. Read while drawing:
    /// call <see cref="Visual.InvalidateVisual"/> when it changes.</summary>
    public Func<int, double>? Light { get; set; }

    protected override Size MeasureOverride(Size available)
    {
        double width = double.IsFinite(available.Width) ? available.Width : OwlFaces.Width;
        return new Size(width, width * OwlFaces.Height / OwlFaces.Width);
    }

    public override void Render(DrawingContext context)
    {
        double scale = Bounds.Width / OwlFaces.Width;
        if (scale <= 0) return;
        Color ink = LineBrush?.Color ?? Colors.Gray;
        using var _ = context.PushTransform(Matrix.CreateScale(scale, scale));
        for (int index = 0; index < Faces.Length; index++)
        {
            double lit = Math.Clamp(Light?.Invoke(index) ?? 1, 0, 1);
            if (lit < 1) context.DrawGeometry(null, Pen(ink, OwlFaces.OutlineOpacity * (1 - lit), OwlFaces.OutlineWidth / scale), Faces[index]);
            if (lit <= 0) continue;
            Color color = Color.FromUInt32(OwlFaces.All[index].Color);
            context.DrawGeometry(new SolidColorBrush(color, lit), Pen(color, lit, OwlFaces.Seam), Faces[index]);
        }
        var features = new SolidColorBrush(Color.FromUInt32(OwlFaces.FeatureColor));
        foreach (Geometry feature in Features) context.DrawGeometry(features, null, feature);
    }

    private static Pen Pen(Color color, double opacity, double width) =>
        new(new SolidColorBrush(color, opacity), width, lineJoin: PenLineJoin.Round);
}
