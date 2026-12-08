import Foundation
import Testing
@testable import NoxCore

/// PQXDH between two local identities, as `PqxdhTest` on Android.
@Suite struct PqxdhTests {
    struct Party {
        let username: String
        let x25519: KeyPair
        let ed25519: KeyPair
        let mlDsaSeed: Data
        let mlDsaPublic: Data
        let spk: KeyPair
        let opk: KeyPair
        let kem: KeyPair

        init(_ username: String) throws {
            self.username = username
            x25519 = X25519.generate()
            ed25519 = Ed25519.generate()
            mlDsaSeed = try MlDsa65.deriveIdentitySeed(ed25519PrivateKey: ed25519.privateKey)
            mlDsaPublic = try MlDsa65.publicKey(seed: mlDsaSeed)
            spk = X25519.generate()
            opk = X25519.generate()
            kem = try MlKem768.generate()
        }

        func bundle(withOpk: Bool = true, hybrid: Bool = true, kind: KemPreKeyKind = .oneTime) throws -> PqxdhBundle {
            let spkMessage = try Pqxdh.signedPreKeyMessage(keyId: 17, publicKey: spk.publicKey)
            let kemMessage = try Pqxdh.kemPreKeyMessage(kind: kind, keyId: 1_000_042, publicKey: kem.publicKey)
            return PqxdhBundle(
                recipientUsername: username, x25519IdentityPublicKey: x25519.publicKey,
                ed25519IdentityPublicKey: ed25519.publicKey, signedPreKeyId: 17, signedPreKeyPublicKey: spk.publicKey,
                signedPreKeySignature: try Ed25519.sign(spkMessage, privateKey: ed25519.privateKey),
                oneTimePreKeyId: withOpk ? 203 : nil, oneTimePreKeyPublicKey: withOpk ? opk.publicKey : nil,
                kemPreKeyId: 1_000_042, kemPreKeyPublicKey: kem.publicKey,
                kemPreKeySignature: try Ed25519.sign(kemMessage, privateKey: ed25519.privateKey), kemPreKeyKind: kind,
                mlDsaIdentityPublicKey: hybrid ? mlDsaPublic : nil,
                signedPreKeyMlDsaSignature: hybrid ? try MlDsa65.sign(spkMessage, seed: mlDsaSeed) : nil,
                kemPreKeyMlDsaSignature: hybrid ? try MlDsa65.sign(kemMessage, seed: mlDsaSeed) : nil)
        }

        var sender: SenderIdentity {
            SenderIdentity(username: username, x25519PrivateKey: x25519.privateKey, x25519PublicKey: x25519.publicKey,
                           ed25519PublicKey: ed25519.publicKey, mlDsaPublicKey: mlDsaPublic)
        }

        func recipientKeys(for header: PqxdhHeader) -> RecipientKeys {
            RecipientKeys(username: username, x25519IdentityPrivateKey: x25519.privateKey,
                          x25519IdentityPublicKey: x25519.publicKey, ed25519IdentityPublicKey: ed25519.publicKey,
                          mlDsaIdentityPublicKey: mlDsaPublic, signedPreKeyPrivateKey: spk.privateKey,
                          oneTimePreKeyPrivateKey: header.recipientOneTimePreKeyId == nil ? nil : opk.privateKey,
                          kemPreKeyPrivateKey: kem.privateKey)
        }
    }

    @Test(arguments: [true, false])
    func sealAndOpen(withOpk: Bool) throws {
        let alice = try Party("alice"), bob = try Party("bob")
        let text = Data("Ciao 🌙".utf8)
        let sealed = try Pqxdh.seal(sender: alice.sender, bundle: bob.bundle(withOpk: withOpk),
                                    plaintext: MessagePadding.pad(text))
        #expect(sealed.header.version == 3)
        let header = try Pqxdh.parseHeader(sealed.serializedHeader)
        let opened = try Pqxdh.open(keys: bob.recipientKeys(for: header), header: header,
                                    serializedHeader: sealed.serializedHeader, ciphertext: sealed.ciphertext)
        #expect(try MessagePadding.unpad(opened) == text)
    }

    @Test func headerJsonShape() throws {
        let alice = try Party("alice"), bob = try Party("bob")
        let sealed = try Pqxdh.seal(sender: alice.sender, bundle: bob.bundle(withOpk: false), plaintext: Data([1]))
        let text = String(decoding: sealed.serializedHeader, as: UTF8.self)
        #expect(text.hasPrefix(#"{"version":3,"messageId":""#))
        #expect(text.contains(#""recipientOneTimePreKeyId":null,"recipientKemPreKeyId":1000042,"recipientKemPreKeyKind":1,"#))
        #expect(!text.contains("\\/"))
        let id = try #require(Guid.parse(String(text.split(separator: "\"")[5])))
        #expect(text.contains(Guid.d(id)))
    }

    @Test func reserializedHeaderIsRejected() throws {
        let alice = try Party("alice"), bob = try Party("bob")
        let sealed = try Pqxdh.seal(sender: alice.sender, bundle: bob.bundle(), plaintext: Data([1]))
        // Same values, different bytes (spacing): the associated data changes and decryption fails.
        let spaced = Data(String(decoding: sealed.serializedHeader, as: UTF8.self)
            .replacingOccurrences(of: ",", with: ", ").utf8)
        let header = try Pqxdh.parseHeader(spaced)
        #expect(throws: CryptoFailure.self) {
            try Pqxdh.open(keys: bob.recipientKeys(for: header), header: header, serializedHeader: spaced,
                           ciphertext: sealed.ciphertext)
        }
    }

    @Test func tamperedBundleSignaturesAreRejected() throws {
        let bob = try Party("bob"), alice = try Party("alice")
        var bundle = try bob.bundle()
        bundle.signedPreKeySignature[0] ^= 1
        #expect(throws: CryptoFailure.self) { try Pqxdh.verifyBundle(bundle) }
        bundle = try bob.bundle()
        bundle.kemPreKeyMlDsaSignature![5] ^= 1
        #expect(throws: CryptoFailure.self) { try Pqxdh.verifyBundle(bundle) }
        bundle = try bob.bundle()
        bundle.kemPreKeyKind = .lastResort // signed as one-time
        #expect(throws: CryptoFailure.self) { try Pqxdh.seal(sender: alice.sender, bundle: bundle, plaintext: Data([1])) }
    }

    @Test func version2HeadersOfNox4StillOpen() throws {
        let alice = try Party("alice"), bob = try Party("bob")
        let sealed = try Pqxdh.seal(sender: alice.sender, bundle: bob.bundle(hybrid: false), plaintext: Data([7]))
        #expect(sealed.header.version == 2)
        #expect(sealed.header.senderMlDsaIdentityPublicKey == nil)
        let header = try Pqxdh.parseHeader(sealed.serializedHeader)
        #expect(try Pqxdh.open(keys: bob.recipientKeys(for: header), header: header,
                               serializedHeader: sealed.serializedHeader, ciphertext: sealed.ciphertext) == Data([7]))
    }
}
