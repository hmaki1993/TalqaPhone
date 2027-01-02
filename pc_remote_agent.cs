using System;
using System.Diagnostics;
using System.Drawing;
using System.Drawing.Drawing2D;
using System.Drawing.Imaging;
using System.IO;
using System.Runtime.InteropServices;
using System.Text;
using System.Threading;
using System.Windows.Forms;

class PcRemoteAgent
{
    [DllImport("user32.dll")] static extern bool SetProcessDpiAwarenessContext(IntPtr dpiContext);
    [DllImport("user32.dll")] static extern bool SetCursorPos(int X, int Y);
    [DllImport("user32.dll")] static extern bool GetCursorPos(out POINT lpPoint);
    [DllImport("user32.dll")] static extern void mouse_event(uint dwFlags, int dx, int dy, int dwData, UIntPtr dwExtraInfo);
    [DllImport("user32.dll")] static extern void keybd_event(byte bVk, byte bScan, uint dwFlags, UIntPtr dwExtraInfo);
    [DllImport("user32.dll")] static extern uint MapVirtualKey(uint uCode, uint uMapType);
    [DllImport("user32.dll")] static extern uint SendInput(uint nInputs, INPUT[] pInputs, int cbSize);
    [DllImport("user32.dll")] static extern bool LockWorkStation();
    [DllImport("user32.dll")] static extern IntPtr SendMessageTimeout(IntPtr hWnd, uint Msg, IntPtr wParam, IntPtr lParam, uint fuFlags, uint uTimeout, out IntPtr lpdwResult);
    [DllImport("user32.dll")] static extern bool GetCursorInfo(out CURSORINFO pci);
    [DllImport("user32.dll")] static extern bool GetIconInfo(IntPtr hIcon, out ICONINFO piconinfo);
    [DllImport("gdi32.dll")] static extern bool DeleteObject(IntPtr hObject);
    [DllImport("user32.dll")] static extern bool DrawIconEx(IntPtr hdc, int xLeft, int yTop, IntPtr hIcon, int cxWidth, int cyWidth, int istepIfAniCur, IntPtr hbrFlickerFreeDraw, int diFlags);
    [DllImport("user32.dll")] static extern int GetSystemMetrics(int nIndex);
    [DllImport("user32.dll", SetLastError = true)] static extern bool SetWindowDisplayAffinity(IntPtr hWnd, uint dwAffinity);
    [DllImport("user32.dll", SetLastError = true)] static extern bool SetLayeredWindowAttributes(IntPtr hwnd, uint crKey, byte bAlpha, uint dwFlags);
    [DllImport("user32.dll", SetLastError = true)] static extern bool SetWindowPos(IntPtr hWnd, IntPtr hWndInsertAfter, int X, int Y, int cx, int cy, uint uFlags);
    [DllImport("user32.dll")] static extern short GetAsyncKeyState(int vKey);
    [DllImport("user32.dll")] static extern IntPtr LoadCursor(IntPtr hInstance, int lpCursorName);
    [DllImport("user32.dll")] static extern bool GetGUIThreadInfo(uint idThread, ref GUITHREADINFO lpgui);
    [DllImport("user32.dll")] static extern bool EnumWindows(EnumWindowsProc lpEnumFunc, IntPtr lParam);
    [DllImport("user32.dll")] static extern bool IsWindowVisible(IntPtr hWnd);
    [DllImport("user32.dll")] static extern bool IsIconic(IntPtr hWnd);
    [DllImport("user32.dll")] static extern bool IsZoomed(IntPtr hWnd);
    [DllImport("user32.dll", CharSet = CharSet.Unicode)] static extern int GetWindowText(IntPtr hWnd, StringBuilder lpString, int nMaxCount);
    [DllImport("user32.dll")] static extern int GetWindowTextLength(IntPtr hWnd);
    [DllImport("user32.dll")] static extern uint GetWindowThreadProcessId(IntPtr hWnd, out uint lpdwProcessId);
    [DllImport("user32.dll")] static extern int GetWindowLong(IntPtr hWnd, int nIndex);
    [DllImport("user32.dll")] static extern IntPtr GetForegroundWindow();
    [DllImport("user32.dll")] static extern bool SetForegroundWindow(IntPtr hWnd);
    [DllImport("user32.dll")] static extern bool ShowWindow(IntPtr hWnd, int nCmdShow);
    [DllImport("user32.dll")] static extern bool BringWindowToTop(IntPtr hWnd);
    [DllImport("user32.dll")] static extern bool IsWindow(IntPtr hWnd);
    [DllImport("user32.dll")] static extern IntPtr GetWindow(IntPtr hWnd, uint uCmd);
    [DllImport("user32.dll")] static extern IntPtr GetAncestor(IntPtr hWnd, uint gaFlags);
    [DllImport("user32.dll")] static extern bool AllowSetForegroundWindow(int dwProcessId);
    [DllImport("user32.dll")] static extern bool ShowWindowAsync(IntPtr hWnd, int nCmdShow);
    [DllImport("user32.dll")] static extern bool GetWindowPlacement(IntPtr hWnd, ref WINDOWPLACEMENT lpwndpl);
    [DllImport("user32.dll")] static extern bool PostMessage(IntPtr hWnd, uint Msg, IntPtr wParam, IntPtr lParam);
    [DllImport("user32.dll")] static extern bool AttachThreadInput(uint idAttach, uint idAttachTo, bool fAttach);
    [DllImport("kernel32.dll")] static extern uint GetCurrentThreadId();
    [DllImport("dwmapi.dll")] static extern int DwmGetWindowAttribute(IntPtr hwnd, int dwAttribute, out int pvAttribute, int cbAttribute);
    [DllImport("user32.dll")] static extern bool GetWindowRect(IntPtr hWnd, out RECT lpRect);
    [DllImport("powrprof.dll", SetLastError = true)] static extern bool SetSuspendState(bool hibernate, bool forceCritical, bool disableWakeEvent);
    [DllImport("user32.dll", SetLastError = true)] static extern IntPtr SetWindowsHookEx(int idHook, LowLevelHookProc lpfn, IntPtr hMod, uint dwThreadId);
    [DllImport("user32.dll", SetLastError = true)] static extern bool UnhookWindowsHookEx(IntPtr hhk);
    [DllImport("user32.dll")] static extern IntPtr CallNextHookEx(IntPtr hhk, int nCode, IntPtr wParam, IntPtr lParam);
    [DllImport("kernel32.dll", CharSet = CharSet.Auto)] static extern IntPtr GetModuleHandle(string lpModuleName);

    delegate IntPtr LowLevelHookProc(int nCode, IntPtr wParam, IntPtr lParam);
    delegate bool EnumWindowsProc(IntPtr hWnd, IntPtr lParam);

    [StructLayout(LayoutKind.Sequential)]
    struct RECT { public int Left, Top, Right, Bottom; }

    [StructLayout(LayoutKind.Sequential)]
    struct WINDOWPLACEMENT
    {
        public int length;
        public int flags;
        public int showCmd;
        public POINT ptMinPosition;
        public POINT ptMaxPosition;
        public RECT rcNormalPosition;
    }

    [StructLayout(LayoutKind.Sequential)]
    struct GUITHREADINFO
    {
        public int cbSize;
        public uint flags;
        public IntPtr hwndActive;
        public IntPtr hwndFocus;
        public IntPtr hwndCapture;
        public IntPtr hwndMenuOwner;
        public IntPtr hwndMoveSize;
        public IntPtr hwndCaret;
        public RECT rcCaret;
    }

    [StructLayout(LayoutKind.Sequential)]
    struct POINT { public int X; public int Y; }

    [StructLayout(LayoutKind.Sequential)]
    struct CURSORINFO
    {
        public int cbSize;
        public int flags;
        public IntPtr hCursor;
        public POINT ptScreenPos;
    }

    [StructLayout(LayoutKind.Sequential)]
    struct ICONINFO
    {
        public bool fIcon;
        public int xHotspot;
        public int yHotspot;
        public IntPtr hbmMask;
        public IntPtr hbmColor;
    }

    [StructLayout(LayoutKind.Sequential)]
    struct INPUT
    {
        public uint type;
        public InputUnion U;
    }

    [StructLayout(LayoutKind.Explicit)]
    struct InputUnion
    {
        [FieldOffset(0)] public MOUSEINPUT mi;
        [FieldOffset(0)] public KEYBDINPUT ki;
    }

    [StructLayout(LayoutKind.Sequential)]
    struct MOUSEINPUT
    {
        public int dx, dy;
        public uint mouseData, dwFlags, time;
        public IntPtr dwExtraInfo;
    }

    [StructLayout(LayoutKind.Sequential)]
    struct KEYBDINPUT
    {
        public ushort wVk, wScan;
        public uint dwFlags, time;
        public IntPtr dwExtraInfo;
    }

    const uint INPUT_KEYBOARD = 1;
    const uint KEYEVENTF_KEYUP = 0x0002;
    const uint KEYEVENTF_UNICODE = 0x0004;

    const uint MOUSEEVENTF_LEFTDOWN = 0x0002;
    const uint MOUSEEVENTF_LEFTUP = 0x0004;
    const uint MOUSEEVENTF_RIGHTDOWN = 0x0008;
    const uint MOUSEEVENTF_RIGHTUP = 0x0010;
    const uint MOUSEEVENTF_MIDDLEDOWN = 0x0020;
    const uint MOUSEEVENTF_MIDDLEUP = 0x0040;
    const uint MOUSEEVENTF_WHEEL = 0x0800;
    const uint MOUSEEVENTF_HWHEEL = 0x01000;

    private static readonly System.Collections.Generic.HashSet<byte> heldMods = new System.Collections.Generic.HashSet<byte>();

    const uint WDA_EXCLUDEFROMCAPTURE = 0x00000011;
    const uint LWA_ALPHA = 0x00000002;
    const int WS_EX_TRANSPARENT = 0x00000020;
    const int WS_EX_TOOLWINDOW = 0x00000080;
    const int WS_EX_LAYERED = 0x00080000;
    const int WS_EX_NOACTIVATE = 0x08000000;
    const int WS_EX_TOPMOST = 0x00000008;

    private static ImageCodecInfo jpegCodec;
    private static Bitmap cachedFullBmp = null;
    private static int cachedFullW = 0, cachedFullH = 0;
    private static Bitmap cachedScaledBmp = null;
    private static int cachedScaledW = 0, cachedScaledH = 0;
    private static byte[] cachedHashBuf = null;
    private static MemoryStream cachedJpegMs = new MemoryStream(65536);
    private static readonly object privacyLock = new object();
    private static PrivacyCurtainForm privacyForm = null;
    private static Thread privacyThread = null;
    private static volatile bool privacyActive = false;
    private static IntPtr cachedAgyHwnd = IntPtr.Zero;
    private static int cachedAgyW = 0, cachedAgyH = 0, cachedAgyX = 0, cachedAgyY = 0;
    private static int lastModelBtnX = 0, lastModelBtnY = 0;
    private static int lastPopupX = 0, lastPopupY = 0, lastPopupW = 460, lastPopupH = 540;

    // Click-through, pitch-black, topmost privacy curtain excluded from screen capture!
    class PrivacyCurtainForm : Form
    {
        private System.Windows.Forms.Timer guardTimer;
        private int escTapCount = 0;
        private long lastEscTick = 0;
        private bool escWasDown = false;

        public PrivacyCurtainForm()
        {
            FormBorderStyle = FormBorderStyle.None;
            ShowInTaskbar = false;
            TopMost = true;
            BackColor = Color.Black;
            StartPosition = FormStartPosition.Manual;
            Rectangle vs = SystemInformation.VirtualScreen;
            Bounds = vs;

            guardTimer = new System.Windows.Forms.Timer();
            guardTimer.Interval = 90;
            guardTimer.Tick += (s, e) =>
            {
                if (!IsHandleCreated) return;
                // Keep above taskbar & new windows without stealing focus
                SetWindowPos(Handle, new IntPtr(-1), vs.X, vs.Y, vs.Width, vs.Height, 0x0010 | 0x0040);
                // Safety escape on physical PC: press ESC 3 times quickly to lift curtain
                bool down = (GetAsyncKeyState(0x1B) & 0x8000) != 0;
                if (down && !escWasDown)
                {
                    int now = Environment.TickCount;
                    if (unchecked((uint)(now - (int)lastEscTick)) < 900u) escTapCount++;
                    else escTapCount = 1;
                    lastEscTick = now;
                    if (escTapCount >= 3)
                    {
                        privacyActive = false;
                        Close();
                    }
                }
                escWasDown = down;
            };
            guardTimer.Start();
        }

        protected override bool ShowWithoutActivation { get { return true; } }

        protected override CreateParams CreateParams
        {
            get
            {
                CreateParams cp = base.CreateParams;
                cp.ExStyle |= WS_EX_LAYERED | WS_EX_TRANSPARENT | WS_EX_TOOLWINDOW | WS_EX_NOACTIVATE | WS_EX_TOPMOST;
                return cp;
            }
        }

        protected override void OnHandleCreated(EventArgs e)
        {
            base.OnHandleCreated(e);
            SetLayeredWindowAttributes(Handle, 0, 255, LWA_ALPHA);
            if (!SetWindowDisplayAffinity(Handle, WDA_EXCLUDEFROMCAPTURE))
            {
                // On Windows builds < 2004 where WDA_EXCLUDEFROMCAPTURE is unsupported, close instead of blacking out stream
                privacyActive = false;
                BeginInvoke(new Action(() => { try { Close(); } catch { } }));
            }
        }

        protected override void OnFormClosed(FormClosedEventArgs e)
        {
            try { if (guardTimer != null) { guardTimer.Stop(); guardTimer.Dispose(); } } catch { }
            privacyActive = false;
            if (privacyForm == this) privacyForm = null;
            base.OnFormClosed(e);
        }
    }

    static string SetPrivacyMode(bool enable)
    {
        lock (privacyLock)
        {
            if (enable)
            {
                if (privacyActive && privacyForm != null && !privacyForm.IsDisposed)
                    return "OK|1";

                var ready = new ManualResetEventSlim(false);
                int cancelled = 0;
                string errMsg = null;
                PrivacyCurtainForm createdForm = null;
                privacyThread = new Thread(() =>
                {
                    try
                    {
                        var f = new PrivacyCurtainForm();
                        createdForm = f;
                        privacyForm = f;
                        f.Load += (s, e) =>
                        {
                            if (Interlocked.CompareExchange(ref cancelled, 0, 0) != 0)
                            {
                                try { f.Close(); } catch { }
                                return;
                            }
                            if (SetWindowDisplayAffinity(f.Handle, 0x00000011))
                            {
                                privacyActive = true;
                            }
                            try { ready.Set(); } catch (ObjectDisposedException) { }
                        };
                        Application.Run(f);
                    }
                    catch (Exception ex)
                    {
                        errMsg = ex.Message;
                        privacyActive = false;
                        try { ready.Set(); } catch (ObjectDisposedException) { }
                    }
                });
                privacyThread.SetApartmentState(ApartmentState.STA);
                privacyThread.IsBackground = true;
                privacyThread.Start();
                bool signaled = ready.Wait(2000);
                if (!signaled)
                {
                    Interlocked.Exchange(ref cancelled, 1);
                    privacyActive = false;
                    var fTimeout = createdForm ?? privacyForm;
                    if (fTimeout != null && !fTimeout.IsDisposed && fTimeout.IsHandleCreated)
                    {
                        try { fTimeout.BeginInvoke(new Action(() => { try { fTimeout.Close(); } catch { } })); } catch { }
                    }
                }
                ready.Dispose();
                return (signaled && privacyActive) ? "OK|1" : ("ERR|PrivacyFailed:" + (errMsg ?? "timeout_or_unsupported"));
            }
            else
            {
                privacyActive = false;
                var f = privacyForm;
                if (f != null && !f.IsDisposed)
                {
                    try
                    {
                        if (f.IsHandleCreated)
                            f.BeginInvoke(new Action(() => { try { f.Close(); } catch { } }));
                    }
                    catch { }
                }
                privacyForm = null;
                return "OK|0";
            }
        }
    }

    // ─── PC Physical Input Lock (Blocks physical KB & Mouse, ALLOWS injected TalqaPhone mobile input!) ───
    private const int WH_KEYBOARD_LL = 13;
    private const int WH_MOUSE_LL = 14;
    private const int WM_KEYDOWN_LL = 0x0100;
    private const int WM_KEYUP_LL = 0x0101;
    private const int WM_SYSKEYDOWN_LL = 0x0104;
    private const int WM_SYSKEYUP_LL = 0x0105;
    private const uint LLKHF_INJECTED = 0x00000010;
    private const uint LLKHF_LOWER_IL_INJECTED = 0x00000002;
    private const uint LLMHF_INJECTED = 0x00000001;
    private const uint LLMHF_LOWER_IL_INJECTED = 0x00000002;

    private static readonly object inputLockSync = new object();
    private static volatile bool inputLockActive = false;
    private static Thread inputLockThread = null;
    private static Form inputLockPumpForm = null;
    private static IntPtr inputLockKbHook = IntPtr.Zero;
    private static IntPtr inputLockMouseHook = IntPtr.Zero;
    private static LowLevelHookProc inputLockKbProc = null;
    private static LowLevelHookProc inputLockMouseProc = null;
    private static bool physCtrlDown = false;
    private static bool physAltDown = false;

    private static IntPtr InputLockMouseCallback(int nCode, IntPtr wParam, IntPtr lParam)
    {
        try
        {
            if (nCode >= 0 && inputLockActive)
            {
                // MSLLHOOKSTRUCT: pt.x (0), pt.y (4), mouseData (8), flags (12)
                uint flags = (uint)Marshal.ReadInt32(lParam, 12);
                if ((flags & (LLMHF_INJECTED | LLMHF_LOWER_IL_INJECTED)) != 0)
                {
                    // Allow remote mouse input injected by TalqaPhone mobile!
                    return CallNextHookEx(inputLockMouseHook, nCode, wParam, lParam);
                }
                return (IntPtr)1;
            }
        }
        catch { }
        return CallNextHookEx(inputLockMouseHook, nCode, wParam, lParam);
    }

    private static IntPtr InputLockKeyboardCallback(int nCode, IntPtr wParam, IntPtr lParam)
    {
        try
        {
            if (nCode >= 0 && inputLockActive)
            {
                // KBDLLHOOKSTRUCT: vkCode (0), scanCode (4), flags (8)
                int vkCode = Marshal.ReadInt32(lParam, 0);
                uint flags = (uint)Marshal.ReadInt32(lParam, 8);
                if ((flags & (LLKHF_INJECTED | LLKHF_LOWER_IL_INJECTED)) != 0)
                {
                    // Allow remote keyboard input injected by TalqaPhone mobile!
                    return CallNextHookEx(inputLockKbHook, nCode, wParam, lParam);
                }

                // Emergency local PC unlock: physical Ctrl + Alt + Esc
                int msg = wParam.ToInt32();
                bool isDown = (msg == WM_KEYDOWN_LL || msg == WM_SYSKEYDOWN_LL);
                bool isUp = (msg == WM_KEYUP_LL || msg == WM_SYSKEYUP_LL);
                if (vkCode == 0xA2 || vkCode == 0xA3 || vkCode == 0x11) { if (isDown) physCtrlDown = true; else if (isUp) physCtrlDown = false; }
                if (vkCode == 0xA4 || vkCode == 0xA5 || vkCode == 0x12) { if (isDown) physAltDown = true; else if (isUp) physAltDown = false; }
                if (isDown && vkCode == 0x1B && physCtrlDown && physAltDown)
                {
                    physCtrlDown = false;
                    physAltDown = false;
                    ThreadPool.QueueUserWorkItem(_ => SetInputLock(false));
                    return (IntPtr)1;
                }

                return (IntPtr)1;
            }
        }
        catch { }
        return CallNextHookEx(inputLockKbHook, nCode, wParam, lParam);
    }

    static string SetInputLock(bool enable)
    {
        lock (inputLockSync)
        {
            if (enable)
            {
                if (inputLockActive && inputLockPumpForm != null && !inputLockPumpForm.IsDisposed)
                    return "OK|1";

                physCtrlDown = false;
                physAltDown = false;
                var ready = new ManualResetEventSlim(false);
                string errMsg = null;

                inputLockThread = new Thread(() =>
                {
                    try
                    {
                        var pump = new Form
                        {
                            ShowInTaskbar = false,
                            FormBorderStyle = FormBorderStyle.None,
                            Opacity = 0,
                            Size = new Size(1, 1),
                            StartPosition = FormStartPosition.Manual,
                            Location = new Point(-32000, -32000)
                        };
                        inputLockPumpForm = pump;
                        pump.Load += (s, e) =>
                        {
                            try
                            {
                                IntPtr hMod = GetModuleHandle(null);
                                inputLockKbProc = InputLockKeyboardCallback;
                                inputLockMouseProc = InputLockMouseCallback;
                                inputLockKbHook = SetWindowsHookEx(WH_KEYBOARD_LL, inputLockKbProc, hMod, 0);
                                inputLockMouseHook = SetWindowsHookEx(WH_MOUSE_LL, inputLockMouseProc, hMod, 0);
                                if (inputLockKbHook != IntPtr.Zero && inputLockMouseHook != IntPtr.Zero)
                                {
                                    inputLockActive = true;
                                }
                                else
                                {
                                    errMsg = "hook_install_failed";
                                    if (inputLockKbHook != IntPtr.Zero) { UnhookWindowsHookEx(inputLockKbHook); inputLockKbHook = IntPtr.Zero; }
                                    if (inputLockMouseHook != IntPtr.Zero) { UnhookWindowsHookEx(inputLockMouseHook); inputLockMouseHook = IntPtr.Zero; }
                                    pump.Close();
                                }
                            }
                            catch (Exception ex)
                            {
                                errMsg = ex.Message;
                                inputLockActive = false;
                                try { pump.Close(); } catch { }
                            }
                            finally
                            {
                                try { ready.Set(); } catch (ObjectDisposedException) { }
                            }
                        };
                        pump.FormClosed += (s, e) =>
                        {
                            inputLockActive = false;
                            if (inputLockKbHook != IntPtr.Zero) { try { UnhookWindowsHookEx(inputLockKbHook); } catch { } inputLockKbHook = IntPtr.Zero; }
                            if (inputLockMouseHook != IntPtr.Zero) { try { UnhookWindowsHookEx(inputLockMouseHook); } catch { } inputLockMouseHook = IntPtr.Zero; }
                            if (inputLockPumpForm == pump) inputLockPumpForm = null;
                        };
                        Application.Run(pump);
                    }
                    catch (Exception ex)
                    {
                        errMsg = ex.Message;
                        inputLockActive = false;
                        try { ready.Set(); } catch (ObjectDisposedException) { }
                    }
                });
                inputLockThread.SetApartmentState(ApartmentState.STA);
                inputLockThread.IsBackground = true;
                inputLockThread.Start();

                bool signaled = ready.Wait(2000);
                ready.Dispose();
                return (signaled && inputLockActive) ? "OK|1" : ("ERR|InputLockFailed:" + (errMsg ?? "timeout"));
            }
            else
            {
                inputLockActive = false;
                physCtrlDown = false;
                physAltDown = false;
                var f = inputLockPumpForm;
                if (f != null && !f.IsDisposed)
                {
                    try
                    {
                        if (f.IsHandleCreated)
                            f.BeginInvoke(new Action(() => { try { f.Close(); } catch { } }));
                    }
                    catch { }
                }
                inputLockPumpForm = null;
                return "OK|0";
            }
        }
    }

    static void Main(string[] args)
    {
        try { Process.GetCurrentProcess().PriorityClass = ProcessPriorityClass.High; } catch { }
        try { SetProcessDpiAwarenessContext(new IntPtr(-4)); } catch { }
        var utf8 = new UTF8Encoding(false);
        try { Console.InputEncoding = utf8; } catch { }
        try { Console.OutputEncoding = utf8; } catch { }
        Console.SetIn(new StreamReader(Console.OpenStandardInput(), utf8));
        Console.SetOut(new StreamWriter(Console.OpenStandardOutput(), utf8) { AutoFlush = true });

        foreach (var c in ImageCodecInfo.GetImageEncoders())
            if (c.MimeType == "image/jpeg") { jpegCodec = c; break; }

        string line;
        while ((line = Console.ReadLine()) != null)
        {
            string cmd = line.Trim().TrimStart('\uFEFF');
            if (cmd.Length == 0) continue;
            if (cmd == "EXIT")
            {
                ReleaseAllHeldMods();
                SetPrivacyMode(false);
                SetInputLock(false);
                break;
            }
            try
            {
                string res = HandleCommand(cmd);
                if (res != null)
                {
                    Console.WriteLine(res);
                    Console.Out.Flush();
                }
            }
            catch (Exception ex)
            {
                Console.WriteLine("ERR|" + ex.Message.Replace('\n', ' '));
                Console.Out.Flush();
            }
        }
        ReleaseAllHeldMods();
        SetPrivacyMode(false);
        SetInputLock(false);
    }

    static string HandleCommand(string cmd)
    {
        string[] parts = cmd.Split('|');
        string op = parts[0];

        if (op == "INFO")
        {
            int sw = GetSystemMetrics(0);
            int sh = GetSystemMetrics(1);
            return "OK|" + sw + "|" + sh + "|" + (privacyActive ? "1" : "0") + "|" + (inputLockActive ? "1" : "0");
        }
        if (op == "PRIVACY" && parts.Length >= 2)
        {
            string m = parts[1].ToLowerInvariant();
            if (m == "on" || m == "1" || m == "true") return SetPrivacyMode(true);
            if (m == "off" || m == "0" || m == "false") return SetPrivacyMode(false);
            if (m == "toggle") return SetPrivacyMode(!privacyActive);
            return "OK|" + (privacyActive ? "1" : "0");
        }
        if (op == "INPUTLOCK" && parts.Length >= 2)
        {
            string m = parts[1].ToLowerInvariant();
            if (m == "on" || m == "1" || m == "true") return SetInputLock(true);
            if (m == "off" || m == "0" || m == "false") return SetInputLock(false);
            if (m == "toggle") return SetInputLock(!inputLockActive);
            return "OK|" + (inputLockActive ? "1" : "0");
        }
        if (op == "SCREEN_MEM" && parts.Length >= 3)
        {
            int maxW = 880;
            long qual = 48L;
            int.TryParse(parts[1], out maxW);
            long.TryParse(parts[2], out qual);
            string prevHash = parts.Length >= 4 ? parts[3].Trim() : "";
            return CaptureScreenMem(Math.Max(320, Math.Min(1920, maxW)), Math.Max(25L, Math.Min(92L, qual)), prevHash);
        }
        if (op == "SCREEN" && parts.Length >= 4)
        {
            string outPath = parts[1];
            int maxW = 960;
            long qual = 58L;
            int.TryParse(parts[2], out maxW);
            long.TryParse(parts[3], out qual);
            string prevHash = parts.Length >= 5 ? parts[4].Trim() : "";
            return CaptureScreen(outPath, Math.Max(320, Math.Min(1920, maxW)), Math.Max(25L, Math.Min(92L, qual)), prevHash);
        }
        if (op == "TAP_ABS" && parts.Length >= 4)
        {
            double nx, ny;
            double.TryParse(parts[1], System.Globalization.NumberStyles.Float, System.Globalization.CultureInfo.InvariantCulture, out nx);
            double.TryParse(parts[2], System.Globalization.NumberStyles.Float, System.Globalization.CultureInfo.InvariantCulture, out ny);
            int sw = Math.Max(1, GetSystemMetrics(0));
            int sh = Math.Max(1, GetSystemMetrics(1));
            int x = (int)Math.Round(Math.Max(0.0, Math.Min(1.0, nx)) * (sw - 1));
            int y = (int)Math.Round(Math.Max(0.0, Math.Min(1.0, ny)) * (sh - 1));
            SetCursorPos(x, y);
            string kind = parts[3];
            bool checkCaret = parts.Length >= 5 && parts[4] == "CHECK";
            if (kind == "left")
            {
                mouse_event(MOUSEEVENTF_LEFTDOWN, 0, 0, 0, UIntPtr.Zero);
                mouse_event(MOUSEEVENTF_LEFTUP, 0, 0, 0, UIntPtr.Zero);
            }
            else if (kind == "double")
            {
                mouse_event(MOUSEEVENTF_LEFTDOWN, 0, 0, 0, UIntPtr.Zero);
                mouse_event(MOUSEEVENTF_LEFTUP, 0, 0, 0, UIntPtr.Zero);
                Thread.Sleep(15);
                mouse_event(MOUSEEVENTF_LEFTDOWN, 0, 0, 0, UIntPtr.Zero);
                mouse_event(MOUSEEVENTF_LEFTUP, 0, 0, 0, UIntPtr.Zero);
            }
            else if (kind == "right")
            {
                mouse_event(MOUSEEVENTF_RIGHTDOWN, 0, 0, 0, UIntPtr.Zero);
                mouse_event(MOUSEEVENTF_RIGHTUP, 0, 0, 0, UIntPtr.Zero);
            }
            if (checkCaret && kind == "left")
            {
                Thread.Sleep(5);
                int caretKind = CheckEditableCaretAfterClick(x, y);
                return caretKind == 2 ? "OK|CARET_NUM" : (caretKind == 1 ? "OK|CARET" : "OK|NONE");
            }
            return null;
        }
        if (op == "DOWN_ABS" && parts.Length >= 4)
        {
            double nx, ny;
            double.TryParse(parts[1], System.Globalization.NumberStyles.Float, System.Globalization.CultureInfo.InvariantCulture, out nx);
            double.TryParse(parts[2], System.Globalization.NumberStyles.Float, System.Globalization.CultureInfo.InvariantCulture, out ny);
            int sw = Math.Max(1, GetSystemMetrics(0));
            int sh = Math.Max(1, GetSystemMetrics(1));
            int x = (int)Math.Round(Math.Max(0.0, Math.Min(1.0, nx)) * (sw - 1));
            int y = (int)Math.Round(Math.Max(0.0, Math.Min(1.0, ny)) * (sh - 1));
            SetCursorPos(x, y);
            string kind = parts[3];
            if (kind == "right") mouse_event(MOUSEEVENTF_RIGHTDOWN, 0, 0, 0, UIntPtr.Zero);
            else if (kind == "middle") mouse_event(MOUSEEVENTF_MIDDLEDOWN, 0, 0, 0, UIntPtr.Zero);
            else mouse_event(MOUSEEVENTF_LEFTDOWN, 0, 0, 0, UIntPtr.Zero);
            return null;
        }
        if (op == "UP_ABS" && parts.Length >= 4)
        {
            double nx, ny;
            double.TryParse(parts[1], System.Globalization.NumberStyles.Float, System.Globalization.CultureInfo.InvariantCulture, out nx);
            double.TryParse(parts[2], System.Globalization.NumberStyles.Float, System.Globalization.CultureInfo.InvariantCulture, out ny);
            int sw = Math.Max(1, GetSystemMetrics(0));
            int sh = Math.Max(1, GetSystemMetrics(1));
            int x = (int)Math.Round(Math.Max(0.0, Math.Min(1.0, nx)) * (sw - 1));
            int y = (int)Math.Round(Math.Max(0.0, Math.Min(1.0, ny)) * (sh - 1));
            SetCursorPos(x, y);
            string kind = parts[3];
            if (kind == "right") mouse_event(MOUSEEVENTF_RIGHTUP, 0, 0, 0, UIntPtr.Zero);
            else if (kind == "middle") mouse_event(MOUSEEVENTF_MIDDLEUP, 0, 0, 0, UIntPtr.Zero);
            else mouse_event(MOUSEEVENTF_LEFTUP, 0, 0, 0, UIntPtr.Zero);
            return null;
        }
        if (op == "SCROLL_H" && parts.Length >= 2)
        {
            int delta = 0;
            int.TryParse(parts[1], out delta);
            mouse_event(MOUSEEVENTF_HWHEEL, 0, 0, delta, UIntPtr.Zero);
            return null;
        }
        if ((op == "KEY_DOWN" || op == "KEY_UP") && parts.Length >= 2)
        {
            byte vk = ResolveModVk(parts[1]);
            if (vk != 0)
            {
                bool up = (op == "KEY_UP");
                uint ext = IsExtendedVk(vk) ? 0x0001u : 0u;
                byte scan = (byte)MapVirtualKey(vk, 0);
                keybd_event(vk, scan, ext | (up ? KEYEVENTF_KEYUP : 0u), UIntPtr.Zero);
                if (vk == 0x10 || vk == 0x11 || vk == 0x12 || vk == 0x5B || vk == 0x5C || vk == 0xA0 || vk == 0xA1 || vk == 0xA2 || vk == 0xA3 || vk == 0xA4 || vk == 0xA5)
                {
                    lock (heldMods)
                    {
                        if (up) heldMods.Remove(vk);
                        else heldMods.Add(vk);
                    }
                }
            }
            return null;
        }
        if (op == "MOD_RESET")
        {
            ReleaseAllHeldMods();
            return "OK";
        }
        if (op == "MOVE_ABS" && parts.Length >= 3)
        {
            double nx, ny;
            double.TryParse(parts[1], System.Globalization.NumberStyles.Float, System.Globalization.CultureInfo.InvariantCulture, out nx);
            double.TryParse(parts[2], System.Globalization.NumberStyles.Float, System.Globalization.CultureInfo.InvariantCulture, out ny);
            int sw = Math.Max(1, GetSystemMetrics(0));
            int sh = Math.Max(1, GetSystemMetrics(1));
            int x = (int)Math.Round(Math.Max(0.0, Math.Min(1.0, nx)) * (sw - 1));
            int y = (int)Math.Round(Math.Max(0.0, Math.Min(1.0, ny)) * (sh - 1));
            SetCursorPos(x, y);
            return null;
        }
        if (op == "MOVE_REL" && parts.Length >= 3)
        {
            int dx = 0, dy = 0;
            int.TryParse(parts[1], out dx);
            int.TryParse(parts[2], out dy);
            POINT pt;
            if (GetCursorPos(out pt))
            {
                int vx = GetSystemMetrics(76);
                int vy = GetSystemMetrics(77);
                int vw = Math.Max(1, GetSystemMetrics(78));
                int vh = Math.Max(1, GetSystemMetrics(79));
                int nx = Math.Max(vx, Math.Min(vx + vw - 1, pt.X + dx));
                int ny = Math.Max(vy, Math.Min(vy + vh - 1, pt.Y + dy));
                SetCursorPos(nx, ny);
            }
            return null;
        }
        if (op == "CLICK" && parts.Length >= 2)
        {
            string kind = parts[1];
            bool checkCaret = parts.Length >= 3 && parts[2] == "CHECK";
            if (kind == "left")
            {
                mouse_event(MOUSEEVENTF_LEFTDOWN, 0, 0, 0, UIntPtr.Zero);
                mouse_event(MOUSEEVENTF_LEFTUP, 0, 0, 0, UIntPtr.Zero);
            }
            else if (kind == "double")
            {
                mouse_event(MOUSEEVENTF_LEFTDOWN, 0, 0, 0, UIntPtr.Zero);
                mouse_event(MOUSEEVENTF_LEFTUP, 0, 0, 0, UIntPtr.Zero);
                Thread.Sleep(15);
                mouse_event(MOUSEEVENTF_LEFTDOWN, 0, 0, 0, UIntPtr.Zero);
                mouse_event(MOUSEEVENTF_LEFTUP, 0, 0, 0, UIntPtr.Zero);
            }
            else if (kind == "right")
            {
                mouse_event(MOUSEEVENTF_RIGHTDOWN, 0, 0, 0, UIntPtr.Zero);
                mouse_event(MOUSEEVENTF_RIGHTUP, 0, 0, 0, UIntPtr.Zero);
            }
            else if (kind == "down")
            {
                mouse_event(MOUSEEVENTF_LEFTDOWN, 0, 0, 0, UIntPtr.Zero);
            }
            else if (kind == "up")
            {
                mouse_event(MOUSEEVENTF_LEFTUP, 0, 0, 0, UIntPtr.Zero);
            }
            else if (kind == "middle")
            {
                mouse_event(MOUSEEVENTF_MIDDLEDOWN, 0, 0, 0, UIntPtr.Zero);
                mouse_event(MOUSEEVENTF_MIDDLEUP, 0, 0, 0, UIntPtr.Zero);
            }
            if (checkCaret && kind == "left")
            {
                Thread.Sleep(5);
                POINT curPt;
                int cx = -1, cy = -1;
                if (GetCursorPos(out curPt)) { cx = curPt.X; cy = curPt.Y; }
                int caretKind = CheckEditableCaretAfterClick(cx, cy);
                return caretKind == 2 ? "OK|CARET_NUM" : (caretKind == 1 ? "OK|CARET" : "OK|NONE");
            }
            return null;
        }
        if (op == "EDIT" && parts.Length >= 3)
        {
            int bs = 0;
            int.TryParse(parts[1], out bs);
            bs = Math.Max(0, Math.Min(64, bs));
            if (bs > 0)
            {
                var bsList = new INPUT[bs * 2];
                for (int i = 0; i < bs; i++)
                {
                    bsList[i * 2].type = INPUT_KEYBOARD;
                    bsList[i * 2].U.ki.wVk = 0x08;
                    bsList[i * 2 + 1].type = INPUT_KEYBOARD;
                    bsList[i * 2 + 1].U.ki.wVk = 0x08;
                    bsList[i * 2 + 1].U.ki.dwFlags = KEYEVENTF_KEYUP;
                }
                SendInput((uint)bsList.Length, bsList, Marshal.SizeOf(typeof(INPUT)));
            }
            if (!string.IsNullOrEmpty(parts[2]))
            {
                string txt = Encoding.UTF8.GetString(Convert.FromBase64String(parts[2]));
                if (!string.IsNullOrEmpty(txt)) SendUnicodeText(txt);
            }
            return null;
        }
        if (op == "SCROLL" && parts.Length >= 2)
        {
            int delta = 0;
            int.TryParse(parts[1], out delta);
            mouse_event(MOUSEEVENTF_WHEEL, 0, 0, delta, UIntPtr.Zero);
            return null;
        }
        if (op == "TEXT" && parts.Length >= 2)
        {
            string txt = Encoding.UTF8.GetString(Convert.FromBase64String(parts[1]));
            SendUnicodeText(txt);
            return null;
        }
        if (op == "KEY" && parts.Length >= 2)
        {
            SendNamedKey(parts[1]);
            return null;
        }
        if (op == "VOL_STEP" && parts.Length >= 2)
        {
            int steps = 0;
            int.TryParse(parts[1], out steps);
            steps = Math.Max(-20, Math.Min(20, steps));
            byte vk = steps >= 0 ? (byte)0xAF : (byte)0xAE;
            int count = Math.Abs(steps);
            for (int i = 0; i < count; i++) TapVk(vk);
            return "OK";
        }
        if (op == "GET_VOL")
        {
            return GetMasterVolume();
        }
        if (op == "SET_VOL" && parts.Length >= 2)
        {
            int pct = 50;
            int.TryParse(parts[1], out pct);
            return SetMasterVolume(Math.Max(0, Math.Min(100, pct)));
        }
        if (op == "POWER" && parts.Length >= 2)
        {
            return HandlePower(parts[1]);
        }
        if (op == "OPEN" && parts.Length >= 2)
        {
            string target = Encoding.UTF8.GetString(Convert.FromBase64String(parts[1])).Trim();
            if (!string.IsNullOrEmpty(target))
            {
                Process.Start(new ProcessStartInfo(target) { UseShellExecute = true });
            }
            return "OK";
        }
        if (op == "WINDOWS")
        {
            return ListOpenWindows();
        }
        if (op == "WIN_ACT" && parts.Length >= 3)
        {
            long hwndVal = 0;
            if (!long.TryParse(parts[1], out hwndVal) || hwndVal == 0) return "ERR|BadHwnd";
            int tabIdx = -1;
            if (parts.Length >= 4) int.TryParse(parts[3], out tabIdx);
            return HandleWindowAction(new IntPtr(hwndVal), parts[2], tabIdx);
        }
        if (op == "PC_THUMB" && parts.Length >= 3)
        {
            string fPath = Encoding.UTF8.GetString(Convert.FromBase64String(parts[1])).Trim();
            int maxPx = 240;
            int.TryParse(parts[2], out maxPx);
            return MakeImageThumb(fPath, Math.Max(64, Math.Min(1280, maxPx)));
        }
        if (op == "AGY_SEND" && parts.Length >= 2)
        {
            string txt = Encoding.UTF8.GetString(Convert.FromBase64String(parts[1]));
            return SendToAntigravityWindow(txt);
        }
        if (op == "AGY_SEND_IMG" && parts.Length >= 3)
        {
            string imgPath = Encoding.UTF8.GetString(Convert.FromBase64String(parts[1]));
            string caption = string.IsNullOrEmpty(parts[2]) ? "" : Encoding.UTF8.GetString(Convert.FromBase64String(parts[2]));
            return SendImageToAntigravityWindow(imgPath, caption);
        }
        if (op == "AGY_ACTION" && parts.Length >= 2)
        {
            return SendActionToAntigravityWindow(parts[1]);
        }
        if (op == "AGY_MODEL_POPUP")
        {
            return OpenAntigravityModelPopup();
        }
        if (op == "AGY_MODEL_TAP" && parts.Length >= 3)
        {
            int tx = 0, ty = 0;
            int.TryParse(parts[1], out tx);
            int.TryParse(parts[2], out ty);
            return TapAntigravityModelPopup(tx, ty);
        }
        if (op == "AGY_MODEL_SCROLL" && parts.Length >= 4)
        {
            int sx = 0, sy = 0, delta = 0;
            int.TryParse(parts[1], out sx);
            int.TryParse(parts[2], out sy);
            int.TryParse(parts[3], out delta);
            return ScrollAntigravityModelPopup(sx, sy, delta);
        }
        if (op == "AGY_MODEL_CLOSE")
        {
            return CloseAntigravityModelPopup();
        }
        return "ERR|Unknown";
    }

    static bool IsHandCursorActive()
    {
        try
        {
            CURSORINFO ci = new CURSORINFO { cbSize = Marshal.SizeOf(typeof(CURSORINFO)) };
            if (GetCursorInfo(out ci) && (ci.flags & 1) != 0 && ci.hCursor != IntPtr.Zero)
            {
                IntPtr hand = LoadCursor(IntPtr.Zero, 32649); // IDC_HAND
                if (hand != IntPtr.Zero && ci.hCursor == hand) return true;
            }
        }
        catch { }
        return false;
    }

    static bool LocateAntigravityModelButton(IntPtr agyHwnd, out int bx, out int by, out RECT winRect)
    {
        bx = 540;
        by = 802;
        if (!GetWindowRect(agyHwnd, out winRect)) return false;
        int sw = Math.Max(1, GetSystemMetrics(0));
        int sh = Math.Max(1, GetSystemMetrics(1));
        int w = Math.Max(300, winRect.Right - winRect.Left);

        int stripX = Math.Max(0, winRect.Left + (int)(w * 0.15));
        int stripY = Math.Max(0, winRect.Bottom - 85);
        int stripW = Math.Max(40, Math.Min(sw - stripX, (int)(w * 0.65)));
        int stripH = Math.Max(20, Math.Min(sh - stripY, 70));

        bool foundStar = false;
        int starMinX = 0, starSumY = 0, starCount = 0;
        try
        {
            using (var bmp = new Bitmap(stripW, stripH, PixelFormat.Format24bppRgb))
            {
                using (var g = Graphics.FromImage(bmp))
                {
                    g.CopyFromScreen(stripX, stripY, 0, 0, new Size(stripW, stripH), CopyPixelOperation.SourceCopy);
                }
                BitmapData bd = bmp.LockBits(new Rectangle(0, 0, stripW, stripH), ImageLockMode.ReadOnly, PixelFormat.Format24bppRgb);
                try
                {
                    int stride = Math.Abs(bd.Stride);
                    int total = stride * stripH;
                    byte[] px = new byte[total];
                    Marshal.Copy(bd.Scan0, px, 0, total);
                    int firstClusterX = -1;
                    for (int x = 0; x < stripW; x++)
                    {
                        for (int y = 0; y < stripH; y++)
                        {
                            int idx = y * stride + x * 3;
                            byte b = px[idx];
                            byte gr = px[idx + 1];
                            byte r = px[idx + 2];
                            int mx = Math.Max(r, Math.Max(gr, b));
                            int mn = Math.Min(r, Math.Min(gr, b));
                            if ((mx - mn) > 85 && mx > 120)
                            {
                                int sx = stripX + x;
                                int sy = stripY + y;
                                if (firstClusterX < 0)
                                {
                                    firstClusterX = sx;
                                    starMinX = sx;
                                }
                                if (sx - firstClusterX <= 28)
                                {
                                    starSumY += sy;
                                    starCount++;
                                }
                            }
                        }
                    }
                    if (starCount >= 6)
                    {
                        foundStar = true;
                        bx = starMinX + 55;
                        by = starSumY / starCount;
                    }
                }
                finally
                {
                    bmp.UnlockBits(bd);
                }
            }
        }
        catch { }

        if (!foundStar)
        {
            by = winRect.Bottom - 56;
            bx = winRect.Left + (int)(w * 0.38);
            int startX = winRect.Left + (int)(w * 0.26);
            int endX = winRect.Left + (int)(w * 0.50);
            int handRuns = 0;
            bool inHand = false;
            for (int cx = startX; cx <= endX; cx += 14)
            {
                SetCursorPos(cx, by);
                Thread.Sleep(12);
                bool hNow = IsHandCursorActive();
                if (hNow && !inHand)
                {
                    handRuns++;
                    inHand = true;
                    if (handRuns == 2)
                    {
                        bx = cx + 40;
                        break;
                    }
                }
                else if (!hNow)
                {
                    inHand = false;
                }
            }
        }
        lastModelBtnX = bx;
        lastModelBtnY = by;
        return true;
    }

    static string CaptureCropJpeg(int cx, int cy, int cw, int ch)
    {
        int sw = Math.Max(1, GetSystemMetrics(0));
        int sh = Math.Max(1, GetSystemMetrics(1));
        int x = Math.Max(0, Math.Min(sw - 60, cx));
        int y = Math.Max(0, Math.Min(sh - 60, cy));
        int w = Math.Max(60, Math.Min(sw - x, cw));
        int h = Math.Max(60, Math.Min(sh - y, ch));

        using (var bmp = new Bitmap(w, h, PixelFormat.Format24bppRgb))
        {
            using (var g = Graphics.FromImage(bmp))
            {
                g.CopyFromScreen(x, y, 0, 0, new Size(w, h), CopyPixelOperation.SourceCopy);
            }
            using (var ms = new MemoryStream(65536))
            using (var ep = new EncoderParameters(1))
            {
                ep.Param[0] = new EncoderParameter(System.Drawing.Imaging.Encoder.Quality, 88L);
                if (jpegCodec != null) bmp.Save(ms, jpegCodec, ep);
                else bmp.Save(ms, ImageFormat.Jpeg);
                string b64 = Convert.ToBase64String(ms.GetBuffer(), 0, (int)ms.Length);
                return "POPUP|" + x + "|" + y + "|" + w + "|" + h + "|" + b64;
            }
        }
    }

    static string OpenAntigravityModelPopup()
    {
        IntPtr agyHwnd = FindAntigravityWindow();
        if (agyHwnd == IntPtr.Zero) return "ERR|AntigravityNotOpen";
        FocusAntigravityWindow(agyHwnd);

        int bx, by;
        RECT r;
        if (!LocateAntigravityModelButton(agyHwnd, out bx, out by, out r)) return "ERR|NoWindowRect";
        SetCursorPos(bx, by);
        Thread.Sleep(15);
        mouse_event(MOUSEEVENTF_LEFTDOWN, 0, 0, 0, UIntPtr.Zero);
        mouse_event(MOUSEEVENTF_LEFTUP, 0, 0, 0, UIntPtr.Zero);
        Thread.Sleep(320);

        int sw = Math.Max(1, GetSystemMetrics(0));
        int cropW = Math.Min(340, sw - 20);
        int cropH = Math.Min(460, Math.Max(320, by - r.Top - 24));
        int cropX = Math.Max(0, Math.Min(sw - cropW, bx - 78));
        int cropY = Math.Max(0, by - cropH - 14);
        lastPopupX = cropX;
        lastPopupY = cropY;
        lastPopupW = cropW;
        lastPopupH = cropH;
        return CaptureCropJpeg(cropX, cropY, cropW, cropH);
    }

    static string TapAntigravityModelPopup(int x, int y)
    {
        IntPtr agyHwnd = FindAntigravityWindow();
        if (agyHwnd == IntPtr.Zero) return "ERR|AntigravityNotOpen";
        FocusAntigravityWindow(agyHwnd);
        SetCursorPos(x, y);
        Thread.Sleep(15);
        mouse_event(MOUSEEVENTF_LEFTDOWN, 0, 0, 0, UIntPtr.Zero);
        mouse_event(MOUSEEVENTF_LEFTUP, 0, 0, 0, UIntPtr.Zero);
        Thread.Sleep(260);
        return CaptureCropJpeg(lastPopupX, lastPopupY, lastPopupW, lastPopupH);
    }

    static string ScrollAntigravityModelPopup(int x, int y, int delta)
    {
        IntPtr agyHwnd = FindAntigravityWindow();
        if (agyHwnd == IntPtr.Zero) return "ERR|AntigravityNotOpen";
        FocusAntigravityWindow(agyHwnd);
        SetCursorPos(x, y);
        Thread.Sleep(10);
        mouse_event(MOUSEEVENTF_WHEEL, 0, 0, delta, UIntPtr.Zero);
        Thread.Sleep(120);
        return CaptureCropJpeg(lastPopupX, lastPopupY, lastPopupW, lastPopupH);
    }

    static string CloseAntigravityModelPopup()
    {
        IntPtr agyHwnd = FindAntigravityWindow();
        if (agyHwnd == IntPtr.Zero) return "OK";
        FocusAntigravityWindow(agyHwnd);
        RECT r;
        if (GetWindowRect(agyHwnd, out r))
        {
            int w = Math.Max(300, r.Right - r.Left);
            int safeX = r.Left + (int)(w * 0.56);
            int safeY = Math.Max(12, r.Top + 26);
            SetCursorPos(safeX, safeY);
            Thread.Sleep(10);
            mouse_event(MOUSEEVENTF_LEFTDOWN, 0, 0, 0, UIntPtr.Zero);
            mouse_event(MOUSEEVENTF_LEFTUP, 0, 0, 0, UIntPtr.Zero);
        }
        return "OK";
    }

    static IntPtr FindAntigravityWindow()
    {
        IntPtr agyHwnd = IntPtr.Zero;
        EnumWindows((hWnd, lParam) =>
        {
            try
            {
                if (!IsWindowVisible(hWnd)) return true;
                int ex = GetWindowLong(hWnd, -20);
                if ((ex & WS_EX_TOOLWINDOW) != 0) return true;
                if (GetWindowTextLength(hWnd) <= 0) return true;
                uint pid = 0;
                GetWindowThreadProcessId(hWnd, out pid);
                string proc = "";
                try { using (var pObj = Process.GetProcessById((int)pid)) { proc = pObj.ProcessName; } } catch { }
                if (string.Equals(proc, "Antigravity", StringComparison.OrdinalIgnoreCase))
                {
                    agyHwnd = hWnd;
                    return false;
                }
            }
            catch { }
            return true;
        }, IntPtr.Zero);
        return agyHwnd;
    }

    static void FocusAntigravityWindow(IntPtr agyHwnd)
    {
        if (agyHwnd == IntPtr.Zero) return;
        if (GetForegroundWindow() != agyHwnd)
        {
            HandleWindowAction(agyHwnd, "focus");
            Thread.Sleep(45);
            if (GetForegroundWindow() != agyHwnd)
            {
                TapVk(0x12); // Alt tap unlocks Windows foreground lock
                HandleWindowAction(agyHwnd, "focus");
                Thread.Sleep(55);
            }
        }
    }

    static bool FocusAntigravityComposer(IntPtr agyHwnd, out int cx, out int targetY, out bool foundIbeam)
    {
        cx = 720;
        targetY = 740;
        foundIbeam = false;
        RECT r;
        if (!GetWindowRect(agyHwnd, out r)) return false;

        int w = Math.Max(300, r.Right - r.Left);
        int h = Math.Max(200, r.Bottom - r.Top);
        if (cachedAgyHwnd == agyHwnd && cachedAgyW == w && cachedAgyH == h && cachedAgyY > 0
            && cachedAgyX >= r.Left && cachedAgyX <= r.Right && cachedAgyY >= r.Top && cachedAgyY <= r.Bottom)
        {
            cx = cachedAgyX;
            targetY = cachedAgyY;
            foundIbeam = true;
        }
        else
        {
            cx = r.Left + (int)(w * 0.56);
            int[] dys = new int[] { 115, 100, 130, 88, 145, 74 };
            targetY = r.Bottom - 115;
            for (int i = 0; i < dys.Length; i++)
            {
                int cy = r.Bottom - dys[i];
                SetCursorPos(cx, cy);
                Thread.Sleep(18);
                if (IsTextCursorActive())
                {
                    targetY = cy;
                    foundIbeam = true;
                    break;
                }
            }
            if (foundIbeam)
            {
                cachedAgyHwnd = agyHwnd;
                cachedAgyW = w;
                cachedAgyH = h;
                cachedAgyX = cx;
                cachedAgyY = targetY;
            }
        }
        SetCursorPos(cx, targetY);
        Thread.Sleep(10);
        mouse_event(MOUSEEVENTF_LEFTDOWN, 0, 0, 0, UIntPtr.Zero);
        mouse_event(MOUSEEVENTF_LEFTUP, 0, 0, 0, UIntPtr.Zero);
        Thread.Sleep(25);
        return true;
    }

    static string SendToAntigravityWindow(string text)
    {
        if (string.IsNullOrWhiteSpace(text)) return "ERR|Empty";
        IntPtr agyHwnd = FindAntigravityWindow();
        if (agyHwnd == IntPtr.Zero) return "ERR|AntigravityNotOpen";

        FocusAntigravityWindow(agyHwnd);
        int cx, targetY;
        bool foundIbeam;
        FocusAntigravityComposer(agyHwnd, out cx, out targetY, out foundIbeam);

        SendUnicodeText(text.Trim());
        Thread.Sleep(30);
        TapVk(0x0D);
        return "OK|" + cx + "," + targetY + "|ibeam=" + (foundIbeam ? "1" : "0");
    }

    static string SendImageToAntigravityWindow(string imgPath, string caption)
    {
        if (string.IsNullOrWhiteSpace(imgPath) || !File.Exists(imgPath)) return "ERR|FileNotFound";
        IntPtr agyHwnd = FindAntigravityWindow();
        if (agyHwnd == IntPtr.Zero) return "ERR|AntigravityNotOpen";

        Bitmap bmpCopy = null;
        try
        {
            using (var src = new Bitmap(imgPath))
            {
                bmpCopy = new Bitmap(src);
            }
        }
        catch (Exception ex)
        {
            return "ERR|ImageLoad:" + ex.Message;
        }

        bool clipOk = false;
        var done = new ManualResetEventSlim(false);
        var sta = new Thread(() =>
        {
            try
            {
                Clipboard.SetImage(bmpCopy);
                clipOk = true;
            }
            catch { clipOk = false; }
            finally
            {
                try { bmpCopy.Dispose(); } catch { }
                done.Set();
            }
        });
        sta.SetApartmentState(ApartmentState.STA);
        sta.IsBackground = true;
        sta.Start();
        done.Wait(2500);
        done.Dispose();
        if (!clipOk) return "ERR|ClipboardFailed";

        FocusAntigravityWindow(agyHwnd);
        int cx, targetY;
        bool foundIbeam;
        FocusAntigravityComposer(agyHwnd, out cx, out targetY, out foundIbeam);

        TapCombo(0x11, 0x56); // Ctrl+V
        Thread.Sleep(380);
        if (!string.IsNullOrWhiteSpace(caption))
        {
            SendUnicodeText(caption.Trim());
            Thread.Sleep(45);
        }
        TapVk(0x0D);
        return "OK|IMG";
    }

    static string SendActionToAntigravityWindow(string action)
    {
        IntPtr agyHwnd = FindAntigravityWindow();
        if (agyHwnd == IntPtr.Zero) return "ERR|AntigravityNotOpen";
        FocusAntigravityWindow(agyHwnd);
        string act = (action ?? "").Trim().ToLowerInvariant();
        if (act == "stop")
        {
            TapVk(0x1B); // Esc
            return "OK|STOP";
        }
        return "ERR|UnknownAction";
    }

    static bool IsBrowserProc(string proc)
    {
        if (string.IsNullOrEmpty(proc)) return false;
        string p = proc.ToLowerInvariant();
        return p == "chrome" || p == "msedge" || p == "brave" || p == "opera" || p == "vivaldi";
    }

    static System.Collections.Generic.List<System.Windows.Automation.AutomationElement> GetBrowserTabElements(IntPtr hWnd, int maxTabs)
    {
        var tabs = new System.Collections.Generic.List<System.Windows.Automation.AutomationElement>();
        try
        {
            var root = System.Windows.Automation.AutomationElement.FromHandle(hWnd);
            if (root == null) return tabs;
            // Only inspect native browser tab strip (never webpage DOM elements like YouTube filter chips!)
            var tabStripCond = new System.Windows.Automation.AndCondition(
                new System.Windows.Automation.PropertyCondition(
                    System.Windows.Automation.AutomationElement.ControlTypeProperty,
                    System.Windows.Automation.ControlType.Tab),
                new System.Windows.Automation.OrCondition(
                    new System.Windows.Automation.PropertyCondition(System.Windows.Automation.AutomationElement.ClassNameProperty, "TabContainer"),
                    new System.Windows.Automation.PropertyCondition(System.Windows.Automation.AutomationElement.ClassNameProperty, "TabStrip"),
                    new System.Windows.Automation.PropertyCondition(System.Windows.Automation.AutomationElement.ClassNameProperty, "BrowserTabStrip"),
                    new System.Windows.Automation.PropertyCondition(System.Windows.Automation.AutomationElement.ClassNameProperty, "EdgeTabStrip")
                ));
            var tabStrip = root.FindFirst(System.Windows.Automation.TreeScope.Descendants, tabStripCond);
            System.Windows.Automation.AutomationElementCollection found = null;
            if (tabStrip != null)
            {
                var tiCond = new System.Windows.Automation.PropertyCondition(
                    System.Windows.Automation.AutomationElement.ControlTypeProperty,
                    System.Windows.Automation.ControlType.TabItem);
                found = tabStrip.FindAll(System.Windows.Automation.TreeScope.Children, tiCond);
            }
            else
            {
                // Fallback for other Chromium builds: only TabItem whose ClassName is native "Tab"
                var nativeTabCond = new System.Windows.Automation.AndCondition(
                    new System.Windows.Automation.PropertyCondition(
                        System.Windows.Automation.AutomationElement.ControlTypeProperty,
                        System.Windows.Automation.ControlType.TabItem),
                    new System.Windows.Automation.PropertyCondition(
                        System.Windows.Automation.AutomationElement.ClassNameProperty,
                        "Tab"));
                found = root.FindAll(System.Windows.Automation.TreeScope.Descendants, nativeTabCond);
            }
            if (found == null) return tabs;
            for (int i = 0; i < found.Count && tabs.Count < maxTabs; i++)
            {
                var el = found[i];
                if (el == null) continue;
                string nm = "";
                try { nm = (el.Current.Name ?? "").Trim(); } catch { }
                if (string.IsNullOrEmpty(nm)) continue;
                tabs.Add(el);
            }
        }
        catch { }
        return tabs;
    }

    static string ListOpenWindows()
    {
        IntPtr fg = GetForegroundWindow();
        var topGroups = new System.Collections.Generic.List<System.Collections.Generic.List<string>>();
        System.Collections.Generic.List<string> activeGroup = null;
        int totalRows = 0;
        EnumWindows((hWnd, lParam) =>
        {
            try
            {
                if (!IsWindowVisible(hWnd)) return true;
                int ex = GetWindowLong(hWnd, -20);
                if ((ex & WS_EX_TOOLWINDOW) != 0) return true;
                if ((ex & 0x08000000) != 0) return true; // WS_EX_NOACTIVATE
                IntPtr owner = GetWindow(hWnd, 4); // GW_OWNER
                if (owner != IntPtr.Zero && (ex & 0x00040000) == 0) return true; // skip owned popups unless WS_EX_APPWINDOW
                if (!IsIconic(hWnd))
                {
                    RECT wr;
                    if (GetWindowRect(hWnd, out wr) && ((wr.Right - wr.Left) <= 1 || (wr.Bottom - wr.Top) <= 1))
                        return true;
                }
                int len = GetWindowTextLength(hWnd);
                if (len <= 0) return true;
                int cloaked = 0;
                try { if (DwmGetWindowAttribute(hWnd, 14, out cloaked, sizeof(int)) == 0 && cloaked != 0) return true; } catch { }
                var sb = new StringBuilder(len + 2);
                GetWindowText(hWnd, sb, sb.Capacity);
                string title = sb.ToString().Trim();
                if (string.IsNullOrEmpty(title) || title == "Program Manager") return true;
                uint pid = 0;
                GetWindowThreadProcessId(hWnd, out pid);
                string proc = "";
                try { using (var pObj = Process.GetProcessById((int)pid)) { proc = pObj.ProcessName; } } catch { }
                if (string.Equals(proc, "TextInputHost", StringComparison.OrdinalIgnoreCase)
                    || (string.Equals(proc, "ApplicationFrameHost", StringComparison.OrdinalIgnoreCase) && title == "Microsoft Store"))
                    return true;
                string titleB64 = Convert.ToBase64String(Encoding.UTF8.GetBytes(title));
                string procB64 = Convert.ToBase64String(Encoding.UTF8.GetBytes(proc));
                bool isFg = (hWnd == fg);
                string isAct = isFg ? "1" : "0";
                string isMin = IsIconic(hWnd) ? "1" : "0";
                var grp = new System.Collections.Generic.List<string>();
                grp.Add(hWnd.ToInt64() + "," + pid + "," + procB64 + "," + titleB64 + "," + isAct + "," + isMin + ",-1,0");
                totalRows++;

                if (IsBrowserProc(proc) && !IsIconic(hWnd))
                {
                    var tabEls = GetBrowserTabElements(hWnd, 6);
                    if (tabEls.Count >= 2)
                    {
                        for (int ti = 0; ti < tabEls.Count; ti++)
                        {
                            string tName = "";
                            bool tSel = false;
                            try { tName = (tabEls[ti].Current.Name ?? "").Trim(); } catch { }
                            try
                            {
                                object patObj;
                                if (tabEls[ti].TryGetCurrentPattern(System.Windows.Automation.SelectionItemPattern.Pattern, out patObj))
                                {
                                    tSel = ((System.Windows.Automation.SelectionItemPattern)patObj).Current.IsSelected;
                                }
                            }
                            catch { }
                            if (string.IsNullOrEmpty(tName)) continue;
                            // Strip trailing " - Audio playing" / " - Google Chrome" noise for crisp display
                            if (tName.Length > 72) tName = tName.Substring(0, 72);
                            string tB64 = Convert.ToBase64String(Encoding.UTF8.GetBytes(tName));
                            grp.Add(hWnd.ToInt64() + "," + pid + "," + procB64 + "," + tB64 + "," + (tSel ? "1" : "0") + ",0," + ti + "," + (tSel ? "1" : "0"));
                            totalRows++;
                        }
                    }
                }

                if (isFg && activeGroup == null) activeGroup = grp;
                else topGroups.Add(grp);
            }
            catch { }
            return totalRows < 40;
        }, IntPtr.Zero);
        var items = new System.Collections.Generic.List<string>();
        if (activeGroup != null) items.AddRange(activeGroup);
        foreach (var g in topGroups) items.AddRange(g);
        return "WINS|" + string.Join(";", items.ToArray());
    }

    static string HandleWindowAction(IntPtr hWnd, string act, int tabIdx = -1)
    {
        string a = (act ?? "").ToLowerInvariant();
        if (tabIdx >= 0 && (a == "focus" || a == "close"))
        {
            if (!IsWindow(hWnd)) return "ERR|NoWindow";
            var tabs = GetBrowserTabElements(hWnd, 12);
            if (tabIdx < tabs.Count)
            {
                var tabEl = tabs[tabIdx];
                if (a == "focus")
                {
                    HandleWindowAction(hWnd, "focus", -1);
                    Thread.Sleep(50);
                    bool selected = false;
                    try
                    {
                        object patObj;
                        if (tabEl.TryGetCurrentPattern(System.Windows.Automation.SelectionItemPattern.Pattern, out patObj))
                        {
                            var selPat = (System.Windows.Automation.SelectionItemPattern)patObj;
                            selPat.Select();
                            Thread.Sleep(30);
                            selected = selPat.Current.IsSelected;
                        }
                        else if (tabEl.TryGetCurrentPattern(System.Windows.Automation.InvokePattern.Pattern, out patObj))
                        {
                            ((System.Windows.Automation.InvokePattern)patObj).Invoke();
                            selected = true;
                        }
                    }
                    catch { }
                    if (!selected && tabIdx >= 0 && tabIdx <= 7)
                    {
                        TapCombo(0x11, (byte)(0x31 + tabIdx));
                    }
                    return "OK";
                }
                if (a == "close")
                {
                    // Focus the browser window and activate that exact tab, then send Ctrl+W (100% reliable across Chrome/Edge/Brave)
                    HandleWindowAction(hWnd, "focus", tabIdx);
                    Thread.Sleep(85);
                    TapCombo(0x11, 0x57);
                    return "OK";
                }
            }
            return a == "focus" ? HandleWindowAction(hWnd, "focus", -1) : "ERR|TabNotFound";
        }
        if (a == "close")
        {
            PostMessage(hWnd, 0x0010, IntPtr.Zero, IntPtr.Zero);
            return "OK";
        }
        if (a == "min")
        {
            ShowWindow(hWnd, 6);
            return "OK";
        }
        if (a == "max")
        {
            ShowWindow(hWnd, IsZoomed(hWnd) ? 9 : 3);
            return "OK";
        }
        if (a == "focus")
        {
            if (!IsWindow(hWnd)) return "ERR|NoWindow";
            IntPtr target = hWnd;
            if (GetWindow(hWnd, 4) != IntPtr.Zero)
            {
                IntPtr rootOwner = GetAncestor(hWnd, 3);
                if (rootOwner != IntPtr.Zero && IsWindow(rootOwner) && IsWindowVisible(rootOwner))
                {
                    target = rootOwner;
                }
            }
            if (IsIconic(target))
            {
                int restoreCmd = 9;
                try
                {
                    WINDOWPLACEMENT wp = new WINDOWPLACEMENT();
                    wp.length = Marshal.SizeOf(typeof(WINDOWPLACEMENT));
                    if (GetWindowPlacement(target, ref wp) && (wp.flags & 2) != 0) restoreCmd = 3;
                }
                catch { }
                ShowWindowAsync(target, restoreCmd);
            }
            else if (!IsWindowVisible(target))
            {
                ShowWindowAsync(target, 5);
            }

            AllowSetForegroundWindow(-1);
            IntPtr fg = GetForegroundWindow();
            uint dummy = 0;
            uint fgTid = fg != IntPtr.Zero ? GetWindowThreadProcessId(fg, out dummy) : 0;
            uint targetTid = GetWindowThreadProcessId(target, out dummy);
            uint curTid = GetCurrentThreadId();
            if (fgTid != 0 && fgTid != curTid) AttachThreadInput(curTid, fgTid, true);
            if (targetTid != 0 && targetTid != curTid) AttachThreadInput(curTid, targetTid, true);
            try
            {
                BringWindowToTop(target);
                SetForegroundWindow(target);
                if (GetForegroundWindow() != target)
                {
                    bool wasTopMost = (GetWindowLong(target, -20) & 0x00000008) != 0;
                    SetWindowPos(target, new IntPtr(-1), 0, 0, 0, 0, 0x0001 | 0x0002 | 0x0040);
                    if (!wasTopMost)
                    {
                        SetWindowPos(target, new IntPtr(-2), 0, 0, 0, 0, 0x0001 | 0x0002 | 0x0040);
                    }
                    BringWindowToTop(target);
                    SetForegroundWindow(target);
                }
            }
            finally
            {
                if (targetTid != 0 && targetTid != curTid) AttachThreadInput(curTid, targetTid, false);
                if (fgTid != 0 && fgTid != curTid) AttachThreadInput(curTid, fgTid, false);
            }
            return "OK";
        }
        return "ERR|BadAction";
    }

    static string MakeImageThumb(string filePath, int maxPx)
    {
        if (string.IsNullOrEmpty(filePath) || !File.Exists(filePath)) return "ERR|NotFound";
        try
        {
            using (var src = Image.FromFile(filePath))
            {
                int w = Math.Max(1, src.Width);
                int h = Math.Max(1, src.Height);
                double scale = Math.Min(1.0, (double)maxPx / Math.Max(w, h));
                int dw = Math.Max(1, (int)Math.Round(w * scale));
                int dh = Math.Max(1, (int)Math.Round(h * scale));
                using (var dst = new Bitmap(dw, dh, PixelFormat.Format24bppRgb))
                {
                    using (var g = Graphics.FromImage(dst))
                    {
                        g.InterpolationMode = InterpolationMode.Bilinear;
                        g.CompositingQuality = CompositingQuality.HighSpeed;
                        g.DrawImage(src, 0, 0, dw, dh);
                    }
                    using (var ms = new MemoryStream(16384))
                    {
                        using (var ep = new EncoderParameters(1))
                        using (var epParam = new EncoderParameter(System.Drawing.Imaging.Encoder.Quality, maxPx > 500 ? 78L : 66L))
                        {
                            ep.Param[0] = epParam;
                            if (jpegCodec != null) dst.Save(ms, jpegCodec, ep);
                            else dst.Save(ms, ImageFormat.Jpeg);
                        }
                        return "THUMB|" + Convert.ToBase64String(ms.GetBuffer(), 0, (int)ms.Length);
                    }
                }
            }
        }
        catch (Exception ex)
        {
            return "ERR|" + ex.Message.Replace('\n', ' ');
        }
    }

    static string ComputeFastBitmapHash(Bitmap bmp, int curX, int curY)
    {
        ulong h = 14695981039346656037UL;
        h ^= (ulong)(uint)curX; h *= 1099511628211UL;
        h ^= (ulong)(uint)curY; h *= 1099511628211UL;
        h ^= (ulong)(uint)bmp.Width; h *= 1099511628211UL;
        h ^= (ulong)(uint)bmp.Height; h *= 1099511628211UL;

        var rect = new Rectangle(0, 0, bmp.Width, bmp.Height);
        BitmapData bd = bmp.LockBits(rect, ImageLockMode.ReadOnly, PixelFormat.Format24bppRgb);
        try
        {
            int stride = Math.Abs(bd.Stride);
            int total = stride * bmp.Height;
            if (cachedHashBuf == null || cachedHashBuf.Length < total) cachedHashBuf = new byte[total];
            Marshal.Copy(bd.Scan0, cachedHashBuf, 0, total);
            // Sample all 3 BGR channels per sampled pixel so pure Red/Green/Yellow changes are NEVER missed!
            int pxStep = Math.Max(1, Math.Min(6, (total / 3) / 10000));
            int step = pxStep * 3;
            for (int i = 0; i + 2 < total; i += step)
            {
                h ^= (ulong)(cachedHashBuf[i] & 0xFC); h *= 1099511628211UL;
                h ^= (ulong)(cachedHashBuf[i + 1] & 0xFC); h *= 1099511628211UL;
                h ^= (ulong)(cachedHashBuf[i + 2] & 0xFC); h *= 1099511628211UL;
            }
        }
        finally
        {
            bmp.UnlockBits(bd);
        }
        return h.ToString("x16");
    }

    static string CaptureScreenMem(int maxW, long qual, string prevHash)
    {
        int sw = Math.Max(1, GetSystemMetrics(0));
        int sh = Math.Max(1, GetSystemMetrics(1));
        int dstW = sw > maxW ? maxW : sw;
        int dstH = Math.Max(1, (int)Math.Round(sh * ((double)dstW / sw)));

        if (cachedFullBmp == null || cachedFullW != sw || cachedFullH != sh)
        {
            if (cachedFullBmp != null) cachedFullBmp.Dispose();
            cachedFullBmp = new Bitmap(sw, sh, PixelFormat.Format24bppRgb);
            cachedFullW = sw; cachedFullH = sh;
        }

        int curX = -1, curY = -1;
        using (var g = Graphics.FromImage(cachedFullBmp))
        {
            g.CopyFromScreen(0, 0, 0, 0, new Size(sw, sh), CopyPixelOperation.SourceCopy);
            try
            {
                CURSORINFO ci = new CURSORINFO { cbSize = Marshal.SizeOf(typeof(CURSORINFO)) };
                if (GetCursorInfo(out ci) && (ci.flags & 1) != 0 && ci.hCursor != IntPtr.Zero)
                {
                    curX = ci.ptScreenPos.X;
                    curY = ci.ptScreenPos.Y;
                    int drawX = curX, drawY = curY;
                    ICONINFO ii;
                    if (GetIconInfo(ci.hCursor, out ii))
                    {
                        drawX -= ii.xHotspot;
                        drawY -= ii.yHotspot;
                        if (ii.hbmMask != IntPtr.Zero) DeleteObject(ii.hbmMask);
                        if (ii.hbmColor != IntPtr.Zero) DeleteObject(ii.hbmColor);
                    }
                    IntPtr hdc = g.GetHdc();
                    try { DrawIconEx(hdc, drawX, drawY, ci.hCursor, 0, 0, 0, IntPtr.Zero, 3); }
                    finally { g.ReleaseHdc(hdc); }
                }
            }
            catch { }
        }

        Bitmap toSave = cachedFullBmp;
        if (dstW != sw || dstH != sh)
        {
            if (cachedScaledBmp == null || cachedScaledW != dstW || cachedScaledH != dstH)
            {
                if (cachedScaledBmp != null) cachedScaledBmp.Dispose();
                cachedScaledBmp = new Bitmap(dstW, dstH, PixelFormat.Format24bppRgb);
                cachedScaledW = dstW; cachedScaledH = dstH;
            }
            toSave = cachedScaledBmp;
            using (var g2 = Graphics.FromImage(toSave))
            {
                g2.InterpolationMode = InterpolationMode.Low;
                g2.SmoothingMode = SmoothingMode.None;
                g2.CompositingQuality = CompositingQuality.HighSpeed;
                g2.PixelOffsetMode = PixelOffsetMode.HighSpeed;
                g2.DrawImage(cachedFullBmp, 0, 0, dstW, dstH);
            }
        }

        string hash = ComputeFastBitmapHash(toSave, curX, curY);
        if (!string.IsNullOrEmpty(prevHash) && prevHash == hash)
        {
            return "SAME|" + sw + "|" + sh + "|" + hash;
        }

        cachedJpegMs.SetLength(0);
        using (var ep = new EncoderParameters(1))
        using (var epParam = new EncoderParameter(System.Drawing.Imaging.Encoder.Quality, qual))
        {
            ep.Param[0] = epParam;
            if (jpegCodec != null) toSave.Save(cachedJpegMs, jpegCodec, ep);
            else toSave.Save(cachedJpegMs, ImageFormat.Jpeg);
        }
        string b64 = Convert.ToBase64String(cachedJpegMs.GetBuffer(), 0, (int)cachedJpegMs.Length);
        return "MEM|" + sw + "|" + sh + "|" + hash + "|" + b64;
    }

    static string CaptureScreen(string outPath, int maxW, long qual, string prevHash)
    {
        int sw = Math.Max(1, GetSystemMetrics(0));
        int sh = Math.Max(1, GetSystemMetrics(1));
        int dstW = sw > maxW ? maxW : sw;
        int dstH = Math.Max(1, (int)Math.Round(sh * ((double)dstW / sw)));

        int curX = -1, curY = -1;
        using (var full = new Bitmap(sw, sh, PixelFormat.Format24bppRgb))
        {
            using (var g = Graphics.FromImage(full))
            {
                g.CopyFromScreen(0, 0, 0, 0, new Size(sw, sh), CopyPixelOperation.SourceCopy);
                try
                {
                    CURSORINFO ci = new CURSORINFO { cbSize = Marshal.SizeOf(typeof(CURSORINFO)) };
                    if (GetCursorInfo(out ci) && (ci.flags & 1) != 0 && ci.hCursor != IntPtr.Zero)
                    {
                        curX = ci.ptScreenPos.X;
                        curY = ci.ptScreenPos.Y;
                        int drawX = curX, drawY = curY;
                        ICONINFO ii;
                        if (GetIconInfo(ci.hCursor, out ii))
                        {
                            drawX -= ii.xHotspot;
                            drawY -= ii.yHotspot;
                            if (ii.hbmMask != IntPtr.Zero) DeleteObject(ii.hbmMask);
                            if (ii.hbmColor != IntPtr.Zero) DeleteObject(ii.hbmColor);
                        }
                        IntPtr hdc = g.GetHdc();
                        try { DrawIconEx(hdc, drawX, drawY, ci.hCursor, 0, 0, 0, IntPtr.Zero, 3); }
                        finally { g.ReleaseHdc(hdc); }
                    }
                }
                catch { }
            }

            Bitmap toSave = full;
            bool ownScaled = false;
            if (dstW != sw || dstH != sh)
            {
                toSave = new Bitmap(dstW, dstH, PixelFormat.Format24bppRgb);
                ownScaled = true;
                using (var g2 = Graphics.FromImage(toSave))
                {
                    g2.InterpolationMode = InterpolationMode.Bilinear;
                    g2.CompositingQuality = CompositingQuality.HighSpeed;
                    g2.PixelOffsetMode = PixelOffsetMode.HighSpeed;
                    g2.DrawImage(full, 0, 0, dstW, dstH);
                }
            }
            try
            {
                string hash = ComputeFastBitmapHash(toSave, curX, curY);
                if (!string.IsNullOrEmpty(prevHash) && prevHash == hash)
                {
                    return "SAME|" + sw + "|" + sh + "|" + hash;
                }
                string dir = Path.GetDirectoryName(outPath);
                if (!string.IsNullOrEmpty(dir) && !Directory.Exists(dir)) Directory.CreateDirectory(dir);
                string tmp = outPath + ".tmp";
                using (var ep = new EncoderParameters(1))
                {
                    ep.Param[0] = new EncoderParameter(System.Drawing.Imaging.Encoder.Quality, qual);
                    if (jpegCodec != null) toSave.Save(tmp, jpegCodec, ep);
                    else toSave.Save(tmp, ImageFormat.Jpeg);
                }
                if (File.Exists(outPath)) File.Delete(outPath);
                File.Move(tmp, outPath);
                long sz = new FileInfo(outPath).Length;
                return "OK|" + sw + "|" + sh + "|" + sz + "|" + hash;
            }
            finally
            {
                if (ownScaled) toSave.Dispose();
            }
        }
    }

    static bool IsTextCursorActive()
    {
        try
        {
            CURSORINFO ci = new CURSORINFO { cbSize = Marshal.SizeOf(typeof(CURSORINFO)) };
            if (GetCursorInfo(out ci) && (ci.flags & 1) != 0 && ci.hCursor != IntPtr.Zero)
            {
                IntPtr ibeam = LoadCursor(IntPtr.Zero, 32513); // IDC_IBEAM
                if (ibeam != IntPtr.Zero && ci.hCursor == ibeam) return true;
            }
        }
        catch { }
        return false;
    }

    static bool HasTextCaretAt(int clickX, int clickY)
    {
        try
        {
            GUITHREADINFO gti = new GUITHREADINFO { cbSize = Marshal.SizeOf(typeof(GUITHREADINFO)) };
            if (GetGUIThreadInfo(0, ref gti))
            {
                bool hasCaret = (gti.hwndCaret != IntPtr.Zero && ((gti.rcCaret.Right - gti.rcCaret.Left) > 0 || (gti.rcCaret.Bottom - gti.rcCaret.Top) > 0))
                    || (gti.hwndCaret != IntPtr.Zero && (gti.flags & 0x00000001) != 0);
                if (!hasCaret) return false;
                if (clickX >= 0 && clickY >= 0)
                {
                    RECT cr;
                    if (GetWindowRect(gti.hwndCaret, out cr))
                    {
                        if (clickX < cr.Left - 24 || clickX > cr.Right + 24 || clickY < cr.Top - 24 || clickY > cr.Bottom + 24)
                            return false;
                    }
                }
                return true;
            }
        }
        catch { }
        return false;
    }

    static int uiaProbeBusy = 0;

    static bool IsNumericAutomationElement(System.Windows.Automation.AutomationElement el)
    {
        try
        {
            if (el == null) return false;
            var ct = el.Current.ControlType;
            if (ct == System.Windows.Automation.ControlType.Spinner) return true;
            object rvObj;
            if (el.TryGetCurrentPattern(System.Windows.Automation.RangeValuePattern.Pattern, out rvObj)) return true;

            string loc = (el.Current.LocalizedControlType ?? "").ToLowerInvariant();
            if (loc.Contains("spin") || loc.Contains("numeric")) return true;

            string cls = (el.Current.ClassName ?? "").ToLowerInvariant();
            if (cls.Contains("numericupdown") || cls.Contains("calc")) return true;

            string meta = ((el.Current.Name ?? "") + " " + (el.Current.AutomationId ?? "") + " " + (el.Current.HelpText ?? "")).ToLowerInvariant();
            if (meta.Length > 0)
            {
                string[] textExcludes = new string[] {
                    "chat", "message", "ask", "search", "prompt", "comment", "reply", "note",
                    "email", "mail", "url", "address", "title", "subject", "body", "description",
                    "mention", "editor", "compose", "post", "status", "name", "username", "password",
                    "\u0631\u0633\u0627\u0644\u0629", "\u0628\u062d\u062b", "\u0645\u062d\u0627\u062f\u062b\u0629", "\u0627\u0643\u062a\u0628"
                };
                for (int i = 0; i < textExcludes.Length; i++)
                {
                    if (meta.Contains(textExcludes[i])) return false;
                }
                string[] numHints = new string[] {
                    "phone", "mobile", "otp", "pin", "passcode", "zip", "postal",
                    "amount", "price", "qty", "quantity", "cvv", "card number", "salary",
                    "numeric", "\u0631\u0642\u0645 \u0627\u0644\u0647\u0627\u062a\u0641", "\u0631\u0642\u0645 \u0627\u0644\u0645\u0648\u0628\u0627\u064a\u0644",
                    "\u0631\u0645\u0632 \u0627\u0644\u062a\u062d\u0642\u0642", "\u0643\u0648\u062f \u0627\u0644\u062a\u062d\u0642\u0642",
                    "\u0627\u0644\u0633\u0639\u0631", "\u0627\u0644\u0645\u0628\u0644\u063a", "\u0627\u0644\u0643\u0645\u064a\u0629"
                };
                for (int i = 0; i < numHints.Length; i++)
                {
                    if (meta.Contains(numHints[i])) return true;
                }
            }
        }
        catch { }
        return false;
    }

    static int CheckEditableCaretAfterClick(int clickX, int clickY)
    {
        if (Interlocked.CompareExchange(ref uiaProbeBusy, 1, 0) != 0) return 0;
        int uiaResult = 0; // 2 = editable numeric, 1 = editable text, -1 = definitely not editable, 0 = unknown
        try
        {
            var done = new ManualResetEventSlim(false);
            ThreadPool.QueueUserWorkItem(_ =>
            {
                try
                {
                    var el = System.Windows.Automation.AutomationElement.FocusedElement;
                    if (el != null)
                    {
                        if (clickX >= 0 && clickY >= 0)
                        {
                            var rect = el.Current.BoundingRectangle;
                            if (!rect.IsEmpty && rect.Width > 0 && rect.Height > 0)
                            {
                                if (clickX < rect.Left - 18 || clickX > rect.Right + 18 || clickY < rect.Top - 18 || clickY > rect.Bottom + 18)
                                {
                                    Interlocked.Exchange(ref uiaResult, -1);
                                    return;
                                }
                            }
                        }
                        var ct = el.Current.ControlType;
                        if (ct == System.Windows.Automation.ControlType.Edit || ct == System.Windows.Automation.ControlType.Spinner)
                        {
                            if (!el.Current.IsEnabled)
                            {
                                Interlocked.Exchange(ref uiaResult, -1);
                            }
                            else
                            {
                                bool isReadOnly = false;
                                object vpObj;
                                if (el.TryGetCurrentPattern(System.Windows.Automation.ValuePattern.Pattern, out vpObj))
                                {
                                    var vp = (System.Windows.Automation.ValuePattern)vpObj;
                                    isReadOnly = vp.Current.IsReadOnly;
                                }
                                if (isReadOnly) Interlocked.Exchange(ref uiaResult, -1);
                                else Interlocked.Exchange(ref uiaResult, IsNumericAutomationElement(el) ? 2 : 1);
                            }
                        }
                        else if (ct == System.Windows.Automation.ControlType.Document)
                        {
                            bool writable = false;
                            object vpObj;
                            if (el.TryGetCurrentPattern(System.Windows.Automation.ValuePattern.Pattern, out vpObj))
                            {
                                var vp = (System.Windows.Automation.ValuePattern)vpObj;
                                if (!vp.Current.IsReadOnly) writable = true;
                            }
                            if (!writable)
                            {
                                object tpObj;
                                if (el.TryGetCurrentPattern(System.Windows.Automation.TextPattern.Pattern, out tpObj))
                                {
                                    var tp = (System.Windows.Automation.TextPattern)tpObj;
                                    var sel = tp.GetSelection();
                                    if (sel != null && sel.Length > 0)
                                    {
                                        object ro = sel[0].GetAttributeValue(System.Windows.Automation.TextPattern.IsReadOnlyAttribute);
                                        if (ro is bool && !(bool)ro) writable = true;
                                    }
                                }
                            }
                            Interlocked.Exchange(ref uiaResult, writable ? 1 : -1);
                        }
                        else if (ct == System.Windows.Automation.ControlType.Button ||
                                 ct == System.Windows.Automation.ControlType.Hyperlink ||
                                 ct == System.Windows.Automation.ControlType.Image ||
                                 ct == System.Windows.Automation.ControlType.ListItem ||
                                 ct == System.Windows.Automation.ControlType.MenuItem ||
                                 ct == System.Windows.Automation.ControlType.TabItem ||
                                 ct == System.Windows.Automation.ControlType.CheckBox ||
                                 ct == System.Windows.Automation.ControlType.RadioButton ||
                                 ct == System.Windows.Automation.ControlType.Text ||
                                 ct == System.Windows.Automation.ControlType.Window ||
                                 ct == System.Windows.Automation.ControlType.Pane ||
                                 ct == System.Windows.Automation.ControlType.ToolBar ||
                                 ct == System.Windows.Automation.ControlType.Group ||
                                 ct == System.Windows.Automation.ControlType.DataItem ||
                                 ct == System.Windows.Automation.ControlType.TreeItem ||
                                 ct == System.Windows.Automation.ControlType.Header ||
                                 ct == System.Windows.Automation.ControlType.TitleBar ||
                                 ct == System.Windows.Automation.ControlType.StatusBar ||
                                 ct == System.Windows.Automation.ControlType.MenuBar ||
                                 ct == System.Windows.Automation.ControlType.Table)
                        {
                            Interlocked.Exchange(ref uiaResult, -1);
                        }
                        else if (el.Current.IsKeyboardFocusable &&
                                 ct != System.Windows.Automation.ControlType.Slider &&
                                 ct != System.Windows.Automation.ControlType.ScrollBar)
                        {
                            object vpObj;
                            if (el.TryGetCurrentPattern(System.Windows.Automation.ValuePattern.Pattern, out vpObj))
                            {
                                var vp = (System.Windows.Automation.ValuePattern)vpObj;
                                if (!vp.Current.IsReadOnly) Interlocked.Exchange(ref uiaResult, IsNumericAutomationElement(el) ? 2 : 1);
                            }
                        }
                    }
                }
                catch { }
                finally
                {
                    try { done.Set(); } catch (ObjectDisposedException) { }
                    Interlocked.Exchange(ref uiaProbeBusy, 0);
                }
            });
            done.Wait(45);
            done.Dispose();
        }
        catch { Interlocked.Exchange(ref uiaProbeBusy, 0); }
        int finalRes = Interlocked.CompareExchange(ref uiaResult, 0, 0);
        if (finalRes == 2) return 2;
        if (finalRes == 1) return 1;
        if (finalRes == -1) return 0;
        return (IsTextCursorActive() && HasTextCaretAt(clickX, clickY)) ? 1 : 0;
    }

    static void SendUnicodeText(string text)
    {
        if (string.IsNullOrEmpty(text)) return;
        var list = new System.Collections.Generic.List<INPUT>(text.Length * 2);
        foreach (char ch in text)
        {
            if (ch == '\r') continue;
            if (ch == '\n')
            {
                if (list.Count > 0)
                {
                    SendInput((uint)list.Count, list.ToArray(), Marshal.SizeOf(typeof(INPUT)));
                    list.Clear();
                }
                TapVk(0x0D);
                continue;
            }
            INPUT down = new INPUT();
            down.type = INPUT_KEYBOARD;
            down.U.ki.wVk = 0;
            down.U.ki.wScan = ch;
            down.U.ki.dwFlags = KEYEVENTF_UNICODE;
            INPUT up = new INPUT();
            up.type = INPUT_KEYBOARD;
            up.U.ki.wVk = 0;
            up.U.ki.wScan = ch;
            up.U.ki.dwFlags = KEYEVENTF_UNICODE | KEYEVENTF_KEYUP;
            list.Add(down);
            list.Add(up);
        }
        if (list.Count > 0)
        {
            SendInput((uint)list.Count, list.ToArray(), Marshal.SizeOf(typeof(INPUT)));
        }
    }

    static void TapVk(byte vk)
    {
        uint ext = IsExtendedVk(vk) ? 0x0001u : 0u;
        keybd_event(vk, 0, ext, UIntPtr.Zero);
        keybd_event(vk, 0, ext | KEYEVENTF_KEYUP, UIntPtr.Zero);
    }

    static byte ResolveModVk(string name)
    {
        string low = (name ?? "").ToLowerInvariant();
        if (low.StartsWith("vk:"))
        {
            int code = 0;
            if (int.TryParse(low.Substring(3), out code) && code >= 1 && code <= 254) return (byte)code;
            return 0;
        }
        switch (low)
        {
            case "ctrl": return 0x11;
            case "alt": return 0x12;
            case "shift": return 0x10;
            case "win": return 0x5B;
            case "capslock": return 0x14;
            case "numlock": return 0x90;
            case "scrolllock": return 0x91;
            case "apps": return 0x5D;
            default: return 0;
        }
    }

    static void ReleaseAllHeldMods()
    {
        lock (heldMods)
        {
            if (heldMods.Count == 0) return;
            foreach (byte vk in heldMods)
            {
                uint ext = IsExtendedVk(vk) ? 0x0001u : 0u;
                keybd_event(vk, 0, ext | KEYEVENTF_KEYUP, UIntPtr.Zero);
            }
            heldMods.Clear();
        }
    }

    static bool IsExtendedVk(byte vk)
    {
        return vk == 0x21 || vk == 0x22 || vk == 0x23 || vk == 0x24
            || vk == 0x25 || vk == 0x26 || vk == 0x27 || vk == 0x28
            || vk == 0x2D || vk == 0x2E || vk == 0x5B || vk == 0x5C
            || (vk >= 0xAD && vk <= 0xB3);
    }

    static void TapCombo(byte modVk, byte keyVk)
    {
        uint extM = IsExtendedVk(modVk) ? 0x0001u : 0u;
        uint extK = IsExtendedVk(keyVk) ? 0x0001u : 0u;
        keybd_event(modVk, 0, extM, UIntPtr.Zero);
        keybd_event(keyVk, 0, extK, UIntPtr.Zero);
        keybd_event(keyVk, 0, extK | KEYEVENTF_KEYUP, UIntPtr.Zero);
        keybd_event(modVk, 0, extM | KEYEVENTF_KEYUP, UIntPtr.Zero);
    }

    static void SendNamedKey(string name)
    {
        switch ((name ?? "").ToLowerInvariant())
        {
            case "enter": TapVk(0x0D); break;
            case "backspace": TapVk(0x08); break;
            case "delete": TapVk(0x2E); break;
            case "tab": TapVk(0x09); break;
            case "esc": TapVk(0x1B); break;
            case "space": TapVk(0x20); break;
            case "win": TapVk(0x5B); break;
            case "up": TapVk(0x26); break;
            case "down": TapVk(0x28); break;
            case "left": TapVk(0x25); break;
            case "right": TapVk(0x27); break;
            case "f1": TapVk(0x70); break;
            case "f2": TapVk(0x71); break;
            case "f3": TapVk(0x72); break;
            case "f4": TapVk(0x73); break;
            case "f5": TapVk(0x74); break;
            case "f6": TapVk(0x75); break;
            case "f7": TapVk(0x76); break;
            case "f8": TapVk(0x77); break;
            case "f9": TapVk(0x78); break;
            case "f10": TapVk(0x79); break;
            case "f11": TapVk(0x7A); break;
            case "f12": TapVk(0x7B); break;
            case "home": TapVk(0x24); break;
            case "end": TapVk(0x23); break;
            case "pgup": TapVk(0x21); break;
            case "pgdn": TapVk(0x22); break;
            case "insert": TapVk(0x2D); break;
            case "prtsc": TapVk(0x2C); break;
            case "vol_up": TapVk(0xAF); break;
            case "vol_down": TapVk(0xAE); break;
            case "vol_mute": TapVk(0xAD); break;
            case "media_play": TapVk(0xB3); break;
            case "media_next": TapVk(0xB0); break;
            case "media_prev": TapVk(0xB1); break;
            case "alt_f4": TapCombo(0x12, 0x73); break;
            case "alt_tab": TapCombo(0x12, 0x09); break;
            case "shift_tab": TapCombo(0x10, 0x09); break;
            case "copy": TapCombo(0x11, 0x43); break;
            case "paste": TapCombo(0x11, 0x56); break;
            case "cut": TapCombo(0x11, 0x58); break;
            case "undo": TapCombo(0x11, 0x5A); break;
            case "redo": TapCombo(0x11, 0x59); break;
            case "find": TapCombo(0x11, 0x46); break;
            case "save": TapCombo(0x11, 0x53); break;
            case "close_tab": TapCombo(0x11, 0x57); break;
            case "new_tab": TapCombo(0x11, 0x54); break;
            case "select_all": TapCombo(0x11, 0x41); break;
            case "desktop": TapCombo(0x5B, 0x44); break;
            case "run_box": TapCombo(0x5B, 0x52); break;
            case "win_e": TapCombo(0x5B, 0x45); break;
            case "win_tab": TapCombo(0x5B, 0x09); break;
            case "task_mgr":
                keybd_event(0x11, 0, 0, UIntPtr.Zero);
                keybd_event(0x10, 0, 0, UIntPtr.Zero);
                TapVk(0x1B);
                keybd_event(0x10, 0, KEYEVENTF_KEYUP, UIntPtr.Zero);
                keybd_event(0x11, 0, KEYEVENTF_KEYUP, UIntPtr.Zero);
                break;
            case "browser_back": TapVk(0xA6); break;
            case "alt_left": TapCombo(0x12, 0x25); break;
        }
    }

    static string HandlePower(string mode)
    {
        string m = (mode ?? "").ToLowerInvariant();
        if (m == "lock")
        {
            SetPrivacyMode(false);
            LockWorkStation();
            return "OK";
        }
        if (m == "display_off")
        {
            SetPrivacyMode(false);
            LockWorkStation();
            ThreadPool.QueueUserWorkItem(_ =>
            {
                Thread.Sleep(450);
                IntPtr res;
                SendMessageTimeout(new IntPtr(0xFFFF), 0x0112, new IntPtr(0xF170), new IntPtr(2), 0x0002, 500, out res);
            });
            return "OK";
        }
        if (m == "wake_screen")
        {
            ThreadPool.QueueUserWorkItem(_ =>
            {
                IntPtr res;
                SendMessageTimeout(new IntPtr(0xFFFF), 0x0112, new IntPtr(0xF170), new IntPtr(-1), 0x0002, 500, out res);
            });
            mouse_event(0x0001, 1, 0, 0, UIntPtr.Zero);
            mouse_event(0x0001, -1, 0, 0, UIntPtr.Zero);
            return "OK";
        }
        if (m == "sleep")
        {
            SetPrivacyMode(false);
            ThreadPool.QueueUserWorkItem(_ =>
            {
                Thread.Sleep(350);
                SetSuspendState(false, false, false);
            });
            return "OK";
        }
        if (m == "restart")
        {
            SetPrivacyMode(false);
            Process.Start(new ProcessStartInfo("shutdown", "/r /t 2") { CreateNoWindow = true, UseShellExecute = false });
            return "OK";
        }
        if (m == "shutdown")
        {
            SetPrivacyMode(false);
            Process.Start(new ProcessStartInfo("shutdown", "/s /t 2") { CreateNoWindow = true, UseShellExecute = false });
            return "OK";
        }
        return "ERR|UnknownPower";
    }

    [ComImport, Guid("BCDE0395-E52F-467C-8E3D-C4579291692E")]
    class MMDeviceEnumeratorCom { }

    [ComImport, Guid("A95664D2-9614-4F35-A746-DE8DB63617E6"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    interface IMMDeviceEnumerator
    {
        int NotImpl1();
        [PreserveSig]
        int GetDefaultAudioEndpoint(int dataFlow, int role, out IMMDevice ppDevice);
    }

    [ComImport, Guid("D666063F-1587-4E43-81F1-B948E807363F"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    interface IMMDevice
    {
        [PreserveSig]
        int Activate(ref Guid iid, int dwClsCtx, IntPtr pActivationParams, [MarshalAs(UnmanagedType.IUnknown)] out object ppInterface);
    }

    [ComImport, Guid("5CDF2C82-841E-4546-9722-0CF74078229A"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    interface IAudioEndpointVolume
    {
        int RegisterControlChangeNotify();
        int UnregisterControlChangeNotify();
        int GetChannelCount();
        int SetMasterVolumeLevel();
        [PreserveSig]
        int SetMasterVolumeLevelScalar(float fLevel, ref Guid pguidEventContext);
        int GetMasterVolumeLevel();
        [PreserveSig]
        int GetMasterVolumeLevelScalar(out float pfLevel);
        int SetChannelVolumeLevel();
        int SetChannelVolumeLevelScalar();
        int GetChannelVolumeLevel();
        int GetChannelVolumeLevelScalar();
        [PreserveSig]
        int SetMute([MarshalAs(UnmanagedType.Bool)] bool bMute, ref Guid pguidEventContext);
        [PreserveSig]
        int GetMute([MarshalAs(UnmanagedType.Bool)] out bool pbMute);
    }

    static string GetMasterVolume()
    {
        IMMDeviceEnumerator enumerator = null;
        IMMDevice dev = null;
        IAudioEndpointVolume ep = null;
        try
        {
            enumerator = (IMMDeviceEnumerator)new MMDeviceEnumeratorCom();
            if (enumerator.GetDefaultAudioEndpoint(0, 0, out dev) != 0 || dev == null) return "ERR|NoAudio";
            Guid iid = new Guid("5CDF2C82-841E-4546-9722-0CF74078229A");
            object obj;
            if (dev.Activate(ref iid, 23, IntPtr.Zero, out obj) != 0 || obj == null) return "ERR|NoAudio";
            ep = (IAudioEndpointVolume)obj;
            float lvl = 0f;
            if (ep.GetMasterVolumeLevelScalar(out lvl) < 0) return "ERR|VolFail";
            bool muted = false;
            ep.GetMute(out muted);
            int pct = (int)Math.Round(Math.Max(0f, Math.Min(1f, lvl)) * 100f);
            return "OK|" + pct + "|" + (muted ? "1" : "0");
        }
        catch (Exception ex)
        {
            return "ERR|" + ex.Message.Replace('\n', ' ');
        }
        finally
        {
            if (ep != null) try { Marshal.ReleaseComObject(ep); } catch { }
            if (dev != null) try { Marshal.ReleaseComObject(dev); } catch { }
            if (enumerator != null) try { Marshal.ReleaseComObject(enumerator); } catch { }
        }
    }

    static string SetMasterVolume(int pct)
    {
        IMMDeviceEnumerator enumerator = null;
        IMMDevice dev = null;
        IAudioEndpointVolume ep = null;
        try
        {
            enumerator = (IMMDeviceEnumerator)new MMDeviceEnumeratorCom();
            if (enumerator.GetDefaultAudioEndpoint(0, 0, out dev) != 0 || dev == null) return "ERR|NoAudio";
            Guid iid = new Guid("5CDF2C82-841E-4546-9722-0CF74078229A");
            object obj;
            if (dev.Activate(ref iid, 23, IntPtr.Zero, out obj) != 0 || obj == null) return "ERR|NoAudio";
            ep = (IAudioEndpointVolume)obj;
            Guid ctx = Guid.Empty;
            if (pct > 0) ep.SetMute(false, ref ctx);
            float scalar = Math.Max(0f, Math.Min(1f, pct / 100f));
            if (ep.SetMasterVolumeLevelScalar(scalar, ref ctx) < 0) return "ERR|SetVolFail";
            return "OK|" + pct;
        }
        catch (Exception ex)
        {
            return "ERR|" + ex.Message.Replace('\n', ' ');
        }
        finally
        {
            if (ep != null) try { Marshal.ReleaseComObject(ep); } catch { }
            if (dev != null) try { Marshal.ReleaseComObject(dev); } catch { }
            if (enumerator != null) try { Marshal.ReleaseComObject(enumerator); } catch { }
        }
    }
}
