using Client.Windows.Services;
using System.Windows;
using System.Windows.Controls;

namespace Client.Windows
{
    /// <summary>
    /// One NOX per session, an icon in the notification area and a real exit only from its menu (or from the
    /// account menu, an update, the end of the Windows session): closing the window can keep NOX running so chat
    /// notifications keep arriving.
    /// </summary>
    public partial class App : Application
    {
        private SingleInstance? _singleInstance;

        internal static TrayIcon? Tray { get; private set; }

        /// <summary>True once the user (or Windows, or the installer) asked NOX to really exit.</summary>
        internal static bool IsExiting { get; private set; }

        protected override void OnStartup(StartupEventArgs e)
        {
            _singleInstance = SingleInstance.TryStart();
            if (_singleInstance is null)
            {
                // Another NOX is running: it has been asked to show its window.
                IsExiting = true;
                Shutdown();
                return;
            }

            ShutdownMode = ShutdownMode.OnExplicitShutdown;
            _singleInstance.ShowRequested += () => Dispatcher.BeginInvoke(() => (MainWindow as Client.Windows.MainWindow)?.ShowFromBackground());
            base.OnStartup(e);
            CreateTray();
        }

        private void CreateTray()
        {
            try
            {
                Tray = new TrayIcon("NOX");
            }
            catch (Exception)
            {
                Tray = null; // No notification area (e.g. a minimal shell): NOX works without it.
                return;
            }

            var open = new MenuItem();
            open.SetResourceReference(MenuItem.HeaderProperty, "NoxText.OpenNox");
            open.Click += (_, _) => (MainWindow as Client.Windows.MainWindow)?.ShowFromBackground();
            var exit = new MenuItem();
            exit.SetResourceReference(MenuItem.HeaderProperty, "NoxText.ExitNox");
            exit.Click += (_, _) => ExitApplication();
            var menu = new ContextMenu();
            menu.Items.Add(open);
            menu.Items.Add(new Separator { Style = (Style)FindResource("NoxMenuSeparator") });
            menu.Items.Add(exit);
            Tray.Menu = menu;
            Tray.OpenRequested += () => (MainWindow as Client.Windows.MainWindow)?.ShowFromBackground();
            Tray.BalloonClicked += tag => (MainWindow as Client.Windows.MainWindow)?.ShowFromBackground(tag as string);
        }

        /// <summary>Closes NOX for real (tray "Exit", update, end of session).</summary>
        internal static void ExitApplication()
        {
            IsExiting = true;
            Current.Shutdown();
        }

        protected override void OnSessionEnding(SessionEndingCancelEventArgs e)
        {
            // Sign-out, shutdown, or the installer closing NOX through the Restart Manager.
            IsExiting = true;
            base.OnSessionEnding(e);
            Shutdown();
        }

        protected override void OnExit(ExitEventArgs e)
        {
            Tray?.Dispose();
            Tray = null;
            _singleInstance?.Dispose();
            base.OnExit(e);
        }
    }
}
