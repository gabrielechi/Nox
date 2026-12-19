namespace Client.Core.Chat
{
    /// <summary>
    /// Background of "Your chats": graph paper as on noxft.it, a hairline every 10 px and a stronger one every 50 px,
    /// with a millimetre ruler along the window's title bar. Each interface draws it with its own toolkit; the
    /// measures and the ink live here so the two clients (and the site) stay alike.
    /// </summary>
    public static class GraphPaper
    {
        public const double MinorStep = 10;
        public const double MajorStep = 50;
        /// <summary>Ruler ticks: a short one on every line, a long one on every major line.</summary>
        public const double ShortTick = 4;
        public const double LongTick = 9;

        /// <summary>
        /// Opacity (0-255) of the minor lines, the major lines and the ruler: black ink on the light paper, white ink on
        /// the dark one, as on the site (4.5 % and 13 % black; 3.5 % and 10 % white).
        /// </summary>
        public static (byte Minor, byte Major, byte Ruler) Ink(bool light) => light ? ((byte)12, (byte)33, (byte)80) : ((byte)9, (byte)26, (byte)64);

        /// <summary>
        /// The lines that cross a strip of the given length whose start lies <paramref name="origin"/> px after the
        /// paper's zero: their position inside the strip and whether they are major lines.
        /// </summary>
        public static IEnumerable<(double Position, bool Major)> Lines(double origin, double length)
        {
            long index = (long)Math.Ceiling(origin / MinorStep - 1e-9);
            for (double position = index * MinorStep - origin; position <= length + 1e-9; position = ++index * MinorStep - origin)
                yield return (position, index % (long)(MajorStep / MinorStep) == 0);
        }
    }
}
