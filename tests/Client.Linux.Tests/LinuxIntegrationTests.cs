using System.Xml.Linq;
using Client.Linux.Platform;
using Client.MacOS.Platform;

namespace Client.Linux.Tests;

/// <summary>The parts of the Linux client that do not need a desktop session.</summary>
public sealed class LinuxIntegrationTests
{
    private static readonly string RepositoryRoot = FindRepositoryRoot();

    private static string FindRepositoryRoot()
    {
        for (var folder = new DirectoryInfo(AppContext.BaseDirectory); folder is not null; folder = folder.Parent)
            if (File.Exists(Path.Combine(folder.FullName, "Nox.slnx")))
                return folder.FullName;
        throw new DirectoryNotFoundException("Nox.slnx not found above " + AppContext.BaseDirectory);
    }

    private static HashSet<string> ResourceKeys(string file) =>
        XDocument.Load(Path.Combine(RepositoryRoot, "src", "Client.Core", "Localization", file))
            .Root!.Elements("data").Select(data => (string)data.Attribute("name")!).ToHashSet(StringComparer.Ordinal);

    [Theory]
    [InlineData("Strings.resx")]
    [InlineData("Strings.en.resx")]
    public void Every_text_alias_names_strings_that_exist_in_both_languages(string file)
    {
        HashSet<string> keys = ResourceKeys(file);
        Assert.NotEmpty(DesktopIntegration.TextAliases());
        foreach (var (key, source) in DesktopIntegration.TextAliases())
        {
            Assert.Contains(key, keys);
            Assert.Contains(source, keys);
        }
    }

    [Fact]
    public void Notification_body_cannot_carry_markup()
    {
        Assert.Equal("&lt;b&gt;hi&lt;/b&gt; &amp;amp; &lt;3", FreedesktopBus.EscapeMarkup("<b>hi</b> &amp; <3"));
        Assert.Equal("plain text", FreedesktopBus.EscapeMarkup("plain text"));
    }

    [Fact]
    public void Update_assets_match_what_the_packaging_and_the_install_script_produce()
    {
        string packaging = File.ReadAllText(Path.Combine(RepositoryRoot, "src", "Client.Linux", "packaging", "build-packages.sh"));
        string installer = Path.Combine(RepositoryRoot, DesktopIntegration.UpdateInstallerName);
        Assert.True(File.Exists(installer), installer);
        Assert.Contains(DesktopIntegration.UpdatePackageName, packaging);
        Assert.Contains(DesktopIntegration.UpdateInstallerName, packaging);
        Assert.Contains($"ASSET=\"{DesktopIntegration.UpdatePackageName}\"", File.ReadAllText(installer));
        Assert.Contains($"MARKER=\"{DesktopIntegration.InstallMarker}\"", File.ReadAllText(installer));
    }

    [Fact]
    public void Only_a_folder_installed_by_the_script_updates_itself()
    {
        if (!OperatingSystem.IsLinux()) return;
        string marker = Path.Combine(AppContext.BaseDirectory, DesktopIntegration.InstallMarker);
        Assert.False(File.Exists(marker));
        Assert.Null(DesktopIntegration.CurrentInstallation());

        File.WriteAllText(marker, "installed-by=test\n");
        string? appImage = Environment.GetEnvironmentVariable("APPIMAGE");
        try
        {
            Assert.Equal(AppContext.BaseDirectory.TrimEnd('/'), DesktopIntegration.CurrentInstallation());
            Environment.SetEnvironmentVariable("APPIMAGE", "/tmp/NOX-Linux-x64.AppImage");
            Assert.Null(DesktopIntegration.CurrentInstallation());
        }
        finally
        {
            Environment.SetEnvironmentVariable("APPIMAGE", appImage);
            File.Delete(marker);
        }
    }

    [Fact]
    public async Task A_second_start_asks_the_first_one_to_show_its_window()
    {
        if (!OperatingSystem.IsLinux()) return;
        string runtime = Directory.CreateTempSubdirectory("nox-runtime-").FullName;
        string? previous = Environment.GetEnvironmentVariable("XDG_RUNTIME_DIR");
        Environment.SetEnvironmentVariable("XDG_RUNTIME_DIR", runtime);
        try
        {
            using SingleInstance? first = SingleInstance.Acquire();
            Assert.NotNull(first);
            var shown = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
            first.ShowRequested += () => shown.TrySetResult();

            Assert.Null(SingleInstance.Acquire());
            await shown.Task.WaitAsync(TimeSpan.FromSeconds(5));

            var folder = new DirectoryInfo(Path.Combine(runtime, "nox"));
            Assert.Equal(UnixFileMode.UserRead | UnixFileMode.UserWrite | UnixFileMode.UserExecute, folder.UnixFileMode);
        }
        finally
        {
            Environment.SetEnvironmentVariable("XDG_RUNTIME_DIR", previous);
            Directory.Delete(runtime, recursive: true);
        }

        // Once the first NOX has exited, the next start is the first again.
        Environment.SetEnvironmentVariable("XDG_RUNTIME_DIR", Directory.CreateTempSubdirectory("nox-runtime-").FullName);
        try
        {
            using SingleInstance? again = SingleInstance.Acquire();
            Assert.NotNull(again);
        }
        finally
        {
            Directory.Delete(Environment.GetEnvironmentVariable("XDG_RUNTIME_DIR")!, recursive: true);
            Environment.SetEnvironmentVariable("XDG_RUNTIME_DIR", previous);
        }
    }
}
