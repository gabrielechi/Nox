using Client.Core.Models;
using Client.Core.Services;
using Shared.DTO.X3DH;

namespace Client.Core.Interfaces
{
    public interface IPreKeyBootstrapService
    {
        /// <summary>Checks the prekeys on the server and refills them. True when the vault changed and must be saved.</summary>
        Task<bool> EnsurePreKeysAsync(
            ApiClient apiClient,
            UserKeyPayload vault,
            CancellationToken cancellationToken = default);

        void PrepareFreshRecoveryBundle(
            UserKeyPayload vault,
            bool preservePreviousDecryptionKeys);

        /// <summary>ML-KEM keys to send with <see cref="RecoverIdentityBundleRequest"/> after <see cref="PrepareFreshRecoveryBundle"/>.</summary>
        (KemPreKeyDto LastResort, List<KemPreKeyDto> OneTime) BuildKemRecoveryKeys(UserKeyPayload vault);
    }
}
