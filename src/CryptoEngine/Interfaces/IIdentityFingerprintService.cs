using System;
using System.Collections.Generic;
using System.Text;

namespace CryptoEngine.Interfaces
{
    public interface IIdentityFingerprintService
    {
        byte[] ComputeFingerprint(
            string username,
            byte[] x25519IdentityPublicKey,
            byte[] ed25519IdentityPublicKey);

        /// <summary>
        /// Fingerprint of NOX 5.0: SHA-256 of "NOX-FINGERPRINT-V2" ‖ username length ‖ username ‖ X25519 ‖ Ed25519 ‖
        /// ML-DSA-65 public key. Comparing it authenticates the post-quantum signature key too.
        /// </summary>
        byte[] ComputeFingerprintV2(
            string username,
            byte[] x25519IdentityPublicKey,
            byte[] ed25519IdentityPublicKey,
            byte[] mlDsaIdentityPublicKey);

        string FormatFingerprint(byte[] fingerprint, int bytesToShow = 16);
    }
}
