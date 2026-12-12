using System;
using System.IO;
using System.IO.Pipes;
using System.Threading;
using System.Windows;

namespace InteksEditor
{
    /// <summary>
    /// Nur eine Instanz: Doppelklick auf weitere Dateien schickt die Pfade per Named Pipe an das laufende Fenster
    /// (öffnet sie dort als Tabs) statt ein zweites Fenster zu starten.
    /// </summary>
    public partial class App : Application
    {
        private const string MutexName = "InteksEditor.SingleInstance";
        private const string PipeName = "InteksEditor.Open";
        private Mutex mutex;

        protected override void OnStartup(StartupEventArgs e)
        {
            base.OnStartup(e);
            mutex = new Mutex(true, MutexName, out bool first);
            if (!first)
            {
                try
                {
                    using var client = new NamedPipeClientStream(".", PipeName, PipeDirection.Out);
                    client.Connect(2000);
                    using var w = new StreamWriter(client);
                    w.WriteLine(e.Args.Length == 0 ? "" : string.Join("\n", e.Args));
                    w.Flush();
                }
                catch { }
                Shutdown();
                return;
            }
            var win = new MainWindow();
            MainWindow = win;
            win.Show();
            win.OpenFiles(e.Args);
            new Thread(() => PipeLoop(win)) { IsBackground = true }.Start();
        }

        private void PipeLoop(MainWindow win)
        {
            while (true)
            {
                try
                {
                    using var server = new NamedPipeServerStream(PipeName, PipeDirection.In);
                    server.WaitForConnection();
                    using var r = new StreamReader(server);
                    string all = r.ReadToEnd();
                    string[] files = all.Split(new[] { '\n', '\r' }, StringSplitOptions.RemoveEmptyEntries);
                    Dispatcher.BeginInvoke(new Action(() =>
                    {
                        win.OpenFiles(files);
                        win.BringToFront();
                    }));
                }
                catch
                {
                    Thread.Sleep(500);
                }
            }
        }

        protected override void OnExit(ExitEventArgs e)
        {
            try { mutex?.ReleaseMutex(); } catch { }
            Updater.RunPending();
            base.OnExit(e);
        }
    }
}
