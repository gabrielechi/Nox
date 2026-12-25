using System.Windows;
using System.Windows.Media;

namespace Client.Windows.Views
{
    /// <summary>
    /// Top-left edge of a surface that looks carved out of the block around it: the corner is rounded off with the colour
    /// of the block, a line follows the edge and a soft shadow falls inwards. It lies over the content and ignores the mouse.
    /// </summary>
    public sealed class CarvedEdge : FrameworkElement
    {
        private const double Radius = 14;
        private const double ShadowDepth = 11;

        public static readonly DependencyProperty SurfaceProperty = DependencyProperty.Register(nameof(Surface), typeof(Brush),
            typeof(CarvedEdge), new FrameworkPropertyMetadata(null, FrameworkPropertyMetadataOptions.AffectsRender));
        public static readonly DependencyProperty EdgeProperty = DependencyProperty.Register(nameof(Edge), typeof(Brush),
            typeof(CarvedEdge), new FrameworkPropertyMetadata(null, FrameworkPropertyMetadataOptions.AffectsRender));
        public static readonly DependencyProperty ShadowProperty = DependencyProperty.Register(nameof(Shadow), typeof(Brush),
            typeof(CarvedEdge), new FrameworkPropertyMetadata(null, FrameworkPropertyMetadataOptions.AffectsRender));

        /// <summary>Colour of the block around.</summary>
        public Brush? Surface { get => (Brush?)GetValue(SurfaceProperty); set => SetValue(SurfaceProperty, value); }
        public Brush? Edge { get => (Brush?)GetValue(EdgeProperty); set => SetValue(EdgeProperty, value); }
        /// <summary>The shadow where it is darkest, next to the edge.</summary>
        public Brush? Shadow { get => (Brush?)GetValue(ShadowProperty); set => SetValue(ShadowProperty, value); }

        public CarvedEdge() => IsHitTestVisible = false;

        protected override void OnRender(DrawingContext context)
        {
            double width = ActualWidth, height = ActualHeight;
            if (width <= Radius || height <= Radius) return;
            double scale = VisualTreeHelper.GetDpi(this).PixelsPerDip;
            double pixel = 1 / scale, line = Math.Max(1, Math.Round(scale)) * pixel;

            // Rings one device pixel wide, each fainter than the one before.
            int rings = (int)Math.Round(ShadowDepth * scale);
            for (int i = 0; i < rings; i++)
            {
                double left = 1 - (double)i / rings;
                context.PushOpacity(left * left);
                context.DrawGeometry(null, new Pen(Shadow, pixel), Outline(line + (i + .5) * pixel, width, height));
                context.Pop();
            }
            context.DrawGeometry(Surface, null, Corner());
            context.DrawGeometry(null, new Pen(Edge, line), Outline(line / 2, width, height));
        }

        /// <summary>The edge moved inwards by <paramref name="inset"/>: up the left side, round the corner, along the top.</summary>
        private static StreamGeometry Outline(double inset, double width, double height)
        {
            var geometry = new StreamGeometry();
            using (StreamGeometryContext path = geometry.Open())
            {
                path.BeginFigure(new Point(inset, height), false, false);
                path.LineTo(new Point(inset, Radius), true, false);
                path.ArcTo(new Point(Radius, inset), new Size(Radius - inset, Radius - inset), 0, false, SweepDirection.Clockwise, true, false);
                path.LineTo(new Point(width, inset), true, false);
            }
            return geometry;
        }

        /// <summary>What the rounding leaves outside the edge.</summary>
        private static StreamGeometry Corner()
        {
            var geometry = new StreamGeometry();
            using (StreamGeometryContext path = geometry.Open())
            {
                path.BeginFigure(new Point(0, 0), true, true);
                path.LineTo(new Point(0, Radius), true, false);
                path.ArcTo(new Point(Radius, 0), new Size(Radius, Radius), 0, false, SweepDirection.Clockwise, true, false);
            }
            return geometry;
        }
    }
}
