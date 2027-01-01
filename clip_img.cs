using System;
using System.Collections.Specialized;
using System.Drawing;
using System.Drawing.Drawing2D;
using System.Drawing.Imaging;
using System.IO;
using System.Runtime.InteropServices;
using System.Text;
using System.Threading;
using System.Windows.Forms;

class ClipImgDaemon
{
    [StructLayout(LayoutKind.Sequential)]
    struct POINT { public int X; public int Y; }

    [DllImport("user32.dll")] static extern bool GetCursorPos(out POINT lpPoint);
    [DllImport("user32.dll")] static extern IntPtr WindowFromPoint(POINT Point);
    [DllImport("user32.dll")] static extern IntPtr GetAncestor(IntPtr hwnd, uint gaFlags);
    [DllImport("user32.dll", CharSet = CharSet.Auto)] static extern int GetClassName(IntPtr hWnd, StringBuilder lpClassName, int nMaxCount);
    [DllImport("user32.dll")] static extern bool SetForegroundWindow(IntPtr hWnd);
    [DllImport("user32.dll")] static extern void keybd_event(byte bVk, byte bScan, uint dwFlags, UIntPtr dwExtraInfo);
    [DllImport("user32.dll", SetLastError = true)] static extern bool OpenClipboard(IntPtr hWndNewOwner);
    [DllImport("user32.dll", SetLastError = true)] static extern bool CloseClipboard();
    [DllImport("user32.dll", SetLastError = true)] static extern bool EmptyClipboard();
    [DllImport("user32.dll", SetLastError = true)] static extern IntPtr SetClipboardData(uint uFormat, IntPtr hMem);
    [DllImport("user32.dll")] static extern IntPtr GetClipboardData(uint uFormat);
    [DllImport("user32.dll")] static extern bool IsClipboardFormatAvailable(uint format);
    [DllImport("user32.dll", SetLastError = true)] static extern bool AddClipboardFormatListener(IntPtr hwnd);
    [DllImport("user32.dll", SetLastError = true)] static extern bool RemoveClipboardFormatListener(IntPtr hwnd);
    [DllImport("kernel32.dll")] static extern IntPtr GlobalAlloc(uint uFlags, UIntPtr dwBytes);
    [DllImport("kernel32.dll")] static extern IntPtr GlobalLock(IntPtr hMem);
    [DllImport("kernel32.dll")] static extern bool GlobalUnlock(IntPtr hMem);
    [DllImport("kernel32.dll")] static extern IntPtr GlobalFree(IntPtr hMem);

    const uint CF_UNICODETEXT = 13;
    const uint GMEM_MOVEABLE = 0x0002;
    const int WM_CLIPBOARDUPDATE = 0x031D;

    private static ImageCodecInfo jpegCodec;
    private static EncoderParameters jpegParams;
    private static readonly object stdoutLock = new object();
    private static dynamic cachedShellApp = null;
    private static string lastSavedImgHash = "";

    static void InitJpeg()
    {
        foreach (var c in ImageCodecInfo.GetImageEncoders())
            if (c.MimeType == "image/jpeg") { jpegCodec = c; break; }
        jpegParams = new EncoderParameters(1);
        jpegParams.Param[0] = new EncoderParameter(System.Drawing.Imaging.Encoder.Quality, 80L);
    }

    static void WriteOut(string line)
    {
        lock (stdoutLock)
        {
            Console.WriteLine(line);
            Console.Out.Flush();
        }
    }

    class ClipListenerForm : Form
    {
        private int lastEventTicks = 0;

        public ClipListenerForm()
        {
            ShowInTaskbar = false;
            WindowState = FormWindowState.Minimized;
            FormBorderStyle = FormBorderStyle.None;
            Size = new Size(1, 1);
            Opacity = 0;
        }

        protected override CreateParams CreateParams
        {
            get
            {
                var cp = base.CreateParams;
                cp.ExStyle |= 0x00000080; // WS_EX_TOOLWINDOW
                return cp;
            }
        }

        protected override void SetVisibleCore(bool value)
        {
            if (!IsHandleCreated) CreateHandle();
            base.SetVisibleCore(false);
        }

        protected override void OnHandleCreated(EventArgs e)
        {
            base.OnHandleCreated(e);
            try { AddClipboardFormatListener(Handle); } catch { }
        }

        protected override void OnHandleDestroyed(EventArgs e)
        {
            try { RemoveClipboardFormatListener(Handle); } catch { }
            base.OnHandleDestroyed(e);
        }

        protected override void WndProc(ref Message m)
        {
            if (m.Msg == WM_CLIPBOARDUPDATE)
            {
                int now = Environment.TickCount;
                if (unchecked((uint)(now - lastEventTicks)) >= 60u)
                {
                    lastEventTicks = now;
                    WriteOut("EVENT|CLIP_CHANGED");
                }
            }
            base.WndProc(ref m);
        }
    }

    [STAThread]
    static void Main(string[] args)
    {
        Console.InputEncoding = new UTF8Encoding(false);
        Console.OutputEncoding = new UTF8Encoding(false);
        InitJpeg();

        bool resizeOnly = false;
        foreach (string a in args)
        {
            if (a.Equals("--resize-only", StringComparison.OrdinalIgnoreCase)) resizeOnly = true;
        }

        if (!resizeOnly && args.Length >= 1 && File.Exists(args[0]))
        {
            CopyFile(args[0]);
            return;
        }

        try { using (var b = new Bitmap(1, 1)) { } } catch { }

        if (resizeOnly)
        {
            RunCommandLoop(null);
            return;
        }

        var listener = new ClipListenerForm();
        IntPtr _unused = listener.Handle; // Ensure handle & AddClipboardFormatListener are active immediately

        Thread readerThread = new Thread(() =>
        {
            RunCommandLoop(listener);
            try { if (!listener.IsDisposed) listener.BeginInvoke((Action)(() => Application.ExitThread())); } catch { }
        });
        readerThread.IsBackground = true;
        readerThread.Start();

        Application.Run();
    }

    static void RunCommandLoop(Control staHost)
    {
        string line;
        while ((line = Console.ReadLine()) != null)
        {
            string p = line.Trim();
            if (p.Length == 0) continue;
            if (p == "EXIT") break;

            if (p.StartsWith("THUMB|"))
            {
                string[] parts = p.Split('|');
                int maxDim = 260;
                if (parts.Length >= 4) int.TryParse(parts[3], out maxDim);
                bool ok = parts.Length >= 3 && MakeThumb(parts[1], parts[2], maxDim > 0 ? maxDim : 260);
                WriteOut(ok ? "OK" : "ERR");
                continue;
            }
            if (p.StartsWith("RESIZE|"))
            {
                string[] parts = p.Split('|');
                int maxDim = 260;
                if (parts.Length >= 4) int.TryParse(parts[3], out maxDim);
                bool ok = parts.Length >= 3 && MakeThumb(parts[1], parts[2], maxDim > 0 ? maxDim : 260);
                WriteOut(ok ? "OK" : "ERR");
                continue;
            }

            if (staHost == null)
            {
                WriteOut("ERR");
                continue;
            }

            string resp = "ERR";
            try
            {
                resp = (string)staHost.Invoke(new Func<string>(() => ExecuteStaCommand(p, staHost)));
            }
            catch { resp = "ERR"; }
            WriteOut(resp);
        }
    }

    static string ExecuteStaCommand(string p, Control staHost)
    {
        if (p.StartsWith("FILES|"))
        {
            string[] parts = p.Substring(6).Split('|');
            return CopyFiles(parts) ? "OK" : "ERR";
        }
        if (p == "DROP_TARGET")
        {
            return DetectDropTarget();
        }
        if (p.StartsWith("SEND_PASTE|"))
        {
            long hwndVal = 0;
            long.TryParse(p.Substring(11).Trim(), out hwndVal);
            return SendPasteToWindow(new IntPtr(hwndVal)) ? "OK" : "ERR";
        }
        if (p == "GET_TEXT")
        {
            return GetClipTextB64();
        }
        if (p.StartsWith("SET_TEXT|"))
        {
            return SetClipTextB64(p.Substring(9), staHost != null ? staHost.Handle : IntPtr.Zero) ? "OK" : "ERR";
        }
        if (p.StartsWith("GET_IMG|"))
        {
            return GetClipImageHashAndSave(p.Substring(8).Trim());
        }
        return CopyFile(p) ? "OK" : "ERR";
    }

    static bool MakeThumb(string srcPath, string dstPath, int maxDim)
    {
        try
        {
            if (!File.Exists(srcPath)) return false;
            using (var fs = new FileStream(srcPath, FileMode.Open, FileAccess.Read, FileShare.ReadWrite))
            using (var img = Image.FromStream(fs, false, false))
            {
                try
                {
                    if (Array.IndexOf(img.PropertyIdList, 0x0112) >= 0)
                    {
                        int ori = img.GetPropertyItem(0x0112).Value[0];
                        if (ori == 3) img.RotateFlip(RotateFlipType.Rotate180FlipNone);
                        else if (ori == 6) img.RotateFlip(RotateFlipType.Rotate90FlipNone);
                        else if (ori == 8) img.RotateFlip(RotateFlipType.Rotate270FlipNone);
                    }
                }
                catch { }

                int w = img.Width, h = img.Height;
                double scale = Math.Min(1.0, (double)maxDim / Math.Max(w, h));
                int nw = Math.Max(1, (int)(w * scale));
                int nh = Math.Max(1, (int)(h * scale));

                using (var bmp = new Bitmap(nw, nh))
                using (var g = Graphics.FromImage(bmp))
                {
                    g.InterpolationMode = InterpolationMode.Bilinear;
                    g.CompositingQuality = CompositingQuality.HighSpeed;
                    g.SmoothingMode = SmoothingMode.HighSpeed;
                    g.DrawImage(img, 0, 0, nw, nh);

                    string tmp = dstPath + ".tmp";
                    if (jpegCodec != null) bmp.Save(tmp, jpegCodec, jpegParams);
                    else bmp.Save(tmp, ImageFormat.Jpeg);
                    if (File.Exists(dstPath)) File.Delete(dstPath);
                    File.Move(tmp, dstPath);
                }
            }
            return File.Exists(dstPath);
        }
        catch
        {
            return false;
        }
    }

    static bool CopyFile(string path)
    {
        for (int attempt = 0; attempt < 3; attempt++)
        {
            try
            {
                if (!File.Exists(path)) return false;
                var data = new DataObject();
                var sc = new StringCollection();
                sc.Add(path);
                data.SetFileDropList(sc);
                try
                {
                    using (var fs = new FileStream(path, FileMode.Open, FileAccess.Read, FileShare.ReadWrite))
                    using (var img = Image.FromStream(fs))
                    using (var bmp = new Bitmap(img))
                    {
                        data.SetImage(bmp);
                        Clipboard.SetDataObject(data, true);
                        return true;
                    }
                }
                catch
                {
                    // Fallback for WebP or non-GDI+ image formats: still place file on clipboard
                    Clipboard.SetFileDropList(sc);
                    return true;
                }
            }
            catch { Thread.Sleep(35); }
        }
        return false;
    }

    static bool CopyFiles(string[] paths)
    {
        var sc = new StringCollection();
        foreach (string raw in paths)
        {
            string p = raw.Trim();
            if (p.Length > 0 && (File.Exists(p) || Directory.Exists(p))) sc.Add(p);
        }
        if (sc.Count == 0) return false;
        for (int attempt = 0; attempt < 3; attempt++)
        {
            try
            {
                Clipboard.SetFileDropList(sc);
                return true;
            }
            catch { Thread.Sleep(35); }
        }
        return false;
    }

    static string GetWinClass(IntPtr h)
    {
        if (h == IntPtr.Zero) return "";
        var sb = new StringBuilder(256);
        GetClassName(h, sb, sb.Capacity);
        return sb.ToString();
    }

    static dynamic GetShellApp()
    {
        if (cachedShellApp == null)
        {
            Type shellType = Type.GetTypeFromProgID("Shell.Application");
            if (shellType != null) cachedShellApp = Activator.CreateInstance(shellType);
        }
        return cachedShellApp;
    }

    static string DetectDropTarget()
    {
        try
        {
            POINT pt;
            if (!GetCursorPos(out pt)) return "NONE";
            IntPtr h = WindowFromPoint(pt);
            if (h == IntPtr.Zero) return "NONE";
            IntPtr root = GetAncestor(h, 2);
            if (root == IntPtr.Zero) root = h;

            string cls = GetWinClass(h);
            string rootCls = GetWinClass(root);

            if (rootCls == "Progman" || rootCls == "WorkerW" || cls == "SHELLDLL_DefView" ||
                (cls == "SysListView32" && (rootCls == "Progman" || rootCls == "WorkerW")))
            {
                return "DESKTOP|" + Environment.GetFolderPath(Environment.SpecialFolder.DesktopDirectory);
            }

            if (rootCls == "CabinetWClass" || rootCls == "ExploreWClass")
            {
                for (int pass = 0; pass < 2; pass++)
                {
                    dynamic wins = null;
                    try
                    {
                        dynamic shell = GetShellApp();
                        if (shell == null) break;
                        wins = shell.Windows();
                        int count = wins.Count;
                        long rootInt = root.ToInt64();
                        for (int i = 0; i < count; i++)
                        {
                            dynamic w = null;
                            try
                            {
                                w = wins.Item(i);
                                if (w != null && (long)w.HWND == rootInt)
                                {
                                    string loc = w.LocationURL;
                                    if (!string.IsNullOrEmpty(loc) && loc.StartsWith("file:///", StringComparison.OrdinalIgnoreCase))
                                    {
                                        string dirPath = new Uri(loc).LocalPath;
                                        if (Directory.Exists(dirPath)) return "FOLDER|" + dirPath;
                                    }
                                }
                            }
                            catch { }
                            finally
                            {
                                if (w != null && Marshal.IsComObject(w)) try { Marshal.ReleaseComObject(w); } catch { }
                            }
                        }
                        break;
                    }
                    catch { cachedShellApp = null; }
                    finally
                    {
                        if (wins != null && Marshal.IsComObject(wins)) try { Marshal.ReleaseComObject(wins); } catch { }
                    }
                }
            }

            return "PASTE|" + root.ToInt64().ToString();
        }
        catch
        {
            return "NONE";
        }
    }

    static string HashBitmapFast(Bitmap bmp)
    {
        int w = bmp.Width, h = bmp.Height;
        long sig = ((long)w << 24) ^ ((long)h << 8);
        var rect = new Rectangle(0, 0, w, h);
        BitmapData bd = bmp.LockBits(rect, ImageLockMode.ReadOnly, PixelFormat.Format32bppArgb);
        try
        {
            int stride = bd.Stride;
            int stepX = Math.Max(1, w / 8);
            int stepY = Math.Max(1, h / 8);
            IntPtr basePtr = bd.Scan0;
            for (int y = 0; y < h; y += stepY)
            {
                int rowOff = y * stride;
                for (int x = 0; x < w; x += stepX)
                {
                    int argb = Marshal.ReadInt32(basePtr, rowOff + (x * 4));
                    sig = unchecked(sig * 31L + argb);
                }
            }
        }
        finally
        {
            bmp.UnlockBits(bd);
        }
        return w + "x" + h + "_" + sig.ToString("X");
    }

    static bool IsSupportedImageFile(string path)
    {
        if (string.IsNullOrEmpty(path) || !File.Exists(path)) return false;
        string low = path.ToLowerInvariant();
        if (low.Contains("talqaphonecache\\clip_files") || low.Contains("talqaphonecache/clip_files")) return false;
        return low.EndsWith(".jpg") || low.EndsWith(".jpeg") || low.EndsWith(".png")
            || low.EndsWith(".bmp") || low.EndsWith(".gif") || low.EndsWith(".webp");
    }

    static string GetClipImageHashAndSave(string outPath)
    {
        for (int attempt = 0; attempt < 3; attempt++)
        {
            try
            {
                if (Clipboard.ContainsImage())
                {
                    using (var img = Clipboard.GetImage())
                    {
                        if (img == null) { Thread.Sleep(35); continue; }
                        Bitmap bmp = img as Bitmap;
                        bool ownBmp = false;
                        if (bmp == null)
                        {
                            bmp = new Bitmap(img);
                            ownBmp = true;
                        }
                        try
                        {
                            string hash = HashBitmapFast(bmp);
                            if (hash == lastSavedImgHash && (string.IsNullOrEmpty(outPath) || File.Exists(outPath))) return "SAME|" + hash;
                            if (!string.IsNullOrEmpty(outPath))
                            {
                                string tmp = outPath + ".tmp";
                                if (outPath.EndsWith(".jpg", StringComparison.OrdinalIgnoreCase) && jpegCodec != null)
                                    bmp.Save(tmp, jpegCodec, jpegParams);
                                else
                                    bmp.Save(tmp, ImageFormat.Png);
                                if (File.Exists(outPath)) File.Delete(outPath);
                                File.Move(tmp, outPath);
                            }
                            lastSavedImgHash = hash;
                            return "IMG|" + hash;
                        }
                        finally
                        {
                            if (ownBmp && bmp != null) bmp.Dispose();
                        }
                    }
                }
                // Also support Ctrl+C on an image file in Windows Explorer / Desktop!
                if (Clipboard.ContainsFileDropList())
                {
                    var files = Clipboard.GetFileDropList();
                    if (files != null && files.Count > 0)
                    {
                        string firstImg = null;
                        for (int i = 0; i < files.Count; i++)
                        {
                            if (IsSupportedImageFile(files[i])) { firstImg = files[i]; break; }
                        }
                        if (firstImg != null)
                        {
                            var fi = new FileInfo(firstImg);
                            if (fi.Exists && fi.Length > 200 && fi.Length <= 20L * 1024L * 1024L)
                            {
                                string hash = "FILE_" + fi.Length + "_" + fi.LastWriteTimeUtc.Ticks.ToString("X") + "_" + (firstImg.GetHashCode() & 0xFFFF).ToString("X");
                                if (hash == lastSavedImgHash && (string.IsNullOrEmpty(outPath) || File.Exists(outPath))) return "SAME|" + hash;
                                if (!string.IsNullOrEmpty(outPath))
                                {
                                    string tmp = outPath + ".tmp";
                                    string low = firstImg.ToLowerInvariant();
                                    if (low.EndsWith(".jpg") || low.EndsWith(".jpeg"))
                                    {
                                        File.Copy(firstImg, tmp, true);
                                    }
                                    else if (low.EndsWith(".webp"))
                                    {
                                        return "NONE";
                                    }
                                    else
                                    {
                                        using (var fs = new FileStream(firstImg, FileMode.Open, FileAccess.Read, FileShare.ReadWrite))
                                        using (var srcImg = Image.FromStream(fs, false, false))
                                        {
                                            if (outPath.EndsWith(".jpg", StringComparison.OrdinalIgnoreCase) && jpegCodec != null)
                                                srcImg.Save(tmp, jpegCodec, jpegParams);
                                            else
                                                srcImg.Save(tmp, ImageFormat.Png);
                                        }
                                    }
                                    if (File.Exists(outPath)) File.Delete(outPath);
                                    File.Move(tmp, outPath);
                                }
                                lastSavedImgHash = hash;
                                return "IMG|" + hash;
                            }
                        }
                    }
                }
                return "NONE";
            }
            catch { Thread.Sleep(35); }
        }
        return "NONE";
    }

    static string GetClipTextB64()
    {
        for (int attempt = 0; attempt < 3; attempt++)
        {
            try
            {
                if (!IsClipboardFormatAvailable(CF_UNICODETEXT)) return "EMPTY";
                if (OpenClipboard(IntPtr.Zero))
                {
                    try
                    {
                        IntPtr hData = GetClipboardData(CF_UNICODETEXT);
                        if (hData != IntPtr.Zero)
                        {
                            IntPtr ptr = GlobalLock(hData);
                            if (ptr != IntPtr.Zero)
                            {
                                try
                                {
                                    string txt = Marshal.PtrToStringUni(ptr);
                                    if (string.IsNullOrEmpty(txt) || txt.Length > 65536) return "EMPTY";
                                    return "TEXT|" + Convert.ToBase64String(Encoding.UTF8.GetBytes(txt));
                                }
                                finally { GlobalUnlock(hData); }
                            }
                        }
                    }
                    finally { CloseClipboard(); }
                }
            }
            catch { }
            Thread.Sleep(25);
        }
        try
        {
            if (Clipboard.ContainsText())
            {
                string txt = Clipboard.GetText();
                if (!string.IsNullOrEmpty(txt) && txt.Length <= 65536)
                    return "TEXT|" + Convert.ToBase64String(Encoding.UTF8.GetBytes(txt));
            }
        }
        catch { }
        return "EMPTY";
    }

    static bool SetClipTextB64(string b64, IntPtr ownerHwnd)
    {
        try
        {
            string txt = Encoding.UTF8.GetString(Convert.FromBase64String(b64.Trim()));
            if (string.IsNullOrEmpty(txt)) return false;
            byte[] bytes = Encoding.Unicode.GetBytes(txt + "\0");
            for (int attempt = 0; attempt < 4; attempt++)
            {
                if (OpenClipboard(ownerHwnd))
                {
                    try
                    {
                        EmptyClipboard();
                        IntPtr hGlobal = GlobalAlloc(GMEM_MOVEABLE, (UIntPtr)bytes.Length);
                        if (hGlobal != IntPtr.Zero)
                        {
                            IntPtr target = GlobalLock(hGlobal);
                            if (target != IntPtr.Zero)
                            {
                                Marshal.Copy(bytes, 0, target, bytes.Length);
                                GlobalUnlock(hGlobal);
                                if (SetClipboardData(CF_UNICODETEXT, hGlobal) != IntPtr.Zero)
                                    return true;
                            }
                            GlobalFree(hGlobal);
                        }
                    }
                    finally { CloseClipboard(); }
                }
                Thread.Sleep(35);
            }
        }
        catch { }
        return false;
    }

    static bool SendPasteToWindow(IntPtr hwnd)
    {
        try
        {
            if (hwnd != IntPtr.Zero) SetForegroundWindow(hwnd);
            Thread.Sleep(80);
            const byte VK_CONTROL = 0x11;
            const byte VK_V = 0x56;
            const uint KEYEVENTF_KEYUP = 0x0002;
            keybd_event(VK_CONTROL, 0, 0, UIntPtr.Zero);
            keybd_event(VK_V, 0, 0, UIntPtr.Zero);
            Thread.Sleep(25);
            keybd_event(VK_V, 0, KEYEVENTF_KEYUP, UIntPtr.Zero);
            keybd_event(VK_CONTROL, 0, KEYEVENTF_KEYUP, UIntPtr.Zero);
            return true;
        }
        catch
        {
            return false;
        }
    }
}
