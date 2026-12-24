using Client.Core.Branding;

namespace Client.Core.Tests;

public class UnlockingMotionTests
{
    private static readonly TimeSpan Frame = TimeSpan.FromSeconds(1 / 60.0);

    private static void Run(UnlockingMotion motion, double seconds)
    {
        for (int frame = 0; frame < seconds * 60; frame++) motion.Advance(Frame);
    }

    [Fact]
    public void Faces_go_out_in_order_and_light_up_again()
    {
        int last = OwlFaces.All.Count - 1;
        Assert.Equal(1, UnlockingMotion.FaceLight(0, 0), 6);
        Assert.True(UnlockingMotion.FaceLight(0.2, 0) < UnlockingMotion.FaceLight(0.2, last));
        Assert.All(Enumerable.Range(0, last + 1), face => Assert.InRange(UnlockingMotion.FaceLight(0.4999, face), 0.11, 0.13));
        Assert.True(UnlockingMotion.FaceLight(0.7, 0) > UnlockingMotion.FaceLight(0.7, last));
        Assert.All(Enumerable.Range(0, last + 1), face => Assert.InRange(UnlockingMotion.FaceLight(0.9999, face), 0.99, 1));
    }

    [Fact]
    public void The_cursor_stays_on_the_ruler()
    {
        for (double turn = 0; turn < 1; turn += 0.01)
        {
            var (center, length) = UnlockingMotion.RulerCursor(turn, 200);
            Assert.InRange(center - length / 2, -1e-6, 200);
            Assert.InRange(center + length / 2, 0, 200 + 1e-6);
        }
    }

    [Fact]
    public void The_owl_flies_to_the_page_and_back_to_the_logo()
    {
        var motion = new UnlockingMotion();
        Assert.True(motion.IsAtRest);

        motion.Show();
        double farthest = 0;
        for (int frame = 0; frame < 60; frame++)
        {
            motion.Advance(Frame);
            farthest = Math.Max(farthest, motion.Flight);
            Assert.True(motion.FormOpacity == 0 || motion.DetailsOpacity == 0, "the form and the text are seen together");
        }
        Assert.InRange(farthest, 1.01, 1.06);
        Assert.Equal((1, 0, 1), (motion.Flight, motion.FormOpacity, motion.DetailsOpacity));
        Assert.True(motion.FaceLight(0) < 0.2);

        motion.Hide();
        Run(motion, 1);
        Assert.True(motion.IsAtRest);
        Assert.Equal((0, 1, 0), (motion.Flight, motion.FormOpacity, motion.DetailsOpacity));
        Assert.All(Enumerable.Range(0, OwlFaces.All.Count), face => Assert.Equal(1, motion.FaceLight(face)));
    }

    [Theory]
    [InlineData(0.05)]
    [InlineData(0.2)]
    [InlineData(0.4)]
    public void An_early_answer_never_makes_the_page_jump(double answer)
    {
        var motion = new UnlockingMotion();
        motion.Show();
        Run(motion, answer);
        double flight = motion.Flight, form = motion.FormOpacity, details = motion.DetailsOpacity, light = motion.FaceLight(0);
        motion.Hide();
        for (int frame = 0; frame < 60; frame++)
        {
            motion.Advance(Frame);
            Assert.InRange(Math.Abs(motion.Flight - flight), 0, 0.2);
            Assert.InRange(Math.Abs(motion.FormOpacity - form), 0, 0.3);
            Assert.InRange(Math.Abs(motion.DetailsOpacity - details), 0, 0.3);
            Assert.InRange(Math.Abs(motion.FaceLight(0) - light), 0, 0.2);
            (flight, form, details, light) = (motion.Flight, motion.FormOpacity, motion.DetailsOpacity, motion.FaceLight(0));
        }
        Assert.True(motion.IsAtRest);
    }

    [Fact]
    public void Every_face_is_lit_when_the_vault_is_open()
    {
        var motion = new UnlockingMotion();
        motion.Show();
        Run(motion, 1);
        motion.LightUp();
        Run(motion, UnlockingMotion.LightUpDuration.TotalSeconds + 0.02);
        Assert.All(Enumerable.Range(0, OwlFaces.All.Count), face => Assert.Equal(1, motion.FaceLight(face)));
        Assert.Equal(1, motion.Flight, 3);
    }

    [Fact]
    public void Without_animations_the_page_is_still_and_lit()
    {
        var motion = new UnlockingMotion();
        motion.Show(animate: false);
        Assert.Equal((1, 0, 1), (motion.Flight, motion.FormOpacity, motion.DetailsOpacity));
        Assert.Equal(1, motion.FaceLight(0));
        motion.Hide(animate: false);
        Assert.True(motion.IsAtRest);
    }
}
