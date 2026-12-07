using System.Security.Cryptography;
using Client.Core.Services;

namespace Client.Core.Tests;

public sealed class SavedPasswordTests : IDisposable
{
    private readonly string _directory = Path.Combine(Path.GetTempPath(), "nox-savedpassword-" + Guid.NewGuid().ToString("N"));
    private readonly byte[] _signature = RandomNumberGenerator.GetBytes(256);

    [Fact]
    public void SealedPasswordOpensWithTheSameSignatureAfterSavingAndLoading()
    {
        byte[] challenge = SavedPasswordFile.NewChallenge();
        SavedPasswordFile sealedFile = SavedPasswordFile.Seal("https://srv2.noxft.it", " Alice ", "Correct-Horse-9!", challenge, _signature);
        string path = SavedPasswordFile.DefaultPath(_directory);
        sealedFile.Save(path);

        Assert.DoesNotContain("Correct-Horse-9!", File.ReadAllText(path));
        SavedPasswordFile loaded = Assert.IsType<SavedPasswordFile>(SavedPasswordFile.Load(path));
        Assert.Equal(challenge, loaded.Challenge);
        Assert.True(loaded.IsFor("https://SRV2.noxft.it", "alice"));
        Assert.False(loaded.IsFor("https://srv2.noxft.it", "bob"));
        Assert.Equal("Correct-Horse-9!", loaded.Open(_signature));
    }

    [Fact]
    public void AnotherSignatureOrAModifiedFileIsRejected()
    {
        SavedPasswordFile file = SavedPasswordFile.Seal("https://srv2.noxft.it", "alice", "Correct-Horse-9!", SavedPasswordFile.NewChallenge(), _signature);
        Assert.ThrowsAny<CryptographicException>(() => file.Open(RandomNumberGenerator.GetBytes(256)));

        file.Username = "bob";
        Assert.ThrowsAny<CryptographicException>(() => file.Open(_signature));
    }

    [Fact]
    public void MissingOrDamagedFileIsNotLoaded()
    {
        string path = SavedPasswordFile.DefaultPath(_directory);
        Assert.Null(SavedPasswordFile.Load(path));
        Directory.CreateDirectory(Path.GetDirectoryName(path)!);
        File.WriteAllText(path, "not json");
        Assert.Null(SavedPasswordFile.Load(path));
    }

    public void Dispose()
    {
        try { Directory.Delete(_directory, recursive: true); } catch (IOException) { }
    }
}
