namespace Client.Core.Branding
{
    /// <summary>
    /// Motion of the page shown while the vault opens, the same as in the Android app: the sign-in form goes out, the owl
    /// flies from the logo to the middle of the page and its faces go out and light up again one after the other, over a
    /// ruler with a cursor that runs back and forth. Each interface calls <see cref="Advance"/> once per frame and draws
    /// what the properties say. Every value moves on from where it is, so an early answer of the server never makes the
    /// page jump.
    /// </summary>
    public sealed class UnlockingMotion
    {
        /// <summary>Seconds for the faces to go out and light up again.</summary>
        public const double TurnDuration = 2.6;

        /// <summary>
        /// A page that opens the vault stays at least this long, so a fast sign-in is an animation and not a flash. The
        /// time includes <see cref="LightUpDuration"/>.
        /// </summary>
        public static readonly TimeSpan MinimumStay = TimeSpan.FromSeconds(1.2);

        /// <summary>Time in which every face lights up, once the vault is open.</summary>
        public static readonly TimeSpan LightUpDuration = TimeSpan.FromSeconds(0.22);

        private const double FormExit = 0.16, FormEntrance = 0.32;
        private const double DetailsExit = 0.16, DetailsEntrance = 0.42;
        // Spring of the owl's flight: a small overshoot.
        private const double Stiffness = 420, DampingRatio = 0.72;
        // A frame that took longer (the interface was busy) moves the animation only by this much, without a jump.
        private const double LongestFrame = 0.05;
        // How many faces the edge of the wave covers, and how lit a face that went out still is.
        private const double Soft = 5, Dimmed = 0.12;

        private bool _shown;
        private bool _waving;
        private double _form = 1;     // the form: 1 in place, 0 gone
        private double _details;      // ruler and text: 1 shown
        private double _wave;         // how much the wave dims the faces: 1 while the vault opens, 0 when lit
        private double _flight, _flightSpeed;

        /// <summary>Position in the turn of the faces, from 0 to 1.</summary>
        public double Turn { get; private set; }

        /// <summary>Where the owl is: 0 on the logo of the form, 1 in the middle of the page. Goes a little past 1.</summary>
        public double Flight => _flight;

        public double FormOpacity => EaseOut(_form);

        /// <summary>How far down the form is, as a part of its way out: 0 in place, 1 gone.</summary>
        public double FormOffset => 1 - EaseOut(_form);

        /// <summary>Opacity of the ruler and of the text under the owl.</summary>
        public double DetailsOpacity => EaseOut(_details);

        /// <summary>True when the form is back in place and nothing moves any more.</summary>
        public bool IsAtRest => !_shown && _form >= 1 && _details <= 0 && _flight == 0 && _flightSpeed == 0;

        /// <summary>The form leaves and the page comes in.</summary>
        public void Show(bool animate = true)
        {
            if (IsAtRest)
            {
                Turn = 0;
                _wave = 1;
            }
            _shown = _waving = true;
            if (animate) return;
            _waving = false;
            _form = _wave = _flightSpeed = 0;
            _details = _flight = 1;
        }

        /// <summary>The vault is open: every face lights up.</summary>
        public void LightUp() => _waving = false;

        /// <summary>The page leaves and the form comes back, with the owl on its logo.</summary>
        public void Hide(bool animate = true)
        {
            _shown = _waving = false;
            if (animate) return;
            _form = 1;
            _details = _wave = _flight = _flightSpeed = 0;
        }

        public void Advance(TimeSpan elapsed)
        {
            double seconds = Math.Clamp(elapsed.TotalSeconds, 0, LongestFrame);
            Turn = (Turn + seconds / TurnDuration) % 1;
            _wave = Move(_wave, _waving, seconds / LightUpDuration.TotalSeconds);
            // One after the other: the form and the text are never seen together.
            if (_shown)
            {
                if (_form <= 0) _details = Move(_details, true, seconds / DetailsEntrance);
                _form = Move(_form, false, seconds / FormExit);
            }
            else
            {
                if (_details <= 0) _form = Move(_form, true, seconds / FormEntrance);
                _details = Move(_details, false, seconds / DetailsExit);
            }
            AdvanceFlight(_shown ? 1 : 0, seconds);
        }

        /// <summary>How lit a face is, from 0 (only its outline) to 1 (full color).</summary>
        public double FaceLight(int face) => 1 + (FaceLight(Turn, face) - 1) * _wave;

        /// <summary>Faces go out during the first half of a turn and light up again during the second, in order.</summary>
        public static double FaceLight(double turn, int face)
        {
            double front = turn * 2 % 1 * (OwlFaces.All.Count + Soft);
            double passed = Math.Clamp((front - face) / Soft, 0, 1);
            double eased = passed * passed * (3 - 2 * passed);
            return Dimmed + (1 - Dimmed) * (turn < 0.5 ? 1 - eased : eased);
        }

        /// <summary>Centre and length of the cursor on a ruler: longer where it runs, shorter where it turns back.</summary>
        public static (double Center, double Length) RulerCursor(double turn, double ruler)
        {
            double angle = turn * 2 * Math.PI;
            double length = ruler * (0.10 + 0.16 * Math.Abs(Math.Sin(angle)));
            return (ruler / 2 - Math.Cos(angle) * (ruler - length) / 2, length);
        }

        private static double Move(double value, bool up, double step) => Math.Clamp(up ? value + step : value - step, 0, 1);

        private static double EaseOut(double progress) => 1 - Math.Pow(1 - progress, 3);

        /// <summary>Exact solution of the damped spring over one frame: the same flight at every frame rate.</summary>
        private void AdvanceFlight(double target, double seconds)
        {
            double frequency = Math.Sqrt(Stiffness), decay = DampingRatio * frequency;
            double damped = frequency * Math.Sqrt(1 - DampingRatio * DampingRatio);
            double distance = _flight - target;
            double swing = (_flightSpeed + decay * distance) / damped;
            double cos = Math.Cos(damped * seconds), sin = Math.Sin(damped * seconds), fade = Math.Exp(-decay * seconds);
            double left = fade * (distance * cos + swing * sin);
            _flightSpeed = fade * (damped * (swing * cos - distance * sin)) - decay * left;
            _flight = target + left;
            if (Math.Abs(left) >= 0.0005 || Math.Abs(_flightSpeed) >= 0.01) return;
            _flight = target;
            _flightSpeed = 0;
        }
    }
}
