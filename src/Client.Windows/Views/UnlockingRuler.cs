using System.Windows;
using System.Windows.Media;
using Client.Core.Branding;
using Paper = Client.Core.Chat.GraphPaper;

namespace Client.Windows.Views
{
    /// <summary>Millimetre ruler under the owl while the vault opens, with a mint cursor that runs back and forth.</summary>
    public sealed class UnlockingRuler : FrameworkElement
    {
        private const double CursorThickness = 3;

        public static readonly DependencyProperty IsLightProperty = DependencyProperty.Register(nameof(IsLight), typeof(bool),
            typeof(UnlockingRuler), new FrameworkPropertyMetadata(false, FrameworkPropertyMetadataOptions.AffectsRender));

        public static readonly DependencyProperty CursorBrushProperty = DependencyProperty.Register(nameof(CursorBrush), typeof(Brush),
            typeof(UnlockingRuler), new FrameworkPropertyMetadata(null, FrameworkPropertyMetadataOptions.AffectsRender));

        /// <summary>Position of the cursor in its run, from 0 to 1 (<see cref="UnlockingMotion.Turn"/>).</summary>
        public static readonly DependencyProperty TurnProperty = DependencyProperty.Register(nameof(Turn), typeof(double),
            typeof(UnlockingRuler), new FrameworkPropertyMetadata(0.0, FrameworkPropertyMetadataOptions.AffectsRender));

        public bool IsLight { get => (bool)GetValue(IsLightProperty); set => SetValue(IsLightProperty, value); }
        public Brush? CursorBrush { get => (Brush?)GetValue(CursorBrushProperty); set => SetValue(CursorBrushProperty, value); }
        public double Turn { get => (double)GetValue(TurnProperty); set => SetValue(TurnProperty, value); }

        public UnlockingRuler()
        {
            IsHitTestVisible = false;
            SnapsToDevicePixels = true;
            SetResourceReference(CursorBrushProperty, "NoxAccentInkBrush");
        }

        protected override void OnRender(DrawingContext context)
        {
            double width = ActualWidth, height = ActualHeight;
            if (width <= 0 || height <= 0) return;
            double scale = VisualTreeHelper.GetDpi(this).PixelsPerDip;
            double pixel = 1 / scale;
            double Snap(double value) => Math.Round(value * scale) / scale + pixel / 2;

            byte ink = IsLight ? (byte)0 : (byte)255;
            var pen = new Pen(new SolidColorBrush(Color.FromArgb(Paper.Ink(IsLight).Ruler, ink, ink, ink)), pixel);
            pen.Freeze();
            double baseline = Snap(height - pixel);
            context.DrawLine(pen, new Point(0, baseline), new Point(width, baseline));
            foreach (var (x, isMajor) in Paper.Lines(0, width))
                context.DrawLine(pen, new Point(Snap(x), baseline), new Point(Snap(x), baseline - (isMajor ? Paper.LongTick : Paper.ShortTick)));

            var (center, length) = UnlockingMotion.RulerCursor(Turn, width);
            context.DrawRectangle(CursorBrush, null, new Rect(center - length / 2, height - CursorThickness, length, CursorThickness));
        }
    }
}
