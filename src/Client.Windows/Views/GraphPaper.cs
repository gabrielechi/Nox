using System.Windows;
using System.Windows.Media;
using Paper = Client.Core.Chat.GraphPaper;

namespace Client.Windows.Views
{
    /// <summary>
    /// Graph paper with an optional millimetre ruler (see <see cref="Paper"/>), drawn on whole device pixels so the
    /// hairlines stay sharp at every display scale.
    /// </summary>
    public sealed class GraphPaper : FrameworkElement
    {
        public static readonly DependencyProperty IsLightProperty = DependencyProperty.Register(nameof(IsLight), typeof(bool),
            typeof(GraphPaper), new FrameworkPropertyMetadata(false, FrameworkPropertyMetadataOptions.AffectsRender));

        /// <summary>How far below the paper's zero this element starts (to continue a strip drawn above it).</summary>
        public static readonly DependencyProperty OriginYProperty = DependencyProperty.Register(nameof(OriginY), typeof(double),
            typeof(GraphPaper), new FrameworkPropertyMetadata(0.0, FrameworkPropertyMetadataOptions.AffectsRender));

        /// <summary>Height of the ruler's baseline, ticks going up from it; NaN for no ruler.</summary>
        public static readonly DependencyProperty RulerYProperty = DependencyProperty.Register(nameof(RulerY), typeof(double),
            typeof(GraphPaper), new FrameworkPropertyMetadata(double.NaN, FrameworkPropertyMetadataOptions.AffectsRender));

        public bool IsLight { get => (bool)GetValue(IsLightProperty); set => SetValue(IsLightProperty, value); }
        public double OriginY { get => (double)GetValue(OriginYProperty); set => SetValue(OriginYProperty, value); }
        public double RulerY { get => (double)GetValue(RulerYProperty); set => SetValue(RulerYProperty, value); }

        public GraphPaper()
        {
            IsHitTestVisible = false;
            SnapsToDevicePixels = true;
        }

        protected override void OnRender(DrawingContext context)
        {
            double width = ActualWidth, height = ActualHeight;
            if (width <= 0 || height <= 0) return;
            double scale = VisualTreeHelper.GetDpi(this).PixelsPerDip;
            double pixel = 1 / scale;
            double Snap(double value) => Math.Round(value * scale) / scale + pixel / 2;

            var (minorInk, majorInk, rulerInk) = Paper.Ink(IsLight);
            byte ink = IsLight ? (byte)0 : (byte)255;
            Pen Pen(byte alpha)
            {
                var pen = new Pen(new SolidColorBrush(Color.FromArgb(alpha, ink, ink, ink)), pixel);
                pen.Freeze();
                return pen;
            }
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
}
