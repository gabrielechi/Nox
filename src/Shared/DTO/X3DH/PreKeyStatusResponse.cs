using System;
using System.Collections.Generic;
using System.Text;

namespace Shared.DTO.X3DH
{
    public class PreKeyStatusResponse
    {
        public bool HasSignedPreKey { get; set; }
        public int? SignedPreKeyId { get; set; }
        public DateTime? SignedPreKeyCreatedAtUtc { get; set; }
        public DateTime? SignedPreKeyExpiresAtUtc { get; set; }
        public int AvailableOneTimePreKeys { get; set; }
        public List<OneTimePreKeyDto> AvailableOneTimePreKeyDetails { get; set; } = [];

        // ML-KEM prekeys of the chat (NOX 4.0). Null when the server does not support them.
        public int? AvailableKemOneTimePreKeys { get; set; }
        public List<int>? AvailableKemOneTimePreKeyIds { get; set; }
        public bool? HasLastResortKemPreKey { get; set; }
        public int? LastResortKemPreKeyId { get; set; }
    }
}
