using CryptoEngine.Models;
using CryptoEngine.Services;
using Sodium;

namespace CryptoEngine.Tests;

/// <summary>
/// X3DH used by file transfers must not change: the expected values were produced by X3dhService before the
/// PQXDH work (commit 25a33a9) from fixed keys, so files sent by NOX 3.7 keep decrypting.
/// </summary>
public class X3dhRegressionTests
{
    private static byte[] Seq(byte start) => Enumerable.Range(0, 32).Select(i => (byte)(start + i * 7)).ToArray();
    private static readonly byte[] IkA = Seq(1), IkB = Seq(40), Spk = Seq(80), Opk = Seq(120), Ek = Seq(160);
    private static readonly byte[] EdA = Enumerable.Repeat((byte)0xA5, 32).ToArray();
    private static readonly Guid Context = Guid.Parse("11111111-2222-3333-4444-555555555555");
    private readonly X3dhService _x3dh = new(new KeyPairService(), new HkdfService());

    [Theory]
    [InlineData(true, "F073AC903D509CE50ABB7F000717C6810165AA72BC796A2C7AB436750705B6AE")]
    [InlineData(false, "CCCD1AE94BAF4C8E0F93402F2415F8CE7A7289719C1B0AD38281B9168165E551")]
    public void RecipientRootKeyIsUnchanged(bool withOpk, string expected)
    {
        var header = new X3dhMessageHeader(1, Context, "alice", ScalarMult.Base(IkA), EdA, ScalarMult.Base(Ek), 7, withOpk ? 9 : null);
        var result = _x3dh.CreateRecipientSecret(new X3dhRecipientSecretInput("bob", IkB, Spk, 7, withOpk ? Opk : null, withOpk ? 9 : null, header));
        Assert.Equal(expected, Convert.ToHexString(result.RootKey));
    }

    [Fact]
    public void SignedPreKeySignatureMessageIsUnchanged()
    {
        Assert.Equal(
            "4E4F582D583344482D53504B2D5349474E41545552452D563107000000677C80D9E677F63351B7A29DCE4C62A49C71E5451A3AC5508F8C83F040320634",
            Convert.ToHexString(X3dhService.BuildSignedPreKeySignatureMessage(7, ScalarMult.Base(Spk))));
    }

    [Fact]
    public void HeaderJsonIsUnchanged()
    {
        var header = new X3dhMessageHeader(1, Context, "alice", ScalarMult.Base(IkA), EdA, ScalarMult.Base(Ek), 7, 9);
        Assert.Equal(
            "7B2276657273696F6E223A312C227472616E73666572436F6E746578744964223A2231313131313131312D323232322D333333332D343434342D353535353535353535353535222C2273656E646572557365726E616D65223A22616C696365222C2273656E6465725832353531394964656E746974795075626C69634B6579223A227950374B6762345A624E38737265712F4538535150585979334F53565771614C626C32613376564F4A68593D222C2273656E646572456432353531394964656E746974795075626C69634B6579223A227061576C7061576C7061576C7061576C7061576C7061576C7061576C7061576C7061576C7061576C7061553D222C2273656E646572457068656D6572616C5075626C69634B6579223A22506B584F344F64364B507756365848466B6F6A462B68756C59755A6A4450706A66795A3450434455646A453D222C22726563697069656E745369676E65645072654B65794964223A372C22726563697069656E744F6E6554696D655072654B65794964223A397D",
            Convert.ToHexString(new X3dhHeaderJsonSerializer().Serialize(header)));
    }

    [Fact]
    public void SenderAndRecipientStillAgree()
    {
        var keys = new KeyPairService();
        var bob = keys.GenerateX25519KeyPair(); var bobEd = keys.GenerateEd25519KeyPair(); var spk = keys.GenerateX25519KeyPair();
        var alice = keys.GenerateX25519KeyPair(); var aliceEd = keys.GenerateEd25519KeyPair();
        var bundle = new X3dhPreKeyBundle("bob", bob.PublicKey, bobEd.PublicKey, 1, spk.PublicKey,
            keys.Sign(X3dhService.BuildSignedPreKeySignatureMessage(1, spk.PublicKey), bobEd.PrivateKey), null, null);
        var sent = _x3dh.CreateSenderSecret(new X3dhSenderSecretInput("alice", alice.PrivateKey, alice.PublicKey, aliceEd.PublicKey, bundle));
        var received = _x3dh.CreateRecipientSecret(new X3dhRecipientSecretInput("bob", bob.PrivateKey, spk.PrivateKey, 1, null, null, sent.Header));
        Assert.Equal(sent.RootKey, received.RootKey);
    }
}
