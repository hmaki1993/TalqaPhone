using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.Drawing;
using System.Drawing.Drawing2D;
using System.IO;
using System.Net;
using System.Net.Sockets;
using System.Runtime.InteropServices;
using System.Text;
using System.Threading;
using System.Threading.Tasks;
using System.Web.Script.Serialization;
using System.Windows.Forms;
using Microsoft.Win32;
using Microsoft.Web.WebView2.Core;
using Microsoft.Web.WebView2.WinForms;

class TalqaMainWindow : Form
{
    private const int DWMWA_USE_IMMERSIVE_DARK_MODE = 20;
    private const int DWMWA_CAPTION_COLOR = 35;
    private const int DWMWA_TEXT_COLOR = 36;

    [DllImport("dwmapi.dll")]
    private static extern int DwmSetWindowAttribute(IntPtr hwnd, int attr, ref int attrValue, int attrSize);

    [DllImport("user32.dll")]
    private static extern bool SetForegroundWindow(IntPtr hWnd);

    [DllImport("user32.dll")]
    private static extern IntPtr GetForegroundWindow();

    [DllImport("user32.dll")]
    private static extern bool ShowWindow(IntPtr hWnd, int nCmdShow);

    [DllImport("user32.dll")]
    private static extern bool ReleaseCapture();

    [DllImport("user32.dll")]
    private static extern void keybd_event(byte bVk, byte bScan, uint dwFlags, UIntPtr dwExtraInfo);

    [DllImport("user32.dll")]
    private static extern short GetAsyncKeyState(int vKey);

    private readonly string url;
    private readonly string baseDir;
    private readonly Action ensureServerAction;
    private WebView2 webView;
    private bool initStarted = false;
    private bool initialized = false;
    private volatile bool isNativeDragging = false;
    private volatile bool previewOpen = false;
    private volatile bool isRecovering = false;
    private int navRecoveryCount = 0;
    private string pendingNotifKey = null;
    private bool isFullScreen = false;
    private FormBorderStyle prevBorderStyle = FormBorderStyle.Sizable;
    private FormWindowState prevWindowState = FormWindowState.Normal;
    private Rectangle prevBounds = Rectangle.Empty;
    public bool AllowRealClose = false;

    private const string SplashHtml =
        "<!doctype html><html><head><meta charset='utf-8'><style>" +
        "html,body{margin:0;height:100%;background:#0c0d10;color:#e4e4e7;font-family:-apple-system,Segoe UI,sans-serif;" +
        "display:flex;align-items:center;justify-content:center;overflow:hidden;user-select:none;}" +
        ".box{display:flex;flex-direction:column;align-items:center;gap:16px;}" +
        ".logo{width:54px;height:54px;border-radius:16px;background:#16181e;border:1px solid rgba(255,255,255,0.08);" +
        "display:flex;align-items:center;justify-content:center;box-shadow:0 12px 32px rgba(0,0,0,0.45);}" +
        ".spin{width:20px;height:20px;border-radius:50%;border:2px solid rgba(255,255,255,0.14);border-top-color:#fff;" +
        "animation:sp .75s linear infinite;}" +
        ".txt{font-size:13px;font-weight:600;color:#a1a1aa;letter-spacing:-0.01em;}" +
        "@keyframes sp{to{transform:rotate(360deg);}}" +
        "</style></head><body><div class='box'>" +
        "<div class='logo'><svg width='26' height='26' viewBox='0 0 24 24' fill='none' stroke='#ffffff' stroke-width='2.2' stroke-linecap='round' stroke-linejoin='round'><polygon points='13 2 3 14 12 14 11 22 21 10 12 10 13 2'/></svg></div>" +
        "<div class='spin'></div>" +
        "<div class='txt'>TalqaPhone</div>" +
        "</div></body></html>";

    public TalqaMainWindow(string url, string baseDir, Icon appIcon, Action ensureServerAction)
    {
        this.url = url;
        this.baseDir = baseDir;
        this.ensureServerAction = ensureServerAction;

        Text = "TalqaPhone";
        Icon = appIcon;
        BackColor = Color.FromArgb(12, 13, 16);
        StartPosition = FormStartPosition.CenterScreen;
        Width = 1180;
        Height = 760;
        MinimumSize = new Size(860, 560);

        webView = new WebView2();
        webView.Dock = DockStyle.Fill;
        webView.DefaultBackgroundColor = Color.FromArgb(12, 13, 16);
        Controls.Add(webView);

        Load += async (s, e) => await InitWebViewAsync();
        FormClosing += (s, e) =>
        {
            if (!AllowRealClose && e.CloseReason == CloseReason.UserClosing)
            {
                e.Cancel = true;
                if (previewOpen)
                {
                    previewOpen = false;
                    try
                    {
                        if (webView != null && webView.CoreWebView2 != null)
                            webView.CoreWebView2.PostWebMessageAsString("CLOSE_PREVIEW");
                    }
                    catch { }
                    return;
                }
                Hide();
            }
        };
    }

    public void Prewarm()
    {
        if (!IsHandleCreated) CreateHandle();
        var _ = InitWebViewAsync();
    }

    protected override void OnHandleCreated(EventArgs e)
    {
        base.OnHandleCreated(e);
        ApplyTitleBarTheme(true);
    }

    public void ApplyTitleBarTheme(bool dark)
    {
        try
        {
            int useDark = dark ? 1 : 0;
            DwmSetWindowAttribute(Handle, DWMWA_USE_IMMERSIVE_DARK_MODE, ref useDark, sizeof(int));
            int captionColor = dark ? 0x00100D0C : 0x00F1ECE9;
            DwmSetWindowAttribute(Handle, DWMWA_CAPTION_COLOR, ref captionColor, sizeof(int));
            DwmSetWindowAttribute(Handle, DWMWA_TEXT_COLOR, ref captionColor, sizeof(int));
            BackColor = dark ? Color.FromArgb(12, 13, 16) : Color.FromArgb(233, 236, 241);
            if (webView != null) webView.DefaultBackgroundColor = BackColor;
        }
        catch { }
    }

    private async Task InitWebViewAsync()
    {
        if (initStarted || initialized || IsDisposed) return;
        initStarted = true;
        try
        {
            string userData = Path.Combine(
                Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData),
                "TalqaPhoneWebView2"
            );
            var env = await CoreWebView2Environment.CreateAsync(null, userData);
            if (IsDisposed) return;
            await webView.EnsureCoreWebView2Async(env);
            if (IsDisposed || webView.CoreWebView2 == null) return;
            initialized = true;

            var s = webView.CoreWebView2.Settings;
            s.AreDefaultContextMenusEnabled = false;
            s.IsStatusBarEnabled = false;
            s.IsZoomControlEnabled = false;
            s.AreBrowserAcceleratorKeysEnabled = true;
            s.IsBuiltInErrorPageEnabled = false;

            webView.CoreWebView2.NavigationCompleted += (sender, args) =>
            {
                previewOpen = false;
                if (args.IsSuccess)
                {
                    navRecoveryCount = 0;
                    if (pendingNotifKey != null)
                    {
                        string pk = pendingNotifKey;
                        pendingNotifKey = null;
                        try { webView.CoreWebView2.PostWebMessageAsString("OPEN_NOTIF:" + pk); } catch { }
                    }
                }
                else if (args.WebErrorStatus != CoreWebView2WebErrorStatus.OperationCanceled && navRecoveryCount < 5)
                {
                    navRecoveryCount++;
                    var _ = RecoverAndNavigateAsync();
                }
            };

            webView.CoreWebView2.ProcessFailed += (sender, args) =>
            {
                if (!IsDisposed && IsHandleCreated)
                {
                    BeginInvoke((Action)(() =>
                    {
                        try { if (!IsDisposed && webView != null && webView.CoreWebView2 != null) webView.CoreWebView2.Reload(); } catch { }
                    }));
                }
            };

            webView.CoreWebView2.ContainsFullScreenElementChanged += (sender, args) =>
            {
                if (IsDisposed || !IsHandleCreated) return;
                BeginInvoke((Action)(() =>
                {
                    if (IsDisposed) return;
                    bool wantFs = webView != null && webView.CoreWebView2 != null && webView.CoreWebView2.ContainsFullScreenElement;
                    SetWindowFullScreen(wantFs);
                }));
            };

            webView.CoreWebView2.WebMessageReceived += (sender, args) =>
            {
                try
                {
                    string src = args.Source ?? "";
                    Uri srcUri;
                    if (string.IsNullOrEmpty(src) || !Uri.TryCreate(src, UriKind.Absolute, out srcUri) ||
                        !string.Equals(srcUri.Scheme, "http", StringComparison.OrdinalIgnoreCase) ||
                        srcUri.Port != 8780 ||
                        (!string.Equals(srcUri.Host, "127.0.0.1", StringComparison.OrdinalIgnoreCase) &&
                         !string.Equals(srcUri.Host, "localhost", StringComparison.OrdinalIgnoreCase)))
                    {
                        return;
                    }
                    string msg = args.TryGetWebMessageAsString();
                    if (string.IsNullOrEmpty(msg)) return;
                    if (msg == "THEME:dark") { if (!IsDisposed && IsHandleCreated) BeginInvoke((Action)(() => { if (!IsDisposed) ApplyTitleBarTheme(true); })); }
                    else if (msg == "THEME:light") { if (!IsDisposed && IsHandleCreated) BeginInvoke((Action)(() => { if (!IsDisposed) ApplyTitleBarTheme(false); })); }
                    else if (msg == "PREVIEW:open") previewOpen = true;
                    else if (msg == "PREVIEW:close") previewOpen = false;
                    else if (msg.StartsWith("DRAG_FILES:"))
                    {
                        if (isNativeDragging || IsDisposed || !IsHandleCreated) return;
                        string payload = msg.Substring("DRAG_FILES:".Length);
                        string[] rawFiles;
                        if (payload.StartsWith("["))
                        {
                            try { rawFiles = new JavaScriptSerializer().Deserialize<string[]>(payload) ?? new string[0]; }
                            catch { rawFiles = new string[0]; }
                        }
                        else
                        {
                            rawFiles = payload.Split(new[] { '|' }, StringSplitOptions.RemoveEmptyEntries);
                        }
                        var validList = new System.Collections.Generic.List<string>();
                        foreach (string rf in rawFiles)
                        {
                            if (!string.IsNullOrEmpty(rf) && (File.Exists(rf) || Directory.Exists(rf))) validList.Add(rf);
                        }
                        string[] files = validList.ToArray();
                        if (files.Length > 0)
                        {
                            isNativeDragging = true;
                            try
                            {
                                BeginInvoke((Action)(() =>
                                {
                                    DragDropEffects dropResult = DragDropEffects.None;
                                    try
                                    {
                                        if (!IsDisposed && (GetAsyncKeyState(0x01) & 0x8000) != 0)
                                        {
                                            ReleaseCapture();
                                            var data = new DataObject();
                                            data.SetData(DataFormats.FileDrop, files);
                                            data.SetData("Preferred DropEffect", new MemoryStream(BitConverter.GetBytes((int)DragDropEffects.Copy)));
                                            dropResult = DoDragDrop(data, DragDropEffects.Copy);
                                        }
                                    }
                                    catch { }
                                    finally
                                    {
                                        isNativeDragging = false;
                                        string doneMsg = (dropResult != DragDropEffects.None) ? "DRAG_DONE:ok" : "DRAG_DONE:cancel";
                                        try { if (!IsDisposed && webView != null && webView.CoreWebView2 != null) webView.CoreWebView2.PostWebMessageAsString(doneMsg); } catch { }
                                    }
                                }));
                            }
                            catch { isNativeDragging = false; }
                        }
                        else if (!IsDisposed && IsHandleCreated)
                        {
                            BeginInvoke((Action)(() =>
                            {
                                try { if (!IsDisposed && webView != null && webView.CoreWebView2 != null) webView.CoreWebView2.PostWebMessageAsString("DRAG_DONE:cancel"); } catch { }
                            }));
                        }
                    }
                }
                catch { }
            };

            if (IsLocalPortReady(8780))
            {
                webView.CoreWebView2.Navigate(url);
            }
            else
            {
                webView.CoreWebView2.NavigateToString(SplashHtml);
                var _ = RecoverAndNavigateAsync();
            }
        }
        catch (Exception ex)
        {
            initStarted = false;
            if (!IsDisposed)
                MessageBox.Show("WebView2 failed to start: " + ex.Message, "TalqaPhone", MessageBoxButtons.OK, MessageBoxIcon.Error);
        }
    }

    private static bool IsLocalPortReady(int port)
    {
        try
        {
            using (var c = new TcpClient())
            {
                var r = c.BeginConnect("127.0.0.1", port, null, null);
                try
                {
                    bool ok = r.AsyncWaitHandle.WaitOne(120);
                    if (ok) c.EndConnect(r);
                    return ok;
                }
                finally
                {
                    try { r.AsyncWaitHandle.Close(); } catch { }
                }
            }
        }
        catch { return false; }
    }

    private async Task RecoverAndNavigateAsync()
    {
        if (isRecovering || IsDisposed) return;
        isRecovering = true;
        try
        {
            if (initialized && webView != null && webView.CoreWebView2 != null)
            {
                try { webView.CoreWebView2.NavigateToString(SplashHtml); } catch { }
            }
            if (ensureServerAction != null)
            {
                try { ensureServerAction(); } catch { }
            }
            bool ready = await Task.Run(async () =>
            {
                for (int i = 0; i < 160; i++)
                {
                    if (IsLocalPortReady(8780)) return true;
                    if (i == 25 || i == 65 || i == 110)
                    {
                        if (ensureServerAction != null) { try { ensureServerAction(); } catch { } }
                    }
                    await Task.Delay(80);
                }
                return false;
            });
            if (ready && !IsDisposed && initialized && webView != null && webView.CoreWebView2 != null)
            {
                try { webView.CoreWebView2.Navigate(url); } catch { }
            }
        }
        finally
        {
            isRecovering = false;
        }
    }

    private void SetWindowFullScreen(bool enable)
    {
        if (enable == isFullScreen) return;
        isFullScreen = enable;
        try
        {
            if (enable)
            {
                prevBorderStyle = FormBorderStyle;
                prevWindowState = WindowState;
                prevBounds = (WindowState == FormWindowState.Normal) ? Bounds : RestoreBounds;
                FormBorderStyle = FormBorderStyle.None;
                WindowState = FormWindowState.Normal;
                Bounds = Screen.FromControl(this).Bounds;
            }
            else
            {
                FormBorderStyle = prevBorderStyle;
                if (prevWindowState == FormWindowState.Maximized)
                {
                    WindowState = FormWindowState.Maximized;
                }
                else
                {
                    WindowState = FormWindowState.Normal;
                    if (!prevBounds.IsEmpty) Bounds = prevBounds;
                }
            }
        }
        catch { }
    }

    public void ShowAndFocus()
    {
        if (!Visible) Show();
        if (WindowState == FormWindowState.Minimized)
        {
            WindowState = FormWindowState.Normal;
            ShowWindow(Handle, 9);
        }
        Activate();
        BringToFront();
        SetForegroundWindow(Handle);
        if (initialized && webView.CoreWebView2 != null)
        {
            string cur = webView.Source != null ? webView.Source.AbsoluteUri : "";
            if (string.IsNullOrEmpty(cur) ||
                cur.StartsWith("chrome-error://", StringComparison.OrdinalIgnoreCase) ||
                cur.StartsWith("about:", StringComparison.OrdinalIgnoreCase) ||
                cur.StartsWith("data:", StringComparison.OrdinalIgnoreCase))
            {
                var _ = RecoverAndNavigateAsync();
            }
        }
    }
    public void OpenNotificationInUi(string notifKey)
    {
        ShowAndFocus();
        try
        {
            if (initialized && webView != null && webView.CoreWebView2 != null)
            {
                webView.CoreWebView2.PostWebMessageAsString("OPEN_NOTIF:" + (notifKey ?? ""));
            }
            else
            {
                pendingNotifKey = notifKey ?? "";
            }
        }
        catch { }
    }
}

class TalqaPhoneTray : ApplicationContext
{
    private const string AppName = "TalqaPhone";
    private const string RunKeyPath = @"Software\Microsoft\Windows\CurrentVersion\Run";
    private const string Url = "http://127.0.0.1:8780";
    private const string OpenSignalName = "TalqaPhone_OpenUI_Signal";

    [DllImport("user32.dll")]
    private static extern bool SetProcessDpiAwarenessContext(IntPtr dpiContext);

    private NotifyIcon trayIcon;
    private Process serverProcess;
    private ToolStripMenuItem autoStartItem;
    private ToolStripMenuItem desktopNotifItem;
    private TalqaMainWindow mainWindow;
    private FalconDesktopNotchWindow activeToast;
    private bool desktopNotifsEnabled = true;
    private EventWaitHandle openSignal;
    private string baseDir;
    private Icon appIcon;
    private bool ownsAppIcon = false;
    private volatile bool exiting = false;
    private readonly object serverLock = new object();
    private int serverRestarts = 0;
    private SynchronizationContext uiSync;

    public TalqaPhoneTray(bool startHidden)
    {
        baseDir = AppDomain.CurrentDomain.BaseDirectory;
        string icoPath = Path.Combine(baseDir, "TalqaPhone_v2.ico");
        if (!File.Exists(icoPath)) icoPath = Path.Combine(baseDir, "TalqaPhone.ico");
        if (File.Exists(icoPath))
        {
            appIcon = new Icon(icoPath);
            ownsAppIcon = true;
        }
        else
        {
            appIcon = SystemIcons.Application;
            ownsAppIcon = false;
        }

        ContextMenuStrip menu = new ContextMenuStrip();

        ToolStripMenuItem openItem = new ToolStripMenuItem("فتح TalqaPhone");
        openItem.Font = new Font(openItem.Font, FontStyle.Bold);
        openItem.Click += (s, e) => OpenOrFocusUI();
        menu.Items.Add(openItem);

        ToolStripMenuItem shotItem = new ToolStripMenuItem("سكرين شوت فوري (Ctrl+V)");
        shotItem.Click += (s, e) => TriggerPost("/api/screenshot", "{}");
        menu.Items.Add(shotItem);

        ToolStripMenuItem mirrorItem = new ToolStripMenuItem("فتح شاشة الموبايل (Wi-Fi)");
        mirrorItem.Click += (s, e) => TriggerPost("/api/connect", "{\"mode\":\"wifi\",\"options\":{\"screenOff\":true,\"highFps\":true,\"alwaysOnTop\":false,\"audio\":false}}");
        menu.Items.Add(mirrorItem);

        menu.Items.Add(new ToolStripSeparator());

        autoStartItem = new ToolStripMenuItem("تشغيل تلقائي في الخلفية مع الويندوز");
        autoStartItem.CheckOnClick = true;
        autoStartItem.Checked = IsAutoStartEnabled();
        autoStartItem.Click += (s, e) => SetAutoStart(autoStartItem.Checked);
        menu.Items.Add(autoStartItem);

        desktopNotifItem = new ToolStripMenuItem("إشعارات الموبايل العائمة على الشاشة");
        desktopNotifItem.CheckOnClick = true;
        desktopNotifItem.Checked = true;
        desktopNotifItem.Click += (s, e) => { desktopNotifsEnabled = desktopNotifItem.Checked; };
        menu.Items.Add(desktopNotifItem);

        menu.Items.Add(new ToolStripSeparator());

        ToolStripMenuItem exitItem = new ToolStripMenuItem("إغلاق (Exit)");
        exitItem.Click += (s, e) => ExitApp();
        menu.Items.Add(exitItem);

        trayIcon = new NotifyIcon();
        trayIcon.Icon = appIcon;
        trayIcon.Text = "TalqaPhone — شغال في الخلفية";
        trayIcon.ContextMenuStrip = menu;
        trayIcon.MouseClick += (s, e) => { if (e.Button == MouseButtons.Left) OpenOrFocusUI(); };
        trayIcon.Visible = true;

        uiSync = SynchronizationContext.Current ?? new WindowsFormsSynchronizationContext();

        // Listen for second-instance open signals
        openSignal = new EventWaitHandle(false, EventResetMode.AutoReset, OpenSignalName);
        ThreadPool.QueueUserWorkItem(_ =>
        {
            while (!exiting)
            {
                try
                {
                    if (openSignal.WaitOne(500) && !exiting)
                    {
                        uiSync.Post(__ => { if (!exiting) OpenOrFocusUI(); }, null);
                    }
                }
                catch (ObjectDisposedException) { break; }
                catch { if (exiting) break; }
            }
        });

        // Non-blocking server startup + background WebView2 pre-warm!
        Task.Run(async () =>
        {
            StartServerProcess();
            for (int i = 0; i < 40 && !exiting && !IsPortOpen(8780); i++)
            {
                await Task.Delay(80);
            }
            if (!exiting && IsPortOpen(8780))
            {
                serverRestarts = 0;
                uiSync.Post(__ =>
                {
                    if (exiting) return;
                    if (mainWindow == null || mainWindow.IsDisposed)
                    {
                        mainWindow = new TalqaMainWindow(Url, baseDir, appIcon, StartServerProcess);
                        mainWindow.Prewarm();
                    }
                    if (!startHidden) mainWindow.ShowAndFocus();
                }, null);
            }
        });

        if (!startHidden)
        {
            mainWindow = new TalqaMainWindow(Url, baseDir, appIcon, StartServerProcess);
            mainWindow.ShowAndFocus();
        }

        // Always-on background SSE listener for system-wide desktop notifications (even when app is closed to tray!)
        StartNotifSseLoop();
    }

    private void StartNotifSseLoop()
    {
        Thread t = new Thread(() =>
        {
            var ser = new JavaScriptSerializer();
            while (!exiting)
            {
                try
                {
                    if (!IsPortOpen(8780)) { Thread.Sleep(1500); continue; }
                    var req = (HttpWebRequest)WebRequest.Create(Url + "/api/events");
                    req.Proxy = null;
                    req.Timeout = 10000;
                    req.ReadWriteTimeout = 60000;
                    req.KeepAlive = true;
                    using (var resp = req.GetResponse())
                    using (var stream = resp.GetResponseStream())
                    using (var reader = new StreamReader(stream, Encoding.UTF8))
                    {
                        string curEvent = "";
                        var dataBuf = new StringBuilder();
                        string line;
                        while (!exiting && (line = reader.ReadLine()) != null)
                        {
                            if (line.StartsWith("event:"))
                            {
                                curEvent = line.Substring(6).Trim();
                            }
                            else if (line.StartsWith("data:"))
                            {
                                if (dataBuf.Length > 0) dataBuf.Append('\n');
                                dataBuf.Append(line.Substring(5).Trim());
                            }
                            else if (line.Length == 0)
                            {
                                string jsonStr = dataBuf.ToString();
                                dataBuf.Clear();
                                if (curEvent == "notification" && !string.IsNullOrEmpty(jsonStr))
                                {
                                    HandleNotifSseJson(ser, jsonStr);
                                }
                                curEvent = "";
                            }
                        }
                    }
                }
                catch { }
                if (!exiting) Thread.Sleep(2000);
            }
        });
        t.IsBackground = true;
        t.Start();
    }

    private void HandleNotifSseJson(JavaScriptSerializer ser, string jsonStr)
    {
        try
        {
            var dict = ser.Deserialize<Dictionary<string, object>>(jsonStr);
            if (dict == null) return;
            string ev = dict.ContainsKey("event") && dict["event"] != null ? dict["event"].ToString() : "";
            if (ev == "removed")
            {
                string rmKey = dict.ContainsKey("key") && dict["key"] != null ? dict["key"].ToString() : "";
                if (!string.IsNullOrEmpty(rmKey) && uiSync != null)
                {
                    uiSync.Post(_ =>
                    {
                        try
                        {
                            if (activeToast != null && activeToast.NotifKey == rmKey)
                                activeToast.CollapseAndHide();
                        }
                        catch { }
                    }, null);
                }
                return;
            }
            if (ev != "posted" || !desktopNotifsEnabled) return;
            var nObj = dict.ContainsKey("notif") ? dict["notif"] as Dictionary<string, object> : null;
            if (nObj == null) return;
            bool ongoing = nObj.ContainsKey("ongoing") && nObj["ongoing"] is bool && (bool)nObj["ongoing"];
            if (ongoing) return;

            string key = nObj.ContainsKey("key") && nObj["key"] != null ? nObj["key"].ToString() : "";
            string pkg = nObj.ContainsKey("pkg") && nObj["pkg"] != null ? nObj["pkg"].ToString() : "";
            string appName = nObj.ContainsKey("appName") && nObj["appName"] != null ? nObj["appName"].ToString() : "";
            string title = nObj.ContainsKey("title") && nObj["title"] != null ? nObj["title"].ToString() : "";
            string text = nObj.ContainsKey("text") && nObj["text"] != null ? nObj["text"].ToString() : "";
            string fullText = nObj.ContainsKey("fullText") && nObj["fullText"] != null ? nObj["fullText"].ToString() : text;
            bool canReply = nObj.ContainsKey("canReply") && nObj["canReply"] is bool && (bool)nObj["canReply"];
            if (string.IsNullOrEmpty(title) && string.IsNullOrEmpty(text)) return;

            if (uiSync != null && !exiting)
            {
                uiSync.Post(_ =>
                {
                    if (exiting || !desktopNotifsEnabled) return;
                    try
                    {
                        if (activeToast == null)
                        {
                            activeToast = new FalconDesktopNotchWindow(
                                Url,
                                openKey =>
                                {
                                    uiSync.Post(___ =>
                                    {
                                        if (!IsPortOpen(8780)) StartServerProcess();
                                        if (mainWindow == null || mainWindow.IsDisposed)
                                            mainWindow = new TalqaMainWindow(Url, baseDir, appIcon, StartServerProcess);
                                        mainWindow.OpenNotificationInUi(openKey);
                                    }, null);
                                },
                                dismissKey =>
                                {
                                    var payload = new JavaScriptSerializer().Serialize(new { key = dismissKey });
                                    TriggerPost("/api/notif-dismiss", payload);
                                },
                                (replyKey, replyText, cb) =>
                                {
                                    ThreadPool.QueueUserWorkItem(__ =>
                                    {
                                        bool ok = false;
                                        try
                                        {
                                            var payload = new JavaScriptSerializer().Serialize(new { key = replyKey, text = replyText });
                                            var req = (HttpWebRequest)WebRequest.Create(Url + "/api/notif-reply");
                                            req.Proxy = null;
                                            req.Method = "POST";
                                            req.ContentType = "application/json";
                                            req.Timeout = 8000;
                                            byte[] data = Encoding.UTF8.GetBytes(payload);
                                            req.ContentLength = data.Length;
                                            using (var s = req.GetRequestStream()) s.Write(data, 0, data.Length);
                                            using (var resp = (HttpWebResponse)req.GetResponse())
                                            {
                                                ok = ((int)resp.StatusCode == 200);
                                            }
                                            if (ok)
                                            {
                                                var dp = new JavaScriptSerializer().Serialize(new { key = replyKey });
                                                TriggerPost("/api/notif-dismiss", dp);
                                            }
                                        }
                                        catch { ok = false; }
                                        try { if (cb != null) cb(ok); } catch { }
                                    });
                                }
                            );
                        }
                        activeToast.ShowNotification(key, pkg, appName, title, text, fullText, canReply);
                    }
                    catch { }
                }, null);
            }
        }
        catch { }
    }

    private void OpenOrFocusUI()
    {
        if (!IsPortOpen(8780)) StartServerProcess();
        if (mainWindow == null || mainWindow.IsDisposed)
        {
            mainWindow = new TalqaMainWindow(Url, baseDir, appIcon, StartServerProcess);
        }
        mainWindow.ShowAndFocus();
    }

    private void StartServerProcess()
    {
        lock (serverLock)
        {
            if (exiting || IsPortOpen(8780)) return;
            try
            {
                if (serverProcess != null)
                {
                    try { if (!serverProcess.HasExited) serverProcess.Kill(); } catch { }
                    try { serverProcess.Dispose(); } catch { }
                    serverProcess = null;
                }
                string localNode = Path.Combine(baseDir, "bin", "node.exe");
                string nodeBin = File.Exists(localNode) ? localNode : "node";
                var psi = new ProcessStartInfo(nodeBin, "\"" + Path.Combine(baseDir, "server.js") + "\"");
                psi.WorkingDirectory = baseDir;
                psi.UseShellExecute = false;
                psi.CreateNoWindow = true;
                psi.WindowStyle = ProcessWindowStyle.Hidden;

                serverProcess = new Process();
                serverProcess.StartInfo = psi;
                serverProcess.EnableRaisingEvents = true;
                serverProcess.Exited += (s, e) =>
                {
                    if (!exiting && serverRestarts < 5)
                    {
                        serverRestarts++;
                        Task.Run(async () =>
                        {
                            await Task.Delay(1200 * serverRestarts);
                            if (!exiting) StartServerProcess();
                        });
                    }
                };
                serverProcess.Start();
                var startedProc = serverProcess;
                Task.Run(async () =>
                {
                    await Task.Delay(15000);
                    lock (serverLock)
                    {
                        try
                        {
                            if (!exiting && serverProcess == startedProc && startedProc != null && !startedProc.HasExited)
                                serverRestarts = 0;
                        }
                        catch { }
                    }
                });
            }
            catch { }
        }
    }

    private void TriggerPost(string endpoint, string jsonBody)
    {
        ThreadPool.QueueUserWorkItem(_ =>
        {
            try
            {
                if (!IsPortOpen(8780))
                {
                    StartServerProcess();
                    for (int i = 0; i < 35 && !exiting && !IsPortOpen(8780); i++) Thread.Sleep(90);
                }
                var req = (HttpWebRequest)WebRequest.Create(Url + endpoint);
                req.Proxy = null;
                req.Method = "POST";
                req.ContentType = "application/json";
                byte[] data = Encoding.UTF8.GetBytes(jsonBody);
                req.ContentLength = data.Length;
                using (var s = req.GetRequestStream()) s.Write(data, 0, data.Length);
                using (var resp = req.GetResponse()) { }
                if (endpoint == "/api/screenshot" && !exiting && uiSync != null)
                {
                    uiSync.Post(__ =>
                    {
                        try { if (!exiting && trayIcon != null) trayIcon.ShowBalloonTip(1800, "TalqaPhone", "تم نسخ السكرين شوت — اعمل Ctrl+V فوراً!", ToolTipIcon.None); }
                        catch { }
                    }, null);
                }
            }
            catch { }
        });
    }

    private static bool IsPortOpen(int port)
    {
        try
        {
            using (var c = new TcpClient())
            {
                var r = c.BeginConnect("127.0.0.1", port, null, null);
                try
                {
                    bool ok = r.AsyncWaitHandle.WaitOne(150);
                    if (ok) c.EndConnect(r);
                    return ok;
                }
                finally
                {
                    try { r.AsyncWaitHandle.Close(); } catch { }
                }
            }
        }
        catch { return false; }
    }

    private bool IsAutoStartEnabled()
    {
        try
        {
            using (RegistryKey key = Registry.CurrentUser.OpenSubKey(RunKeyPath, false))
                return key != null && key.GetValue(AppName) != null;
        }
        catch { return false; }
    }

    private void SetAutoStart(bool enable)
    {
        try
        {
            using (RegistryKey key = Registry.CurrentUser.OpenSubKey(RunKeyPath, true))
            {
                if (key == null) return;
                if (enable) key.SetValue(AppName, "\"" + Application.ExecutablePath + "\" --background");
                else key.DeleteValue(AppName, false);
            }
        }
        catch { }
    }

    private void ExitApp()
    {
        exiting = true;
        try { if (openSignal != null) openSignal.Set(); } catch { }
        try
        {
            if (activeToast != null)
            {
                var toast = activeToast;
                activeToast = null;
                toast.AllowRealClose = true;
                try { toast.Dispatcher.Invoke(() => { try { toast.Close(); } catch { } }); } catch { }
            }
        }
        catch { }
        try
        {
            if (mainWindow != null && !mainWindow.IsDisposed)
            {
                mainWindow.AllowRealClose = true;
                mainWindow.Close();
                mainWindow.Dispose();
            }
        }
        catch { }
        lock (serverLock)
        {
            try
            {
                if (serverProcess != null && !serverProcess.HasExited)
                {
                    try
                    {
                        var tk = Process.Start(new ProcessStartInfo("taskkill", "/T /F /PID " + serverProcess.Id)
                        {
                            CreateNoWindow = true,
                            UseShellExecute = false,
                            WindowStyle = ProcessWindowStyle.Hidden
                        });
                        if (tk != null) { tk.WaitForExit(1500); tk.Dispose(); }
                    }
                    catch { }
                    try { if (!serverProcess.HasExited) serverProcess.Kill(); } catch { }
                    serverProcess.Dispose();
                    serverProcess = null;
                }
            }
            catch { }
        }
        try { if (openSignal != null) openSignal.Dispose(); } catch { }
        try { if (ownsAppIcon && appIcon != null) appIcon.Dispose(); } catch { }
        trayIcon.Visible = false;
        trayIcon.Dispose();
        Application.Exit();
    }

    [STAThread]
    static void Main(string[] args)
    {
        try { ServicePointManager.DefaultConnectionLimit = 32; } catch { }
        try { SetProcessDpiAwarenessContext(new IntPtr(-4)); } catch { }

        bool startHidden = false;
        foreach (string a in args)
            if (a.Equals("--background", StringComparison.OrdinalIgnoreCase)) startHidden = true;

        bool createdNew;
        using (Mutex mutex = new Mutex(true, "TalqaPhone_Tray_SingleInstance", out createdNew))
        {
            if (!createdNew)
            {
                if (!startHidden)
                {
                    try
                    {
                        using (var sig = EventWaitHandle.OpenExisting(OpenSignalName))
                            sig.Set();
                    }
                    catch { }
                }
                return;
            }
            Application.EnableVisualStyles();
            Application.SetCompatibleTextRenderingDefault(false);
            Application.Run(new TalqaPhoneTray(startHidden));
        }
    }
}
