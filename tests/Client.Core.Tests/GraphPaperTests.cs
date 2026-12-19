using Client.Core.Chat;

namespace Client.Core.Tests;

/// <summary>The graph paper behind "Your chats".</summary>
public class GraphPaperTests
{
    [Fact]
    public void A_line_every_10_px_and_a_major_one_every_50()
    {
        var lines = GraphPaper.Lines(0, 100).ToList();
        Assert.Equal(Enumerable.Range(0, 11).Select(i => i * 10.0), lines.Select(line => line.Position));
        Assert.Equal([0.0, 50.0, 100.0], lines.Where(line => line.Major).Select(line => line.Position));
    }

    [Fact]
    public void A_strip_further_down_continues_the_same_paper()
    {
        // The page starts under the 34 px title bar: its lines fall at 40, 50 (major), 60 … of the window.
        var lines = GraphPaper.Lines(34, 30).ToList();
        Assert.Equal([6.0, 16.0, 26.0], lines.Select(line => line.Position));
        Assert.Equal([16.0], lines.Where(line => line.Major).Select(line => line.Position));
    }

    [Fact]
    public void Light_paper_has_darker_ink_than_the_lines_of_the_dark_one()
    {
        var light = GraphPaper.Ink(light: true);
        Assert.True(light.Minor < light.Major && light.Major < light.Ruler);
        var dark = GraphPaper.Ink(light: false);
        Assert.True(dark.Minor < dark.Major && dark.Major < dark.Ruler);
    }
}
