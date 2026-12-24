using System.Diagnostics;
using System.Windows;
using System.Windows.Automation.Peers;
using System.Windows.Controls;
using System.Windows.Input;
using System.Windows.Media;
using Client.Core.Branding;

namespace Client.Windows;

/// <summary>
/// The page shown while the vault opens (sign-in) or the keys are generated (registration), as in the Android app: the
/// form goes out and the owl of its logo flies to the middle of the window, where its faces go out and light up again
/// over a ruler. When the sign-in does not go through, the owl flies back and the form returns. With the animations of
/// Windows turned off the page is still.
/// </summary>
public partial class MainWindow
{
    private readonly UnlockingMotion _unlocking = new();
    private readonly Stopwatch _unlockingShown = new();
    private readonly ScaleTransform _owlScale = new();
    private readonly TranslateTransform _owlMove = new();
    private readonly TranslateTransform _formMove = new();
    private TimeSpan _unlockingFrame;
    private bool _unlockingRuns;
    // Where the owl starts, on the logo of the form, and where it stays, inside the page.
    private Rect _owlOnLogo, _owlOnPage;

    private void InitializeUnlockingPage()
    {
        UnlockingOwl.Light = _unlocking.FaceLight;
        UnlockingOwl.RenderTransformOrigin = new Point(0.5, 0.5);
        UnlockingOwl.RenderTransform = new TransformGroup { Children = { _owlScale, _owlMove } };
        AuthSurface.RenderTransform = _formMove;
        Closed += (_, _) => StopUnlockingFrames();
    }

    /// <param name="text">Key of the text under the owl.</param>
    private void ShowUnlockingPage(string text)
    {
        UnlockingText.SetResourceReference(TextBlock.TextProperty, "NoxText." + text);
        if (UnlockingPage.Visibility != Visibility.Visible)
        {
            // The page keeps this height, so the owl does not move if the window grows for an error message.
            UnlockingPage.Height = Math.Max(1, AuthScreen.ActualHeight - AuthFooterHeight);
            UnlockingPage.Visibility = Visibility.Visible;
            AuthScreen.UpdateLayout();
            // At rest the owl was left on the logo: measured without that move.
            _owlScale.ScaleX = _owlScale.ScaleY = 1;
            _owlMove.X = _owlMove.Y = 0;
            _owlOnLogo = AuthLogo.TransformToVisual(UnlockingPage).TransformBounds(new Rect(AuthLogo.RenderSize));
            _owlOnPage = new Rect(UnlockingOwl.TranslatePoint(new Point(), UnlockingPage), UnlockingOwl.RenderSize);
            AuthLogo.Visibility = Visibility.Hidden;
        }
        AuthSurface.IsHitTestVisible = false;
        KeyboardNavigation.SetTabNavigation(AuthSurface, KeyboardNavigationMode.None);
        UnlockingPage.Focus();
        UIElementAutomationPeer.CreatePeerForElement(UnlockingText)?.RaiseAutomationEvent(AutomationEvents.LiveRegionChanged);

        _unlockingShown.Restart();
        _unlocking.Show(SystemParameters.ClientAreaAnimation);
        DrawUnlockingPage();
        if (SystemParameters.ClientAreaAnimation) StartUnlockingFrames();
    }

    /// <summary>The vault is open: every face lights up, then the dashboard can take the place of the page.</summary>
    private async Task FinishUnlockingAsync()
    {
        if (!_unlockingRuns) return;
        TimeSpan wait = UnlockingMotion.MinimumStay - UnlockingMotion.LightUpDuration - _unlockingShown.Elapsed;
        if (wait > TimeSpan.Zero) await Task.Delay(wait);
        _unlocking.LightUp();
        await Task.Delay(UnlockingMotion.LightUpDuration);
    }

    /// <summary>Back to the form, or straight out of the way when the dashboard is already shown.</summary>
    private void HideUnlockingPage()
    {
        if (UnlockingPage.Visibility != Visibility.Visible) return;
        bool animate = _unlockingRuns && AuthScreen.Visibility == Visibility.Visible;
        _unlocking.Hide(animate);
        AuthSurface.IsHitTestVisible = true;
        KeyboardNavigation.SetTabNavigation(AuthSurface, KeyboardNavigationMode.Continue);
        if (UnlockingPage.IsKeyboardFocused && PasswordBox.IsEnabled) FocusPasswordField();
        if (!animate) LeaveUnlockingPage();
    }

    private void LeaveUnlockingPage()
    {
        StopUnlockingFrames();
        DrawUnlockingPage();
        AuthLogo.Visibility = Visibility.Visible;
        UnlockingPage.Visibility = Visibility.Collapsed;
    }

    private void StartUnlockingFrames()
    {
        if (_unlockingRuns) return;
        _unlockingRuns = true;
        _unlockingFrame = TimeSpan.Zero;
        CompositionTarget.Rendering += UnlockingFrame;
    }

    private void StopUnlockingFrames()
    {
        _unlockingRuns = false;
        CompositionTarget.Rendering -= UnlockingFrame;
    }

    private void UnlockingFrame(object? sender, EventArgs e)
    {
        // WPF can raise the event more than once for the same frame.
        TimeSpan time = ((RenderingEventArgs)e).RenderingTime;
        if (time == _unlockingFrame) return;
        TimeSpan elapsed = _unlockingFrame == TimeSpan.Zero ? TimeSpan.Zero : time - _unlockingFrame;
        _unlockingFrame = time;
        _unlocking.Advance(elapsed);
        if (_unlocking.IsAtRest) LeaveUnlockingPage();
        else DrawUnlockingPage();
    }

    private void DrawUnlockingPage()
    {
        AuthSurface.Opacity = _unlocking.FormOpacity;
        _formMove.Y = _unlocking.FormOffset * UnlockingPage.Height / 12;
        UnlockingDetails.Opacity = _unlocking.DetailsOpacity;
        UnlockingRuler.Turn = _unlocking.Turn;

        double left = 1 - _unlocking.Flight;
        _owlScale.ScaleX = _owlScale.ScaleY = 1 + left * (_owlOnLogo.Width / _owlOnPage.Width - 1);
        _owlMove.X = left * (_owlOnLogo.X + _owlOnLogo.Width / 2 - _owlOnPage.X - _owlOnPage.Width / 2);
        _owlMove.Y = left * (_owlOnLogo.Y + _owlOnLogo.Height / 2 - _owlOnPage.Y - _owlOnPage.Height / 2);
        UnlockingOwl.InvalidateVisual();
    }
}
