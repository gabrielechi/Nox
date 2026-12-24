using System.Diagnostics;
using Avalonia;
using Avalonia.Controls;
using Avalonia.Input;
using Avalonia.Media;
using Client.Core.Branding;

namespace Client.MacOS;

/// <summary>
/// The page shown while the vault opens (sign-in) or the keys are generated (registration), as on Windows and in the
/// Android app: the form goes out and the owl of its logo flies to the middle of the window, where its faces go out and
/// light up again over a ruler. When the sign-in does not go through, the owl flies back and the form returns.
/// </summary>
public partial class MainWindow
{
    private readonly UnlockingMotion _unlocking = new();
    private readonly Stopwatch _unlockingShown = new();
    private readonly ScaleTransform _owlScale = new();
    private readonly TranslateTransform _owlMove = new();
    private readonly TranslateTransform _formMove = new();
    private TimeSpan? _unlockingFrame;
    private bool _unlockingRuns, _unlockingFrameAsked;
    // Where the owl starts, on the logo of the form, and where it stays, inside the page.
    private Rect _owlOnLogo, _owlOnPage;

    private void InitializeUnlockingPage()
    {
        UnlockingOwl.Light = _unlocking.FaceLight;
        UnlockingOwl.RenderTransformOrigin = RelativePoint.Center;
        UnlockingOwl.RenderTransform = new TransformGroup { Children = { _owlScale, _owlMove } };
        AuthSurface.RenderTransform = _formMove;
        Closed += (_, _) => _unlockingRuns = false;
    }

    /// <param name="text">Key of the text under the owl.</param>
    private void ShowUnlockingPage(string text)
    {
        SetTextResource(UnlockingText, "NoxText." + text);
        if (!UnlockingPage.IsVisible)
        {
            // The page keeps this size, so the owl does not move if the window grows for an error message.
            UnlockingPage.Width = AuthScroll.Bounds.Width;
            UnlockingPage.Height = AuthScroll.Bounds.Height;
            UnlockingPage.IsVisible = true;
            UpdateLayout();
            // At rest the owl was left on the logo: measured without that move.
            _owlScale.ScaleX = _owlScale.ScaleY = 1;
            _owlMove.X = _owlMove.Y = 0;
            _owlOnLogo = new Rect(AuthLogo.TranslatePoint(default, UnlockingPage) ?? default, AuthLogo.Bounds.Size);
            _owlOnPage = new Rect(UnlockingOwl.TranslatePoint(default, UnlockingPage) ?? default, UnlockingOwl.Bounds.Size);
            AuthLogo.Opacity = 0;
        }
        AuthSurface.IsHitTestVisible = false;
        KeyboardNavigation.SetTabNavigation(AuthSurface, KeyboardNavigationMode.None);
        UnlockingPage.Focus();

        _unlockingShown.Restart();
        _unlocking.Show();
        DrawUnlockingPage();
        if (_unlockingRuns) return;
        _unlockingRuns = true;
        _unlockingFrame = null;
        AskUnlockingFrame();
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
        if (!UnlockingPage.IsVisible) return;
        bool animate = _unlockingRuns && AuthScreen.IsVisible;
        _unlocking.Hide(animate);
        AuthSurface.IsHitTestVisible = true;
        KeyboardNavigation.SetTabNavigation(AuthSurface, KeyboardNavigationMode.Continue);
        if (UnlockingPage.IsFocused && PasswordBox.IsEnabled) PasswordBox.Focus();
        if (!animate) LeaveUnlockingPage();
    }

    private void LeaveUnlockingPage()
    {
        _unlockingRuns = false;
        DrawUnlockingPage();
        AuthLogo.Opacity = 1;
        UnlockingPage.IsVisible = false;
    }

    private void AskUnlockingFrame()
    {
        if (_unlockingFrameAsked) return;
        _unlockingFrameAsked = true;
        RequestAnimationFrame(UnlockingFrame);
    }

    private void UnlockingFrame(TimeSpan time)
    {
        _unlockingFrameAsked = false;
        if (!_unlockingRuns) return;
        _unlocking.Advance(time - (_unlockingFrame ?? time));
        _unlockingFrame = time;
        if (_unlocking.IsAtRest)
        {
            LeaveUnlockingPage();
            return;
        }
        DrawUnlockingPage();
        AskUnlockingFrame();
    }

    private void DrawUnlockingPage()
    {
        AuthSurface.Opacity = _unlocking.FormOpacity;
        _formMove.Y = _unlocking.FormOffset * UnlockingPage.Height / 12;
        UnlockingDetails.Opacity = _unlocking.DetailsOpacity;
        UnlockingRuler.Turn = _unlocking.Turn;

        double left = 1 - _unlocking.Flight;
        Point move = _owlOnLogo.Center - _owlOnPage.Center;
        _owlScale.ScaleX = _owlScale.ScaleY = 1 + left * (_owlOnLogo.Width / _owlOnPage.Width - 1);
        _owlMove.X = left * move.X;
        _owlMove.Y = left * move.Y;
        UnlockingOwl.InvalidateVisual();
    }
}
