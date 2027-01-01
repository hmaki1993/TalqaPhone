using System;
using System.Diagnostics;
using System.Drawing;
using System.IO;
using System.Net;
using System.Net.Sockets;
using System.Reflection;
using System.Runtime.InteropServices;
using System.Text;
using System.Threading;
using System.Threading.Tasks;
using System.Web.Script.Serialization;
using System.Windows.Forms;
using Microsoft.Web.WebView2.Core;
using Microsoft.Web.WebView2.WinForms;

class TalqaViewerForm : Form
{
    private const int DWMWA_USE_IMMERSIVE_DARK_MODE = 20;
    private const int DWMWA_CAPTION_COLOR = 35;
    private const int DWMWA_TEXT_COLOR = 36;
    private const int WH_KEYBOARD_LL = 13;
    private const int WM_KEYDOWN = 0x0100;
    private const int WM_KEYUP = 0x0101;
    private const int WM_SYSKEYDOWN = 0x0104;
    private const int WM_SYSKEYUP = 0x0105;

    private delegate IntPtr LowLevelKeyboardProc(int nCode, IntPtr wParam, IntPtr lParam);

    [StructLayout(LayoutKind.Sequential)]
    private struct KBDLLHOOKSTRUCT
    {
        public uint vkCode;
        public uint scanCode;
        public uint flags;
        public uint time;
        public IntPtr dwExtraInfo;
    }

    [DllImport("dwmapi.dll")]
    private static extern int DwmSetWindowAttribute(IntPtr hwnd, int attr, ref int attrValue, int attrSize);

    [DllImport("user32.dll", SetLastError = true)]
    private static extern IntPtr SetWindowsHookEx(int idHook, LowLevelKeyboardProc lpfn, IntPtr hMod, uint dwThreadId);

    [DllImport("user32.dll", SetLastError = true)]
    private static extern bool UnhookWindowsHookEx(IntPtr hhk);

    [DllImport("user32.dll")]
    private static extern IntPtr CallNextHookEx(IntPtr hhk, int nCode, IntPtr wParam, IntPtr lParam);

    [DllImport("kernel32.dll", CharSet = CharSet.Auto)]
    private static extern IntPtr GetModuleHandle(string lpModuleName);

    [DllImport("user32.dll")]
    private static extern IntPtr GetForegroundWindow();

    [DllImport("user32.dll")]
    private static extern short GetAsyncKeyState(int vKey);

    private readonly string viewerUrl;
    private WebView2 webView;
    private bool isFullScreen = false;
    private FormBorderStyle prevBorderStyle = FormBorderStyle.Sizable;
    private FormWindowState prevWindowState = FormWindowState.Normal;
    private Rectangle prevBounds = Rectangle.Empty;

    private volatile bool sessionActive = false;
    private IntPtr kbHookId = IntPtr.Zero;
    private LowLevelKeyboardProc kbHookProc;
    private readonly JavaScriptSerializer jsonSer = new JavaScriptSerializer();

    public TalqaViewerForm(string url, Icon appIcon)
    {
        viewerUrl = url;
        Text = "TalqaPhone Viewer";
        if (appIcon != null) Icon = appIcon;
        BackColor = Color.FromArgb(12, 13, 17);
        StartPosition = FormStartPosition.CenterScreen;
        Width = 1220;
        Height = 760;
        MinimumSize = new Size(820, 520);

        webView = new WebView2();
        webView.Dock = DockStyle.Fill;
        webView.DefaultBackgroundColor = Color.FromArgb(12, 13, 17);
        Controls.Add(webView);

        Load += async (s, e) =>
        {
            ApplyDarkTitleBar();
            InstallKeyboardHook();
            await InitWebViewAsync();
        };
        FormClosing += (s, e) =>
        {
            UninstallKeyboardHook();
        };
    }

    private void ApplyDarkTitleBar()
    {
        try
        {
            int dark = 1;
            DwmSetWindowAttribute(Handle, DWMWA_USE_IMMERSIVE_DARK_MODE, ref dark, sizeof(int));
            int cap = 0x00110D0C; // #0c0d11 in BGR
            DwmSetWindowAttribute(Handle, DWMWA_CAPTION_COLOR, ref cap, sizeof(int));
            int txt = 0x00F7F5F4;
            DwmSetWindowAttribute(Handle, DWMWA_TEXT_COLOR, ref txt, sizeof(int));
        }
        catch { }
    }

    private async Task InitWebViewAsync()
    {
        try
        {
            string userData = Path.Combine(
                Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData),
                "TalqaViewer", "WebView2");
            Directory.CreateDirectory(userData);
            var opts = new CoreWebView2EnvironmentOptions(
                "--disable-frame-rate-limit --disable-gpu-vsync --enable-zero-copy --autoplay-policy=no-user-gesture-required");
            var env = await CoreWebView2Environment.CreateAsync(null, userData, opts);
            await webView.EnsureCoreWebView2Async(env);

            var s = webView.CoreWebView2.Settings;
            s.AreDefaultContextMenusEnabled = false;
            s.AreDevToolsEnabled = false;
            s.IsStatusBarEnabled = false;
            s.IsZoomControlEnabled = false;
            s.AreBrowserAcceleratorKeysEnabled = false;

            webView.CoreWebView2.WebMessageReceived += OnWebMessageReceived;
            webView.CoreWebView2.Navigate(viewerUrl);
        }
        catch (Exception ex)
        {
            MessageBox.Show(
                "WebView2 Runtime is required to run TalqaPhone Viewer.\n\n" + ex.Message,
                "TalqaPhone Viewer",
                MessageBoxButtons.OK,
                MessageBoxIcon.Error);
        }
    }

    private void OnWebMessageReceived(object sender, CoreWebView2WebMessageReceivedEventArgs e)
    {
        try
        {
            string raw = e.TryGetWebMessageAsString();
            if (string.IsNullOrEmpty(raw)) return;
            var obj = jsonSer.DeserializeObject(raw) as System.Collections.Generic.Dictionary<string, object>;
            if (obj == null || !obj.ContainsKey("cmd")) return;
            string cmd = Convert.ToString(obj["cmd"]);

            if (cmd == "session")
            {
                bool active = obj.ContainsKey("active") && Convert.ToBoolean(obj["active"]);
                sessionActive = active;
                string pcName = obj.ContainsKey("pcName") ? Convert.ToString(obj["pcName"]) : "";
                BeginInvoke((Action)(() =>
                {
                    Text = active && !string.IsNullOrEmpty(pcName)
                        ? ("TalqaPhone — " + pcName)
                        : "TalqaPhone Viewer";
                }));
            }
            else if (cmd == "fullscreen")
            {
                BeginInvoke((Action)ToggleFullScreen);
            }
            else if (cmd == "probe_lan")
            {
                string lanUrl = obj.ContainsKey("lanUrl") ? Convert.ToString(obj["lanUrl"]) : "";
                if (!string.IsNullOrEmpty(lanUrl))
                {
                    Task.Run(() => ProbeLanAndNotify(lanUrl));
                }
            }
        }
        catch { }
    }

    private void ProbeLanAndNotify(string lanUrl)
    {
        try
        {
            Uri u = new Uri(lanUrl);
            using (var tcp = new TcpClient())
            {
                var ar = tcp.BeginConnect(u.Host, u.Port, null, null);
                bool ok = ar.AsyncWaitHandle.WaitOne(220);
                if (ok && tcp.Connected)
                {
                    tcp.EndConnect(ar);
                    string js = "window.__talqaSwitchLan && window.__talqaSwitchLan(" + jsonSer.Serialize(lanUrl) + ");";
                    BeginInvoke((Action)(() =>
                    {
                        try
                        {
                            if (webView != null && webView.CoreWebView2 != null)
                                webView.CoreWebView2.ExecuteScriptAsync(js);
                        }
                        catch { }
                    }));
                }
            }
        }
        catch { }
    }

    private void ToggleFullScreen()
    {
        if (!isFullScreen)
        {
            prevBorderStyle = FormBorderStyle;
            prevWindowState = WindowState;
            prevBounds = Bounds;
            FormBorderStyle = FormBorderStyle.None;
            WindowState = FormWindowState.Normal;
            Bounds = Screen.FromControl(this).Bounds;
            TopMost = false;
            isFullScreen = true;
        }
        else
        {
            FormBorderStyle = prevBorderStyle;
            Bounds = prevBounds;
            WindowState = prevWindowState;
            isFullScreen = false;
        }
    }

    private void InstallKeyboardHook()
    {
        if (kbHookId != IntPtr.Zero) return;
        kbHookProc = KeyboardHookCallback;
        using (var curProc = Process.GetCurrentProcess())
        using (var curMod = curProc.MainModule)
        {
            kbHookId = SetWindowsHookEx(WH_KEYBOARD_LL, kbHookProc, GetModuleHandle(curMod.ModuleName), 0);
        }
    }

    private void UninstallKeyboardHook()
    {
        if (kbHookId != IntPtr.Zero)
        {
            UnhookWindowsHookEx(kbHookId);
            kbHookId = IntPtr.Zero;
        }
    }

    private bool IsOurWindowFocused()
    {
        if (IsDisposed || !Visible) return false;
        IntPtr fg = GetForegroundWindow();
        if (fg == Handle) return true;
        try
        {
            if (webView != null && fg == webView.Handle) return true;
        }
        catch { }
        return ContainsFocus;
    }

    private void ForwardNativeKey(string type, string key)
    {
        string js = "window.__talqaNativeKey && window.__talqaNativeKey('" + type + "','" + key + "');";
        BeginInvoke((Action)(() =>
        {
            try
            {
                if (webView != null && webView.CoreWebView2 != null)
                    webView.CoreWebView2.ExecuteScriptAsync(js);
            }
            catch { }
        }));
    }

    private IntPtr KeyboardHookCallback(int nCode, IntPtr wParam, IntPtr lParam)
    {
        if (nCode >= 0 && sessionActive && IsOurWindowFocused())
        {
            int msg = wParam.ToInt32();
            bool isDown = (msg == WM_KEYDOWN || msg == WM_SYSKEYDOWN);
            bool isUp = (msg == WM_KEYUP || msg == WM_SYSKEYUP);
            if (isDown || isUp)
            {
                KBDLLHOOKSTRUCT kb = (KBDLLHOOKSTRUCT)Marshal.PtrToStructure(lParam, typeof(KBDLLHOOKSTRUCT));
                uint vk = kb.vkCode;
                bool altHeld = (GetAsyncKeyState(0x12) & 0x8000) != 0;

                // F11 toggles local fullscreen
                if (vk == 0x7A && isDown)
                {
                    BeginInvoke((Action)ToggleFullScreen);
                    return (IntPtr)1;
                }

                // Intercept Windows-reserved keys (Left/Right Win, Alt+Tab, Alt+Esc, Alt+F4) so they go 100% to the remote PC!
                if (vk == 0x5B || vk == 0x5C)
                {
                    ForwardNativeKey(isDown ? "key_down" : "key_up", "win");
                    return (IntPtr)1;
                }
                if (altHeld && (vk == 0x09 || vk == 0x1B || vk == 0x73))
                {
                    ForwardNativeKey(isDown ? "key_down" : "key_up", "vk:" + vk);
                    return (IntPtr)1;
                }
            }
        }
        return CallNextHookEx(kbHookId, nCode, wParam, lParam);
    }
}

class LocalViewerServer
{
    private readonly HttpListener listener = new HttpListener();
    private readonly byte[] htmlBytes;
    private readonly byte[] qrJsBytes;
    public int Port { get; private set; }

    public LocalViewerServer(byte[] html, byte[] qrJs)
    {
        htmlBytes = html;
        qrJsBytes = qrJs;
        Port = FindFreePort();
        listener.Prefixes.Add("http://127.0.0.1:" + Port + "/");
        listener.Start();
        Thread t = new Thread(ServeLoop) { IsBackground = true };
        t.Start();
    }

    private static int FindFreePort()
    {
        var l = new TcpListener(IPAddress.Loopback, 0);
        l.Start();
        int p = ((IPEndPoint)l.LocalEndpoint).Port;
        l.Stop();
        return p;
    }

    private void ServeLoop()
    {
        while (listener.IsListening)
        {
            try
            {
                var ctx = listener.GetContext();
                string path = (ctx.Request.Url != null ? ctx.Request.Url.AbsolutePath : "/") ?? "/";
                byte[] body;
                string ct;
                if (path == "/qrcode.min.js")
                {
                    body = qrJsBytes;
                    ct = "application/javascript; charset=utf-8";
                }
                else
                {
                    body = htmlBytes;
                    ct = "text/html; charset=utf-8";
                }
                ctx.Response.ContentType = ct;
                ctx.Response.Headers["Cache-Control"] = "no-store";
                ctx.Response.ContentLength64 = body.Length;
                ctx.Response.OutputStream.Write(body, 0, body.Length);
                ctx.Response.OutputStream.Close();
            }
            catch { }
        }
    }

    public void Stop()
    {
        try { listener.Stop(); listener.Close(); } catch { }
    }
}

static class Program
{
    [DllImport("user32.dll")]
    private static extern bool SetProcessDPIAware();

    private static byte[] LoadResourceBytes(string resName, string fallbackFile)
    {
        try
        {
            var asm = Assembly.GetExecutingAssembly();
            using (var s = asm.GetManifestResourceStream(resName))
            {
                if (s != null)
                {
                    using (var ms = new MemoryStream())
                    {
                        s.CopyTo(ms);
                        return ms.ToArray();
                    }
                }
            }
        }
        catch { }
        if (File.Exists(fallbackFile)) return File.ReadAllBytes(fallbackFile);
        return Encoding.UTF8.GetBytes("<h1>Missing viewer resource</h1>");
    }

    [STAThread]
    static void Main()
    {
        try { SetProcessDPIAware(); } catch { }
        Application.EnableVisualStyles();
        Application.SetCompatibleTextRenderingDefault(false);

        string baseDir = AppDomain.CurrentDomain.BaseDirectory;
        byte[] html = LoadResourceBytes("remote.html", Path.Combine(baseDir, "remote.html"));
        byte[] qrJs = LoadResourceBytes("qrcode.min.js", Path.Combine(baseDir, "qrcode.min.js"));

        Icon appIcon = null;
        try { appIcon = Icon.ExtractAssociatedIcon(Application.ExecutablePath); } catch { }

        var srv = new LocalViewerServer(html, qrJs);
        try
        {
            string url = "http://127.0.0.1:" + srv.Port + "/";
            Application.Run(new TalqaViewerForm(url, appIcon));
        }
        finally
        {
            srv.Stop();
        }
    }
}
