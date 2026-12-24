namespace Client.Core.Branding
{
    /// <summary>One face of the owl: its color and its outline, in path syntax, on the grid of <see cref="OwlFaces"/>.</summary>
    public sealed record OwlFace(uint Color, string Data);

    /// <summary>
    /// The owl of NOX as its faces, traced from the logo: sharp at every size, and each face can be lit by itself. The
    /// same outlines as in the Android app, in the colors of the desktop logo. In the order of a turn around the head,
    /// starting from the left ear.
    /// </summary>
    public static class OwlFaces
    {
        public const double Width = 480;
        public const double Height = 374;

        public static IReadOnlyList<OwlFace> All { get; } =
        [
            new(0xFF00F5D4, "M4 1 L127 117 L41 103 C16 86 -4 50 4 1 Z"),
            new(0xFF01A58B, "M4 1 C36 26 64 46 106 46 C150 44 188 45 235 71 L127 117 Z"),
            new(0xFF01F4D4, "M127 117 L235 71 L214 172 L235 212 L235 308 L203 302 L148 225 Z"),
            new(0xFF0686F8, "M235 71 L346 113 L390 180 L346 236 L248 291 L235 308 L235 212 L214 172 Z"),
            new(0xFF0041F9, "M235 71 C284 38 330 46 372 45 C408 44 440 24 466 2 L346 113 Z"),
            new(0xFF9C30F9, "M466 2 C473 52 458 86 430 103 L346 113 Z"),
            new(0xFF7F21F7, "M346 113 L430 103 C453 126 459 154 457 181 L346 236 L330 180 Z"),
            new(0xFF5F18E3, "M346 236 L457 181 C456 217 441 250 417 272 Z"),
            new(0xFF271DA4, "M346 236 L417 272 C386 306 334 318 289 333 Z"),
            new(0xFF019584, "M346 236 L289 333 C266 341 250 350 235 363 L203 302 L235 308 L248 291 Z"),
            new(0xFF2014BC, "M41 260 L203 302 L235 363 C205 340 172 334 143 324 C100 310 64 292 41 260 Z"),
            new(0xFF0043F6, "M88 200 L148 225 L203 302 L41 260 C36 253 33 246 30 238 Z"),
            new(0xFF026878, "M127 117 L140 160 L88 200 L30 238 L18 210 Z"),
            new(0xFF018E93, "M41 103 L127 117 L18 210 C8 172 14 134 41 103 Z"),
        ];

        /// <summary>Eyes and beak: always drawn, over the faces.</summary>
        public static IReadOnlyList<string> Features { get; } =
        [
            "M131 122 C178 122 207 158 225 205 L183 167 C186 200 164 226 131 226 C102 226 80 203 80 174 C80 145 102 122 131 122 Z",
            "M338 122 C291 122 262 158 244 205 L287 168 C284 200 306 226 338 226 C367 226 389 203 389 174 C389 145 367 122 338 122 Z",
            "M235 214 L265 260 L235 308 L204 260 Z",
        ];

        public const uint FeatureColor = 0xFF17114A;

        /// <summary>Width of the line that covers the hairline antialiasing leaves between two faces, on the grid.</summary>
        public const double Seam = 1.2;

        /// <summary>Outline of a face that is not lit: its width in device-independent pixels and its strongest opacity.</summary>
        public const double OutlineWidth = 1.25;
        public const double OutlineOpacity = 0.55;
    }
}
