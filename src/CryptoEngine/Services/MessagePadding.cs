namespace CryptoEngine.Services
{
    /// <summary>
    /// ISO/IEC 7816-4 padding to a multiple of a block size (0x80, then 0x00 bytes): hides the exact
    /// length of a message. At least one byte is always added.
    /// </summary>
    public static class MessagePadding
    {
        public const int DefaultBlockSize = 256;

        public static byte[] Pad(ReadOnlySpan<byte> data, int blockSize = DefaultBlockSize)
        {
            if (blockSize <= 0)
                throw new ArgumentOutOfRangeException(nameof(blockSize));

            int length = (data.Length / blockSize + 1) * blockSize;
            byte[] padded = new byte[length];
            data.CopyTo(padded);
            padded[data.Length] = 0x80;
            return padded;
        }

        public static byte[] Unpad(ReadOnlySpan<byte> padded)
        {
            int index = padded.Length - 1;
            while (index >= 0 && padded[index] == 0x00)
                index--;

            if (index < 0 || padded[index] != 0x80)
                throw new FormatException("Invalid message padding.");

            return padded[..index].ToArray();
        }
    }
}
