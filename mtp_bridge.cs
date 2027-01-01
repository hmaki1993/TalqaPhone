using System;
using System.IO;
using System.Runtime.InteropServices;
using System.Text;
using System.Threading;

class MtpBridge
{
    static dynamic shellApp;
    static string cachedDevName = "";
    static dynamic cachedRoot = null;
    static string cachedStorageName = "";
    static int cachedAtTick = 0;

    [STAThread]
    static void Main(string[] args)
    {
        Console.InputEncoding = new UTF8Encoding(false);
        Console.OutputEncoding = new UTF8Encoding(false);
        Type t = Type.GetTypeFromProgID("Shell.Application");
        if (t == null)
        {
            Console.WriteLine("{\"ok\":false,\"error\":\"No Shell.Application\"}");
            return;
        }
        shellApp = Activator.CreateInstance(t);

        string line;
        while ((line = Console.ReadLine()) != null)
        {
            string cmd = line.Trim();
            if (cmd.Length == 0) continue;
            if (cmd == "EXIT") break;
            try
            {
                if (cmd == "PING")
                {
                    cachedRoot = null;
                    Console.WriteLine(HandlePing());
                }
                else if (cmd == "RESET")
                {
                    cachedRoot = null;
                    Console.WriteLine("{\"ok\":true}");
                }
                else if (cmd.StartsWith("LIST|"))
                {
                    Console.WriteLine(HandleList(cmd.Substring(5)));
                }
                else if (cmd.StartsWith("PULL|"))
                {
                    string[] p = cmd.Split('|');
                    Console.WriteLine(p.Length >= 3 ? HandlePull(p[1], p[2]) : "{\"ok\":false}");
                }
                else if (cmd.StartsWith("PUSH|"))
                {
                    string[] p = cmd.Split('|');
                    Console.WriteLine(p.Length >= 3 ? HandlePush(p[1], p[2]) : "{\"ok\":false}");
                }
                else if (cmd.StartsWith("DELETE|"))
                {
                    Console.WriteLine(HandleDelete(cmd.Substring(7)));
                }
                else if (cmd.StartsWith("MKDIR|"))
                {
                    string[] p = cmd.Split('|');
                    Console.WriteLine(p.Length >= 3 ? HandleMkdir(p[1], p[2]) : "{\"ok\":false}");
                }
                else if (cmd.StartsWith("RENAME|"))
                {
                    string[] p = cmd.Split('|');
                    Console.WriteLine(p.Length >= 3 ? HandleRename(p[1], p[2]) : "{\"ok\":false}");
                }
                else
                {
                    Console.WriteLine("{\"ok\":false,\"error\":\"Unknown command\"}");
                }
            }
            catch (Exception ex)
            {
                cachedRoot = null;
                Console.WriteLine("{\"ok\":false,\"error\":\"" + Esc(ex.Message) + "\"}");
            }
            Console.Out.Flush();
        }
    }

    static bool FindDeviceAndRoot(out string devName, out dynamic storageFolder, out string storageName)
    {
        if (cachedRoot != null && unchecked((uint)(Environment.TickCount - cachedAtTick)) < 12000u)
        {
            try
            {
                var _ = cachedRoot.Title;
                devName = cachedDevName;
                storageFolder = cachedRoot;
                storageName = cachedStorageName;
                return true;
            }
            catch
            {
                cachedRoot = null;
            }
        }

        devName = "";
        storageFolder = null;
        storageName = "";
        try
        {
            dynamic pc = shellApp.NameSpace(17);
            if (pc == null) return false;
            dynamic items = pc.Items();
            int count = items.Count;
            for (int i = 0; i < count; i++)
            {
                dynamic item = items.Item(i);
                string path = "";
                string type = "";
                try { path = (string)item.Path; } catch { }
                try { type = (string)item.Type; } catch { }
                bool isMtp = (path != null && path.IndexOf("usb#", StringComparison.OrdinalIgnoreCase) >= 0)
                          || (type != null && (type.IndexOf("Portable", StringComparison.OrdinalIgnoreCase) >= 0
                                            || type.IndexOf("Phone", StringComparison.OrdinalIgnoreCase) >= 0
                                            || type.IndexOf("Mobile", StringComparison.OrdinalIgnoreCase) >= 0));
                if (!isMtp) continue;
                dynamic devFolder = item.GetFolder;
                if (devFolder == null) continue;
                dynamic roots = devFolder.Items();
                if (roots == null || roots.Count == 0) continue;
                dynamic chosen = roots.Item(0);
                for (int r = 0; r < roots.Count; r++)
                {
                    dynamic ri = roots.Item(r);
                    string rn = "";
                    try { rn = (string)ri.Name; } catch { }
                    if (rn.IndexOf("Internal", StringComparison.OrdinalIgnoreCase) >= 0 || rn.IndexOf("Phone", StringComparison.OrdinalIgnoreCase) >= 0)
                    {
                        chosen = ri;
                        break;
                    }
                }
                devName = (string)item.Name;
                storageName = (string)chosen.Name;
                storageFolder = chosen.GetFolder;
                if (storageFolder != null)
                {
                    cachedDevName = devName;
                    cachedRoot = storageFolder;
                    cachedStorageName = storageName;
                    cachedAtTick = Environment.TickCount;
                    return true;
                }
            }
        }
        catch { cachedRoot = null; }
        return false;
    }

    static dynamic ResolveFolder(dynamic rootFolder, string sdPath)
    {
        string rel = (sdPath ?? "").Replace('\\', '/').Trim();
        if (rel.Equals("/sdcard", StringComparison.OrdinalIgnoreCase)) rel = "";
        else if (rel.StartsWith("/sdcard/", StringComparison.OrdinalIgnoreCase)) rel = rel.Substring(8);
        else if (rel.Equals("/storage/emulated/0", StringComparison.OrdinalIgnoreCase)) rel = "";
        else if (rel.StartsWith("/storage/emulated/0/", StringComparison.OrdinalIgnoreCase)) rel = rel.Substring(20);
        rel = rel.Trim('/');
        if (rel.Length == 0) return rootFolder;

        dynamic cur = rootFolder;
        string[] segs = rel.Split(new char[] { '/' }, StringSplitOptions.RemoveEmptyEntries);
        foreach (string seg in segs)
        {
            dynamic child = null;
            try { child = cur.ParseName(seg); } catch { }
            if (child == null)
            {
                dynamic items = cur.Items();
                int cnt = items.Count;
                for (int i = 0; i < cnt; i++)
                {
                    dynamic it = items.Item(i);
                    string nm = "";
                    try { nm = (string)it.Name; } catch { }
                    if (string.Equals(nm, seg, StringComparison.OrdinalIgnoreCase))
                    {
                        child = it;
                        break;
                    }
                }
            }
            if (child == null) return null;
            cur = child.GetFolder;
            if (cur == null) return null;
        }
        return cur;
    }

    static dynamic ResolveItem(dynamic rootFolder, string sdPath, out string fileName)
    {
        fileName = "";
        string p = (sdPath ?? "").Replace('\\', '/').TrimEnd('/');
        int slash = p.LastIndexOf('/');
        if (slash < 0) return null;
        string dirPath = p.Substring(0, slash);
        fileName = p.Substring(slash + 1);
        dynamic dir = ResolveFolder(rootFolder, dirPath);
        if (dir == null) return null;
        dynamic item = null;
        try { item = dir.ParseName(fileName); } catch { }
        if (item == null)
        {
            dynamic items = dir.Items();
            int cnt = items.Count;
            for (int i = 0; i < cnt; i++)
            {
                dynamic it = items.Item(i);
                string nm = "";
                try { nm = (string)it.Name; } catch { }
                if (string.Equals(nm, fileName, StringComparison.OrdinalIgnoreCase))
                {
                    item = it;
                    break;
                }
            }
        }
        return item;
    }

    static string HandlePing()
    {
        string devName, storageName;
        dynamic root;
        if (!FindDeviceAndRoot(out devName, out root, out storageName))
            return "{\"ok\":false}";
        return "{\"ok\":true,\"name\":\"" + Esc(devName) + "\",\"storage\":\"" + Esc(storageName) + "\"}";
    }

    static string HandleList(string sdPath)
    {
        string devName, storageName;
        dynamic root;
        if (!FindDeviceAndRoot(out devName, out root, out storageName))
            return "{\"ok\":false,\"error\":\"No USB MTP phone connected\"}";

        string normDir = (sdPath ?? "/sdcard").Replace('\\', '/').TrimEnd('/');
        if (normDir.Length == 0) normDir = "/sdcard";
        dynamic folder = ResolveFolder(root, normDir);
        if (folder == null)
            return "{\"ok\":true,\"items\":[]}";

        dynamic items = folder.Items();
        int cnt = items.Count;
        var sb = new StringBuilder();
        sb.Append("{\"ok\":true,\"items\":[");
        bool first = true;
        for (int i = 0; i < cnt; i++)
        {
            dynamic it = items.Item(i);
            string name = "";
            bool isDir = false;
            long size = 0;
            long mtime = 0;
            try { name = (string)it.Name; } catch { }
            if (string.IsNullOrEmpty(name) || name.StartsWith(".")) continue;
            try { isDir = (bool)it.IsFolder; } catch { }
            if (!isDir)
            {
                try { size = Convert.ToInt64(it.Size); } catch { }
                if (size == 0)
                {
                    try
                    {
                        object sObj = it.ExtendedProperty("System.Size");
                        if (sObj != null) size = Convert.ToInt64(sObj);
                    }
                    catch { }
                }
            }
            try
            {
                DateTime dt = (DateTime)it.ModifyDate;
                if (dt.Year > 1971)
                    mtime = (long)(dt.ToUniversalTime() - new DateTime(1970, 1, 1, 0, 0, 0, DateTimeKind.Utc)).TotalSeconds;
            }
            catch { }

            if (!first) sb.Append(',');
            first = false;
            string fullSd = normDir + "/" + name;
            sb.Append("{\"name\":\"").Append(Esc(name))
              .Append("\",\"path\":\"").Append(Esc(fullSd))
              .Append("\",\"isDir\":").Append(isDir ? "true" : "false")
              .Append(",\"size\":").Append(size)
              .Append(",\"mtime\":").Append(mtime)
              .Append('}');
        }
        sb.Append("]}");
        return sb.ToString();
    }

    static string HandlePull(string sdPath, string localDst)
    {
        string devName, storageName;
        dynamic root;
        if (!FindDeviceAndRoot(out devName, out root, out storageName))
            return "{\"ok\":false,\"error\":\"No USB MTP phone\"}";

        string fileName;
        dynamic item = ResolveItem(root, sdPath, out fileName);
        if (item == null) return "{\"ok\":false,\"error\":\"File not found\"}";

        string tmpDir = Path.Combine(Path.GetTempPath(), "talqa_mtp_" + Guid.NewGuid().ToString("N").Substring(0, 10));
        Directory.CreateDirectory(tmpDir);
        try
        {
            dynamic dstFolder = shellApp.NameSpace(tmpDir);
            dstFolder.CopyHere(item, 4 | 16 | 1024);

            string copied = Path.Combine(tmpDir, fileName);
            for (int w = 0; w < 1200; w++)
            {
                if (File.Exists(copied))
                {
                    try
                    {
                        using (var fs = new FileStream(copied, FileMode.Open, FileAccess.Read, FileShare.None)) { break; }
                    }
                    catch { }
                }
                Thread.Sleep(50);
            }
            if (!File.Exists(copied))
            {
                string[] any = Directory.GetFiles(tmpDir);
                if (any.Length > 0) copied = any[0];
            }
            if (!File.Exists(copied)) return "{\"ok\":false,\"error\":\"MTP copy timeout\"}";

            string parent = Path.GetDirectoryName(localDst);
            if (!string.IsNullOrEmpty(parent)) Directory.CreateDirectory(parent);
            if (File.Exists(localDst)) File.Delete(localDst);
            File.Move(copied, localDst);
            return "{\"ok\":true}";
        }
        finally
        {
            if (item != null) { try { Marshal.ReleaseComObject(item); } catch { } }
            try { Directory.Delete(tmpDir, true); } catch { }
        }
    }

    static string HandlePush(string localSrc, string sdDir)
    {
        if (!File.Exists(localSrc)) return "{\"ok\":false,\"error\":\"Source missing\"}";
        string devName, storageName;
        dynamic root;
        if (!FindDeviceAndRoot(out devName, out root, out storageName))
            return "{\"ok\":false,\"error\":\"No USB MTP phone\"}";
        dynamic folder = ResolveFolder(root, sdDir);
        if (folder == null) return "{\"ok\":false,\"error\":\"Target folder missing\"}";
        string fname = Path.GetFileName(localSrc);
        long expectedSize = new FileInfo(localSrc).Length;

        bool existedBefore = false;
        DateTime oldMtime = DateTime.MinValue;
        try
        {
            dynamic existing = folder.ParseName(fname);
            if (existing != null)
            {
                existedBefore = true;
                try { oldMtime = (DateTime)existing.ModifyDate; } catch { }
            }
        }
        catch { }

        folder.CopyHere(localSrc, 4 | 16 | 1024);
        long prevSeenSize = -1;
        int stableCount = 0;
        bool confirmed = false;
        for (int w = 0; w < 600; w++)
        {
            Thread.Sleep(100);
            try
            {
                dynamic item = folder.ParseName(fname);
                if (item != null)
                {
                    long sz = 0;
                    try { sz = Convert.ToInt64(item.Size); } catch { }
                    if (sz == 0 && expectedSize > 0)
                    {
                        try { sz = Convert.ToInt64(item.ExtendedProperty("System.Size")); } catch { }
                    }
                    if (existedBefore)
                    {
                        DateTime newMtime = DateTime.MinValue;
                        try { newMtime = (DateTime)item.ModifyDate; } catch { }
                        if (newMtime > oldMtime && sz >= expectedSize) { confirmed = true; break; }
                        if (w >= 4 && sz == expectedSize && sz == prevSeenSize)
                        {
                            if (++stableCount >= 3) { confirmed = true; break; }
                        }
                        else stableCount = 0;
                        prevSeenSize = sz;
                    }
                    else if (sz >= expectedSize || expectedSize == 0)
                    {
                        confirmed = true;
                        break;
                    }
                }
            }
            catch { }
        }
        return confirmed ? "{\"ok\":true}" : "{\"ok\":false,\"error\":\"timeout\"}";
    }

    static string HandleRename(string sdPath, string newName)
    {
        if (string.IsNullOrWhiteSpace(newName)) return "{\"ok\":false,\"error\":\"Invalid name\"}";
        string devName, storageName;
        dynamic root;
        if (!FindDeviceAndRoot(out devName, out root, out storageName))
            return "{\"ok\":false,\"error\":\"No USB MTP phone\"}";
        string fn;
        dynamic item = ResolveItem(root, sdPath, out fn);
        if (item == null) return "{\"ok\":false,\"error\":\"Not found\"}";
        item.Name = newName.Trim();
        return "{\"ok\":true}";
    }

    static string HandleDelete(string sdPath)
    {
        string devName, storageName;
        dynamic root;
        if (!FindDeviceAndRoot(out devName, out root, out storageName))
            return "{\"ok\":false,\"error\":\"No USB MTP phone\"}";
        string fn;
        dynamic item = ResolveItem(root, sdPath, out fn);
        if (item == null) return "{\"ok\":false,\"error\":\"Not found\"}";
        item.InvokeVerb("delete");
        return "{\"ok\":true}";
    }

    static string HandleMkdir(string sdDir, string name)
    {
        string devName, storageName;
        dynamic root;
        if (!FindDeviceAndRoot(out devName, out root, out storageName))
            return "{\"ok\":false,\"error\":\"No USB MTP phone\"}";
        dynamic folder = ResolveFolder(root, sdDir);
        if (folder == null) return "{\"ok\":false,\"error\":\"Folder missing\"}";
        folder.NewFolder(name);
        return "{\"ok\":true}";
    }

    static string Esc(string s)
    {
        if (s == null) return "";
        var sb = new StringBuilder(s.Length + 8);
        foreach (char c in s)
        {
            if (c == '\\') sb.Append("\\\\");
            else if (c == '"') sb.Append("\\\"");
            else if (c == '\n') sb.Append("\\n");
            else if (c == '\r') sb.Append("\\r");
            else if (c == '\t') sb.Append("\\t");
            else if (c < 32) sb.Append("\\u" + ((int)c).ToString("x4"));
            else sb.Append(c);
        }
        return sb.ToString();
    }
}
