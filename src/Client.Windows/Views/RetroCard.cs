using System.Windows;
using System.Windows.Controls;
using System.Windows.Media;

namespace Client.Windows.Views
{
    /// <summary>
    /// Card in the style of noxft.it's retro panels: square, with an extrusion of three solid steps towards the top right,
    /// each outlined in the ink colour. WPF has no stacked box shadows, so the steps are painted here, outside the
    /// card's bounds, before the border and background.
    /// </summary>
    public class RetroCard : Border
    {
        /// <summary>Offset of each step, in device-independent pixels.</summary>
        public const double Step = 3;

        /// <summary>Number of steps.</summary>
        public const int Steps = 3;

        /// <summary>Width of the ink outline around the steps.</summary>
        public const double Outline = 2;

        public static readonly DependencyProperty StepBrushProperty = DependencyProperty.Register(nameof(StepBrush), typeof(Brush),
            typeof(RetroCard), new FrameworkPropertyMetadata(null, FrameworkPropertyMetadataOptions.AffectsRender));

        public static readonly DependencyProperty LineBrushProperty = DependencyProperty.Register(nameof(LineBrush), typeof(Brush),
            typeof(RetroCard), new FrameworkPropertyMetadata(null, FrameworkPropertyMetadataOptions.AffectsRender));

        public Brush? StepBrush { get => (Brush?)GetValue(StepBrushProperty); set => SetValue(StepBrushProperty, value); }
        public Brush? LineBrush { get => (Brush?)GetValue(LineBrushProperty); set => SetValue(LineBrushProperty, value); }

        public RetroCard()
        {
            SnapsToDevicePixels = true;
            SetResourceReference(StepBrushProperty, "NoxAccentBrush");
            SetResourceReference(LineBrushProperty, "NoxRetroLineBrush");
        }

        protected override void OnRender(DrawingContext context)
        {
            var bounds = new Rect(RenderSize);
            if (!bounds.IsEmpty && bounds.Width > 0 && bounds.Height > 0)
            {
                // Farthest step first; every outline goes under every step, so only the outer edge of the stair is inked.
                if (LineBrush is { } line)
                    for (int i = Steps; i >= 1; i--)
                    {
                        Rect rect = Shift(bounds, i);
                        rect.Inflate(Outline, Outline);
                        context.DrawRectangle(line, null, rect);
                    }
                if (StepBrush is { } step)
                    for (int i = Steps; i >= 1; i--)
                        context.DrawRectangle(step, null, Shift(bounds, i));
            }
            base.OnRender(context);
        }

        private static Rect Shift(Rect bounds, int step)
        {
            Rect rect = bounds;
            rect.Offset(Step * step, -Step * step);
            return rect;
        }
    }
}
