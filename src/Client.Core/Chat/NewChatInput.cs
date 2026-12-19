namespace Client.Core.Chat
{
    /// <summary>The username typed in the "New chat" bar, which shows a fixed "@" in front of it.</summary>
    public static class NewChatInput
    {
        /// <summary>
        /// The username without spaces (usernames have none, as in the sign-in screen) and without the "@" in front,
        /// which people often type, or paste, out of habit.
        /// </summary>
        public static string Clean(string? text)
        {
            if (string.IsNullOrEmpty(text)) return string.Empty;
            string compact = new(text.Where(character => !char.IsWhiteSpace(character)).ToArray());
            return compact.TrimStart('@');
        }
    }
}
