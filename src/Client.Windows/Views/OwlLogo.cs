using System.Windows;
using System.Windows.Media;
using Client.Core.Branding;

namespace Client.Windows.Views
{
    /// <summary>The owl of NOX drawn from its faces (<see cref="OwlFaces"/>), as wide as the element.</summary>
    public sealed class OwlLogo : FrameworkElement
    {
        private static readonly Geometry[] Faces = [.. OwlFaces.All.Select(face => Outline(face.Data))];
        private static readonly Geometry[] Features = [.. OwlFaces.Features.Select(Outline)];

        /// <summary>Ink of the faces that are not lit.</summary>
        public static readonly DependencyProperty LineBrushProperty = DependencyProperty.Register(nameof(LineBrush), typeof(SolidColorBrush),
            typeof(OwlLogo), new FrameworkPropertyMetadata(null, FrameworkPropertyMetadataOptions.AffectsRender));

        public SolidColorBrush? LineBrush { get => (SolidColorBrush?)GetValue(LineBrushProperty); set => SetValue(LineBrushProperty, value); }

        /// <summary>How lit each face is, from 0 (only its outline) to 1 (full color); all lit when null. Read while
        /// drawing: call <see cref="UIElement.InvalidateVisual"/> when it changes.</summary>
        public Func<int, double>? Light { get; set; }

        public OwlLogo()
        {
            IsHitTestVisible = false;
            SetResourceReference(LineBrushProperty, "NoxTextMutedBrush");
        }

        protected override Size MeasureOverride(Size available)
        {
            double width = double.IsFinite(available.Width) ? available.Width : OwlFaces.Width;
            return new Size(width, width * OwlFaces.Height / OwlFaces.Width);
        }

        protected override void OnRender(DrawingContext context)
        {
            double scale = ActualWidth / OwlFaces.Width;
            if (scale <= 0) return;
            Color ink = LineBrush?.Color ?? Colors.Gray;
            context.PushTransform(new ScaleTransform(scale, scale));
            for (int index = 0; index < Faces.Length; index++)
            {
                double lit = Math.Clamp(Light?.Invoke(index) ?? 1, 0, 1);
                if (lit < 1) context.DrawGeometry(null, Pen(ink, OwlFaces.OutlineOpacity * (1 - lit), OwlFaces.OutlineWidth / scale), Faces[index]);
                if (lit > 0)
                {
                    Color color = ToColor(OwlFaces.All[index].Color);
                    context.DrawGeometry(Brush(color, lit), Pen(color, lit, OwlFaces.Seam), Faces[index]);
                }
            }
            foreach (Geometry feature in Features) context.DrawGeometry(Brush(ToColor(OwlFaces.FeatureColor), 1), null, feature);
            context.Pop();
        }

        private static Geometry Outline(string data)
        {
            Geometry geometry = Geometry.Parse(data);
            if (geometry.CanFreeze) geometry.Freeze();
            return geometry;
        }

        private static Color ToColor(uint argb) => Color.FromArgb((byte)(argb >> 24), (byte)(argb >> 16), (byte)(argb >> 8), (byte)argb);

        private static SolidColorBrush Brush(Color color, double opacity)
        {
            var brush = new SolidColorBrush(Color.FromArgb((byte)Math.Round(color.A * opacity), color.R, color.G, color.B));
            brush.Freeze();
            return brush;
        }

        private static Pen Pen(Color color, double opacity, double width)
        {
            var pen = new Pen(Brush(color, opacity), width) { LineJoin = PenLineJoin.Round };
            pen.Freeze();
            return pen;
        }
    }
}
