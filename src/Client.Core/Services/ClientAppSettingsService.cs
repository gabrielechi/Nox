using Client.Core.Models;
using System.IO;
using System.Text.Json;

namespace Client.Core.Services
{
    public class ClientAppSettingsService
    {
        private static readonly JsonSerializerOptions JsonOptions = new()
        {
            WriteIndented = true
        };

        private readonly string _settingsPath;

        public ClientAppSettingsService()
        {
            // Create: on Linux ~/.local/share may not exist yet on a new account, and without it .NET returns an
            // empty path (settings would end up in the current directory).
            string appDataPath = Environment.GetFolderPath(
                Environment.SpecialFolder.LocalApplicationData, Environment.SpecialFolderOption.Create);
            _settingsPath = Path.Combine(appDataPath, "NOX", "settings.json");
        }

        public ClientAppSettings Load()
        {
            if (!File.Exists(_settingsPath))
                return new ClientAppSettings();

            string json = File.ReadAllText(_settingsPath);

            return JsonSerializer.Deserialize<ClientAppSettings>(json)
                ?? new ClientAppSettings();
        }

        public void Save(ClientAppSettings settings)
        {
            string? directory = Path.GetDirectoryName(_settingsPath);

            if (!string.IsNullOrWhiteSpace(directory))
                Directory.CreateDirectory(directory);

            string json = JsonSerializer.Serialize(settings, JsonOptions);
            File.WriteAllText(_settingsPath, json);
        }

        public void ClearRememberedServer()
        {
            ClientAppSettings settings = Load();
            settings.RememberServer = false;
            settings.RememberedServerUrl = string.Empty;
            Save(settings);
        }
    }
}
