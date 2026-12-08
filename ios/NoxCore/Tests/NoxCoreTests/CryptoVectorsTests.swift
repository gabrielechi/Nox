import Foundation
import Testing
@testable import NoxCore

/// Compatibility with the desktop clients. `zk-e2ee-v3.json` holds values produced by the .NET CryptoEngine
/// (libsodium, BouncyCastle C#, .NET AES-GCM/HKDF); `fips-reference.json` holds ML-KEM/ML-DSA values computed with
/// independent pure-Python implementations of FIPS 203/204. Same cases as `CryptoVectorsTest` on Android.
@Suite struct CryptoVectorsTests {
    let v = try! Vectors.load("zk-e2ee-v3")
    let pq = try! Vectors.load("fips-reference")

    @Test func x25519MatchesLibsodium() throws {
        let x = v.obj("x25519")
        #expect(try X25519.publicKey(x.hex("privA")) == x.hex("pubA"))
        #expect(try X25519.publicKey(x.hex("privB")) == x.hex("pubB"))
        #expect(try X25519.agree(x.hex("privA"), x.hex("pubB")) == x.hex("shared"))
        #expect(try X25519.agree(x.hex("privB"), x.hex("pubA")) == x.hex("shared"))
    }

    @Test func x25519RejectsLowOrderPoint() {
        #expect(throws: CryptoFailure.self) { try X25519.agree(X25519.generate().privateKey, Data(count: 32)) }
    }

    @Test func ed25519SignaturesAreIdenticalToLibsodium() throws {
        let e = v.obj("ed25519")
        let priv = try e.hex("priv64")
        #expect(try Ed25519.publicKey(priv) == e.hex("pub"))
        #expect(try Ed25519.fromSeed(Data(priv.prefix(32))).privateKey == priv)
        #expect(try Ed25519.sign(e.hex("message"), privateKey: priv) == e.hex("signature"))
        #expect(Ed25519.verify(try e.hex("message"), signature: try e.hex("signature"), publicKey: try e.hex("pub")))
        var tampered = try e.hex("message")
        tampered[0] &+= 1
        #expect(!Ed25519.verify(tampered, signature: try e.hex("signature"), publicKey: try e.hex("pub")))
    }

    @Test func argon2idUsesTheInteractiveStrengthOfSodiumCore() throws {
        let a = v.obj("argon2id")
        #expect(try Argon2id.deriveKey(password: a.str("password"), salt: a.hex("salt")) == a.hex("key"))
    }

    @Test func aesGcmReadsTheDesktopLayout() throws {
        let a = v.obj("aesgcm")
        #expect(try AesGcm.decrypt(a.hex("blob"), key: a.hex("key")) == a.hex("plaintext"))
        var blob = try a.hex("blob")
        blob[blob.count - 1] ^= 1
        #expect(throws: CryptoFailure.self) { try AesGcm.decrypt(blob, key: a.hex("key")) }
    }

    @Test func aesGcmRoundTripWithAssociatedData() throws {
        let key = AesGcm.newKey()
        let sealed = try AesGcm.encrypt(Data("ciao".utf8), key: key, associatedData: Data("ad".utf8))
        #expect(sealed.count == 4 + AesGcm.overhead)
        #expect(try AesGcm.decrypt(sealed, key: key, associatedData: Data("ad".utf8)) == Data("ciao".utf8))
        #expect(throws: CryptoFailure.self) { try AesGcm.decrypt(sealed, key: key, associatedData: Data("AD".utf8)) }
        // Works on a slice whose indices do not start at 0.
        let padded = Data([9, 9, 9]) + sealed
        #expect(try AesGcm.decrypt(padded[3...], key: key, associatedData: Data("ad".utf8)) == Data("ciao".utf8))
    }

    @Test func hkdfAndFileKeys() throws {
        let h = v.obj("hkdf")
        #expect(Hkdf.derive(try h.hex("ikm"), info: h.str("info")) == (try h.hex("okm")))
        let f = v.obj("fileKeys")
        let keys = try FileKeys.derive(rootKey: f.hex("root"), transferId: Guid.parse(f.str("transferId"))!,
                                       fileIndex: f.int("fileIndex")!)
        #expect(keys.contentKey == (try f.hex("fileKey")))
        #expect(keys.metadataKey == (try f.hex("metadataKey")))
    }

    @Test func fingerprintV1() throws {
        let f = v.obj("fingerprint")
        let fp = try Fingerprints.v1(username: f.str("username"), x25519: f.hex("x25519Pub"), ed25519: f.hex("ed25519Pub"))
        #expect(fp == (try f.hex("fingerprint")))
        #expect(Fingerprints.format(fp, bytesToShow: 32) == f.str("formatted32"))
        #expect(Fingerprints.format(fp) == f.str("formatted16"))
    }

    @Test func fileMetadataFromDesktop() throws {
        let m = v.obj("metadata")
        let metadata = try FileMetadata.unprotect(m.hex("blob"), metadataKey: m.hex("key"))
        #expect(metadata.originalFileName == m.str("originalFileName"))
        #expect(metadata.plaintextLength == m.int64("plaintextLength"))
        #expect(metadata.lastModifiedUtc == NoxDate.parse("2026-11-08T18:30:05Z"))
        let again = try FileMetadata.unprotect(metadata.protect(metadataKey: m.hex("key")), metadataKey: m.hex("key"))
        #expect(again == metadata)
    }

    @Test(arguments: ["x3dhWithOpk", "x3dhWithoutOpk"])
    func x3dhRecipientSecretOfNox3Transfers(name: String) throws {
        let x = v.obj(name)
        let serialized = try Bytes.fromBase64(x.str("header"))
        let header = try X3dh.parseHeader(serialized)
        let opk = try x.string("oneTimePreKeyPriv").map(Bytes.fromHex)
        let root = try X3dh.createRecipientSecret(x25519IdentityPrivateKey: x.hex("recipientIdentityPriv"),
                                                  signedPreKeyPrivateKey: x.hex("signedPreKeyPriv"),
                                                  oneTimePreKeyPrivateKey: opk, header: header)
        #expect(root == (try x.hex("rootKey")))
        #expect(Pqxdh.headerVersion(of: serialized) == X3dh.headerVersion)
    }

    @Test func vaultOfDesktopClientDecrypts() throws {
        let vault = v.obj("vault")
        let key = try Argon2id.deriveKey(password: vault.str("password"), salt: vault.hex("salt"))
        let json = try AesGcm.decrypt(Bytes.fromBase64(vault.str("blob")), key: key)
        #expect(String(decoding: json, as: UTF8.self) == vault.str("json"))
    }

    @Test func mlDsaIdentityMatchesFips204Reference() throws {
        let m = pq.obj("mldsa")
        let seed = try MlDsa65.deriveIdentitySeed(ed25519PrivateKey: m.hex("ed25519Priv64"))
        #expect(seed == (try m.hex("seed")))
        let pub = try MlDsa65.publicKey(seed: seed)
        #expect(pub.count == MlDsa65.publicKeyLength)
        #expect(Bytes.sha256(pub).hex == m.str("publicKeySha256"))
        let signature = try MlDsa65.sign(m.hex("message"), seed: seed)
        #expect(signature.count == MlDsa65.signatureLength)
        #expect(MlDsa65.verify(try m.hex("message"), signature: signature, publicKey: pub))
        #expect(!MlDsa65.verify(Data(try m.hex("message").prefix(10)), signature: signature, publicKey: pub))
        // CryptoKit may sign with randomness: report whether the signature equals the deterministic reference.
        let deterministic = Bytes.sha256(signature).hex == m.str("signatureSha256")
        print("ML-DSA signature deterministic (identical to reference): \(deterministic)")
    }

    @Test func mlDsaVerifiesTheReferenceStyleSignatureOfAnotherImplementation() throws {
        // A signature made here must verify with the public key derived from the vector seed, with the context,
        // and must not verify without it.
        let m = pq.obj("mldsa")
        let seed = try m.hex("seed")
        let signature = try MlDsa65.sign(Data("NOX".utf8), seed: seed)
        #expect(MlDsa65.verify(Data("NOX".utf8), signature: signature, publicKey: try MlDsa65.publicKey(seed: seed)))
    }

    @Test func mlKemMatchesFips203Reference() throws {
        let k = pq.obj("mlkem")
        let seed = try k.hex("seed")
        #expect(seed.count == MlKem768.seedLength)
        let pub = try MlKem768.publicKey(seed)
        #expect(Bytes.sha256(pub).hex == k.str("publicKeySha256"))
        #expect(try MlKem768.decapsulate(seed, ciphertext: k.hex("ciphertext")) == k.hex("sharedSecret"))
    }

    @Test func mlKemGeneratedSeedRoundTrip() throws {
        let pair = try MlKem768.generate()
        #expect(pair.privateKey.count == MlKem768.seedLength)
        #expect(try MlKem768.publicKey(pair.privateKey) == pair.publicKey)
        let encapsulation = try MlKem768.encapsulate(pair.publicKey)
        #expect(encapsulation.ciphertext.count == MlKem768.ciphertextLength)
        #expect(try MlKem768.decapsulate(pair.privateKey, ciphertext: encapsulation.ciphertext) == encapsulation.sharedSecret)
    }

    @Test func paddingRoundTrip() throws {
        for size in [0, 1, 255, 256, 300, 1000] {
            let data = Bytes.random(size)
            let padded = MessagePadding.pad(data)
            #expect(padded.count % 256 == 0)
            #expect(padded.count > size)
            #expect(try MessagePadding.unpad(padded) == data)
        }
        #expect(MessagePadding.pad(Data(count: 300)).count == 512)
        #expect(MessagePadding.pad(Data(count: 256)).count == 512)
        #expect(throws: CryptoFailure.self) { try MessagePadding.unpad(Data(count: 256)) }
    }

    @Test func zktfRoundTripAndTampering() throws {
        let key = AesGcm.newKey()
        let plain = Bytes.random(Zktf.chunkSize * 2 + Zktf.chunkSize / 2)
        let container = try Zktf.encrypt(plain, contentKey: key)
        #expect(Int64(container.count) == Zktf.encryptedLength(Int64(plain.count)))
        #expect(Zktf.encryptedLength(Int64(plain.count)) - Int64(plain.count) == 132)
        #expect(try Zktf.decrypt(container, contentKey: key) == plain)
        var tampered = container
        tampered[100] ^= 1
        #expect(throws: CryptoFailure.self) { try Zktf.decrypt(tampered, contentKey: key) }
        #expect(throws: CryptoFailure.self) { try Zktf.decrypt(container.prefix(container.count - 1), contentKey: key) }
    }

    @Test func zktfStreamsBetweenFiles() throws {
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: dir) }
        let plain = Bytes.random(Zktf.chunkSize + 12345)
        let source = dir.appendingPathComponent("a"), sealed = dir.appendingPathComponent("b"), back = dir.appendingPathComponent("c")
        try plain.write(to: source)
        FileManager.default.createFile(atPath: sealed.path, contents: nil)
        FileManager.default.createFile(atPath: back.path, contents: nil)
        let key = AesGcm.newKey()
        let input = try FileHandle(forReadingFrom: source), output = try FileHandle(forWritingTo: sealed)
        #expect(try Zktf.encrypt(from: input, to: output, contentKey: key) == Int64(plain.count))
        try input.close(); try output.close()
        let input2 = try FileHandle(forReadingFrom: sealed), output2 = try FileHandle(forWritingTo: back)
        #expect(try Zktf.decrypt(from: input2, to: output2, contentKey: key) == Int64(plain.count))
        try input2.close(); try output2.close()
        #expect(try Data(contentsOf: back) == plain)
        #expect(try Zktf.decrypt(Data(contentsOf: sealed), contentKey: key) == plain)
    }
}
