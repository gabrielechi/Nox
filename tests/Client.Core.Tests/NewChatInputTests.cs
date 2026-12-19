using Client.Core.Chat;

namespace Client.Core.Tests;

/// <summary>The username typed in the "New chat" bar.</summary>
public class NewChatInputTests
{
    [Theory]
    [InlineData(null, "")]
    [InlineData("", "")]
    [InlineData("   ", "")]
    [InlineData("@", "")]
    [InlineData("alice", "alice")]
    [InlineData("@alice", "alice")]
    [InlineData("@@alice", "alice")]
    [InlineData(" @ali ce\t", "alice")]
    [InlineData("ali@ce", "ali@ce")]
    public void Clean_drops_spaces_and_the_leading_at_sign(string? typed, string expected) =>
        Assert.Equal(expected, NewChatInput.Clean(typed));
}
