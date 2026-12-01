namespace Client.Core.Models
{
    public class ClientAppSettings
    {
        public string Language { get; set; } = "it";
        public bool RememberServer { get; set; }
        public string RememberedServerUrl { get; set; } = string.Empty;
        public bool UseDefaultDownloadDirectory { get; set; }
        public string DefaultDownloadDirectory { get; set; } = string.Empty;
        // Release version for which the user chose "don't show again" (same key as the Windows client).
        public string DismissedUpdateVersion { get; set; } = string.Empty;

        // Chat (NOX 4.0). Missing in an older settings.json: the defaults below apply.
        public bool ShowNotifications { get; set; } = true;
        public bool ShowMessagePreview { get; set; }
        public bool NotificationSound { get; set; } = true;
        public bool KeepRunningInBackground { get; set; } = true;
        /// <summary>The "NOX is still running" notice is shown only the first time the window is closed.</summary>
        public bool BackgroundNoticeShown { get; set; }
    }
}
