using System;
using System.Collections.Generic;
using System.IO;
using System.Runtime.InteropServices;
using System.Runtime.InteropServices.ComTypes;
using System.Text;

class WpdUsbDaemon
{
    // ==================== NATIVE WPD COM INTEROP (ZERO EXTERNAL DLLS) ====================
    [StructLayout(LayoutKind.Sequential, Pack = 4)]
    struct PROPERTYKEY
    {
        public Guid fmtid;
        public uint pid;
        public PROPERTYKEY(string guid, uint pid) { this.fmtid = new Guid(guid); this.pid = pid; }
    }

    [StructLayout(LayoutKind.Explicit)]
    struct PROPVARIANT
    {
        [FieldOffset(0)] public ushort vt;
        [FieldOffset(8)] public IntPtr ptrVal;
        [FieldOffset(8)] public ulong ulongVal;
        [FieldOffset(8)] public uint uintVal;
        [FieldOffset(16)] public IntPtr pad;
    }

    [DllImport("ole32.dll")]
    static extern int PropVariantClear(ref PROPVARIANT pvar);

    static readonly PROPERTYKEY WPD_OBJECT_NAME = new PROPERTYKEY("EF6B490D-5CD8-437A-AFFC-DA8B60EE4A3C", 4);
    static readonly PROPERTYKEY WPD_OBJECT_ORIGINAL_FILE_NAME = new PROPERTYKEY("EF6B490D-5CD8-437A-AFFC-DA8B60EE4A3C", 12);
    static readonly PROPERTYKEY WPD_OBJECT_CONTENT_TYPE = new PROPERTYKEY("EF6B490D-5CD8-437A-AFFC-DA8B60EE4A3C", 7);
    static readonly PROPERTYKEY WPD_OBJECT_SIZE = new PROPERTYKEY("EF6B490D-5CD8-437A-AFFC-DA8B60EE4A3C", 11);
    static readonly PROPERTYKEY WPD_RESOURCE_DEFAULT = new PROPERTYKEY("E81E79BE-34F0-41BF-B53F-F1A06AE87842", 0);
    static readonly PROPERTYKEY WPD_CLIENT_NAME = new PROPERTYKEY("204D9F0C-2292-4080-9F42-40664E70F859", 2);
    static readonly PROPERTYKEY WPD_CLIENT_MAJOR_VERSION = new PROPERTYKEY("204D9F0C-2292-4080-9F42-40664E70F859", 3);
    static readonly PROPERTYKEY WPD_CLIENT_MINOR_VERSION = new PROPERTYKEY("204D9F0C-2292-4080-9F42-40664E70F859", 4);
    static readonly PROPERTYKEY WPD_CLIENT_REVISION = new PROPERTYKEY("204D9F0C-2292-4080-9F42-40664E70F859", 5);
    static readonly PROPERTYKEY WPD_CLIENT_SECURITY_QUALITY_OF_SERVICE = new PROPERTYKEY("204D9F0C-2292-4080-9F42-40664E70F859", 8);
    static readonly Guid WPD_CONTENT_TYPE_FUNCTIONAL_OBJECT = new Guid("99ED0160-17FF-4C44-9D98-1D7A6F941921");
    static readonly Guid WPD_CONTENT_TYPE_FOLDER = new Guid("27E2E392-A111-48E0-AB0C-E17705A05F85");

    [ComImport, Guid("0AF10CEC-2ECD-4B92-9581-34F6AE0637F3")]
    class PortableDeviceManagerCoClass { }

    [ComImport, Guid("F7C0039A-4762-488A-B4B3-760EF9A1BA9B")]
    class PortableDeviceFTMCoClass { }

    [ComImport, Guid("0C15D503-D017-47CE-9016-7B3F978721CC")]
    class PortableDeviceValuesCoClass { }

    [ComImport, Guid("DE2D022D-2480-43BE-97F0-D1FA2CF98F4F")]
    class PortableDeviceKeyCollectionCoClass { }

    [ComImport, Guid("08A99E2F-6D6D-4B80-AF5A-BAF2BCBE4CB9")]
    class PortableDevicePropVariantCollectionCoClass { }

    [ComImport, Guid("A1567595-4C2F-4574-A6FA-ECEF917B9A40"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    interface IPortableDeviceManager
    {
        void GetDevices([In, Out, MarshalAs(UnmanagedType.LPArray, ArraySubType = UnmanagedType.LPWStr)] string[] pPnPDeviceIDs, ref uint pcPnPDeviceIDs);
        void RefreshDeviceList();
        void GetDeviceFriendlyName([MarshalAs(UnmanagedType.LPWStr)] string pszPnPDeviceID, [Out, MarshalAs(UnmanagedType.LPArray, ArraySubType = UnmanagedType.U2)] char[] pDeviceFriendlyName, ref uint pcchDeviceFriendlyName);
        void GetDeviceDescription([MarshalAs(UnmanagedType.LPWStr)] string pszPnPDeviceID, [Out, MarshalAs(UnmanagedType.LPArray, ArraySubType = UnmanagedType.U2)] char[] pDeviceDescription, ref uint pcchDeviceDescription);
        void GetDeviceManufacturer([MarshalAs(UnmanagedType.LPWStr)] string pszPnPDeviceID, [Out, MarshalAs(UnmanagedType.LPArray, ArraySubType = UnmanagedType.U2)] char[] pDeviceManufacturer, ref uint pcchDeviceManufacturer);
        void GetDeviceProperty([MarshalAs(UnmanagedType.LPWStr)] string pszPnPDeviceID, [MarshalAs(UnmanagedType.LPWStr)] string pszDevicePropertyName, IntPtr pData, ref uint pcbData, ref uint pdwType);
        void GetPrivateDevices([In, Out, MarshalAs(UnmanagedType.LPArray, ArraySubType = UnmanagedType.LPWStr)] string[] pPnPDeviceIDs, ref uint pcPnPDeviceIDs);
    }

    [ComImport, Guid("625E2DF8-6392-4CF0-9AD1-3CFA5F17775C"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    interface IPortableDevice
    {
        void Open([MarshalAs(UnmanagedType.LPWStr)] string pszPnPDeviceID, IPortableDeviceValues pClientInfo);
        void SendCommand(uint dwFlags, IPortableDeviceValues pParameters, out IPortableDeviceValues ppResults);
        void Content(out IPortableDeviceContent ppContent);
        void Capabilities(out IntPtr ppCapabilities);
        void Cancel();
        void Close();
        void Advise(uint dwFlags, IntPtr pCallback, IPortableDeviceValues pParameters, [MarshalAs(UnmanagedType.LPWStr)] out string ppszCookie);
        void Unadvise([MarshalAs(UnmanagedType.LPWStr)] string pszCookie);
        void GetPnPDeviceID([MarshalAs(UnmanagedType.LPWStr)] out string ppszPnPDeviceID);
    }

    [ComImport, Guid("6A96ED84-7C73-4480-9938-BF5AF477D426"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    interface IPortableDeviceContent
    {
        void EnumObjects(uint dwFlags, [MarshalAs(UnmanagedType.LPWStr)] string pszParentObjectID, IPortableDeviceValues pFilter, out IEnumPortableDeviceObjectIDs ppEnum);
        void Properties(out IPortableDeviceProperties ppProperties);
        void Transfer(out IPortableDeviceResources ppResources);
        void CreateObjectWithPropertiesOnly(IPortableDeviceValues pValues, [MarshalAs(UnmanagedType.LPWStr)] ref string ppszObjectID);
        void CreateObjectWithPropertiesAndData(IPortableDeviceValues pValues, out IStream ppData, ref uint pdwOptimalWriteBufferSize, [MarshalAs(UnmanagedType.LPWStr)] ref string ppszCookie);
        void Delete(uint dwOptions, IPortableDevicePropVariantCollection pObjectIDs, out IPortableDevicePropVariantCollection ppResults);
        void GetObjectIDsFromPersistentUniqueIDs(IntPtr pPersistentUniqueIDs, out IntPtr ppObjectIDs);
        void Cancel();
        void Move(IntPtr pObjectIDs, [MarshalAs(UnmanagedType.LPWStr)] string pszDestinationFolderObjectID, out IntPtr ppResults);
        void Copy(IntPtr pObjectIDs, [MarshalAs(UnmanagedType.LPWStr)] string pszDestinationFolderObjectID, out IntPtr ppResults);
    }

    [ComImport, Guid("10ECE955-CF41-4728-BFA0-41EEDF1BBF19"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    interface IEnumPortableDeviceObjectIDs
    {
        [PreserveSig]
        int Next(uint cObjects, [Out, MarshalAs(UnmanagedType.LPArray, ArraySubType = UnmanagedType.LPWStr, SizeParamIndex = 0)] string[] pObjIDs, out uint pcFetched);
        void Skip(uint cObjects);
        void Reset();
        void Clone(out IEnumPortableDeviceObjectIDs ppEnum);
        void Cancel();
    }

    [ComImport, Guid("7F6D695C-03DF-4439-A809-59266BEEE3A6"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    interface IPortableDeviceProperties
    {
        void GetSupportedProperties([MarshalAs(UnmanagedType.LPWStr)] string pszObjectID, out IPortableDeviceKeyCollection ppKeys);
        void GetPropertyAttributes([MarshalAs(UnmanagedType.LPWStr)] string pszObjectID, ref PROPERTYKEY Key, out IPortableDeviceValues ppAttributes);
        void GetValues([MarshalAs(UnmanagedType.LPWStr)] string pszObjectID, IPortableDeviceKeyCollection pKeys, out IPortableDeviceValues ppValues);
        void SetValues([MarshalAs(UnmanagedType.LPWStr)] string pszObjectID, IPortableDeviceValues pValues, out IPortableDeviceValues ppResults);
        void Delete([MarshalAs(UnmanagedType.LPWStr)] string pszObjectID, IPortableDeviceKeyCollection pKeys);
        void Cancel();
    }

    [ComImport, Guid("FD8878AC-D841-4D17-891C-E6829CDB6934"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    interface IPortableDeviceResources
    {
        void GetSupportedResources([MarshalAs(UnmanagedType.LPWStr)] string pszObjectID, out IPortableDeviceKeyCollection ppKeys);
        void GetResourceAttributes([MarshalAs(UnmanagedType.LPWStr)] string pszObjectID, ref PROPERTYKEY Key, out IPortableDeviceValues ppResourceAttributes);
        void GetStream([MarshalAs(UnmanagedType.LPWStr)] string pszObjectID, ref PROPERTYKEY Key, uint dwMode, ref uint pdwOptimalBufferSize, out IStream ppStream);
        void Delete([MarshalAs(UnmanagedType.LPWStr)] string pszObjectID, IPortableDeviceKeyCollection pKeys);
        void Cancel();
        void CreateResource(IPortableDeviceValues pResourceAttributes, out IStream ppData, ref uint pdwOptimalWriteBufferSize, [MarshalAs(UnmanagedType.LPWStr)] out string ppszCookie);
    }

    [ComImport, Guid("6848F6F2-3155-4F86-B6F5-263EEEAB3143"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    interface IPortableDeviceValues
    {
        void GetCount(ref uint pcelt);
        void GetAt(uint index, ref PROPERTYKEY pKey, out PROPVARIANT pValue);
        void SetValue(ref PROPERTYKEY key, ref PROPVARIANT pValue);
        void GetValue(ref PROPERTYKEY key, out PROPVARIANT pValue);
        void SetStringValue(ref PROPERTYKEY key, [MarshalAs(UnmanagedType.LPWStr)] string Value);
        void GetStringValue(ref PROPERTYKEY key, [MarshalAs(UnmanagedType.LPWStr)] out string pValue);
        void SetUnsignedIntegerValue(ref PROPERTYKEY key, uint Value);
        void GetUnsignedIntegerValue(ref PROPERTYKEY key, out uint pValue);
        void SetSignedIntegerValue(ref PROPERTYKEY key, int Value);
        void GetSignedIntegerValue(ref PROPERTYKEY key, out int pValue);
        void SetUnsignedLargeIntegerValue(ref PROPERTYKEY key, ulong Value);
        void GetUnsignedLargeIntegerValue(ref PROPERTYKEY key, out ulong pValue);
        void SetSignedLargeIntegerValue(ref PROPERTYKEY key, long Value);
        void GetSignedLargeIntegerValue(ref PROPERTYKEY key, out long pValue);
        void SetFloatValue(ref PROPERTYKEY key, float Value);
        void GetFloatValue(ref PROPERTYKEY key, out float pValue);
        void SetErrorValue(ref PROPERTYKEY key, int Value);
        void GetErrorValue(ref PROPERTYKEY key, out int pValue);
        void SetKeyValue(ref PROPERTYKEY key, ref PROPERTYKEY Value);
        void GetKeyValue(ref PROPERTYKEY key, out PROPERTYKEY pValue);
        void SetBoolValue(ref PROPERTYKEY key, int Value);
        void GetBoolValue(ref PROPERTYKEY key, out int pValue);
        void SetIUnknownValue(ref PROPERTYKEY key, [MarshalAs(UnmanagedType.IUnknown)] object pValue);
        void GetIUnknownValue(ref PROPERTYKEY key, [MarshalAs(UnmanagedType.IUnknown)] out object ppValue);
        void SetGuidValue(ref PROPERTYKEY key, ref Guid Value);
        void GetGuidValue(ref PROPERTYKEY key, out Guid pValue);
        void SetBufferValue(ref PROPERTYKEY key, [MarshalAs(UnmanagedType.LPArray)] byte[] pValue, uint cbValue);
        void GetBufferValue(ref PROPERTYKEY key, out IntPtr ppValue, out uint pcbValue);
        void SetIPortableDeviceValuesValue(ref PROPERTYKEY key, IPortableDeviceValues pValue);
        void GetIPortableDeviceValuesValue(ref PROPERTYKEY key, out IPortableDeviceValues ppValue);
        void SetIPortableDevicePropVariantCollectionValue(ref PROPERTYKEY key, IntPtr pValue);
        void GetIPortableDevicePropVariantCollectionValue(ref PROPERTYKEY key, out IntPtr ppValue);
        void SetIPortableDeviceKeyCollectionValue(ref PROPERTYKEY key, IPortableDeviceKeyCollection pValue);
        void GetIPortableDeviceKeyCollectionValue(ref PROPERTYKEY key, out IPortableDeviceKeyCollection ppValue);
        void SetIPortableDeviceValuesCollectionValue(ref PROPERTYKEY key, IntPtr pValue);
        void GetIPortableDeviceValuesCollectionValue(ref PROPERTYKEY key, out IntPtr ppValue);
        void RemoveValue(ref PROPERTYKEY key);
        void CopyValuesFromPropertyStore(IntPtr pStore);
        void CopyValuesToPropertyStore(IntPtr pStore);
        void Clear();
    }

    [ComImport, Guid("DADA2357-E0AD-492E-98DB-DD61C53BA353"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    interface IPortableDeviceKeyCollection
    {
        void GetCount(ref uint pcElems);
        void GetAt(uint dwIndex, ref PROPERTYKEY pKey);
        void Add(ref PROPERTYKEY Key);
        void Clear();
        void RemoveAt(uint dwIndex);
    }

    [ComImport, Guid("89B2E422-4F1B-4316-BCEF-A44AFEA83EB3"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    interface IPortableDevicePropVariantCollection
    {
        void GetCount(ref uint pcElems);
        void GetAt(uint dwIndex, out PROPVARIANT pValue);
        void Add(ref PROPVARIANT pValue);
        void GetType(out ushort pvt);
        void ChangeType(ushort vt);
        void Clear();
        void RemoveAt(uint dwIndex);
    }

    // ==================== SESSION STATE & FAST FOLDER INDEX CACHE ====================
    static IPortableDeviceManager devMgr;
    static IPortableDevice openDev;
    static IPortableDeviceContent openContent;
    static IPortableDeviceProperties openProps;
    static IPortableDeviceResources openRes;
    static string openDevId = "";
    static string openDevName = "";
    static string storageRootId = "";
    // folderObjId -> (lowercaseFilename -> childObjId)
    static readonly Dictionary<string, Dictionary<string, string>> dirCache = new Dictionary<string, Dictionary<string, string>>(StringComparer.OrdinalIgnoreCase);

    static IPortableDeviceKeyCollection nameKeys;

    [MTAThread]
    static void Main(string[] args)
    {
        Console.InputEncoding = new UTF8Encoding(false);
        Console.OutputEncoding = new UTF8Encoding(false);
        devMgr = (IPortableDeviceManager)new PortableDeviceManagerCoClass();
        nameKeys = (IPortableDeviceKeyCollection)new PortableDeviceKeyCollectionCoClass();
        PROPERTYKEY k1 = WPD_OBJECT_ORIGINAL_FILE_NAME;
        PROPERTYKEY k2 = WPD_OBJECT_NAME;
        PROPERTYKEY k3 = WPD_OBJECT_CONTENT_TYPE;
        nameKeys.Add(ref k1);
        nameKeys.Add(ref k2);
        nameKeys.Add(ref k3);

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
                    Console.WriteLine(HandlePing());
                }
                else if (cmd == "RESET")
                {
                    CloseDevice();
                    Console.WriteLine("{\"ok\":true}");
                }
                else if (cmd.StartsWith("PULL|"))
                {
                    string[] parts = cmd.Split('|');
                    Console.WriteLine(parts.Length >= 3 ? HandlePull(parts[1], parts[2]) : "{\"ok\":false}");
                }
                else if (cmd.StartsWith("DELETE|"))
                {
                    Console.WriteLine(HandleDelete(cmd.Substring(7)));
                }
                else
                {
                    Console.WriteLine("{\"ok\":false,\"error\":\"Unknown cmd\"}");
                }
            }
            catch (Exception ex)
            {
                CloseDevice();
                Console.WriteLine("{\"ok\":false,\"error\":\"" + Esc(ex.Message) + "\"}");
            }
            Console.Out.Flush();
        }
        CloseDevice();
    }

    static void CloseDevice()
    {
        dirCache.Clear();
        storageRootId = "";
        openDevId = "";
        openDevName = "";
        try { if (openDev != null) openDev.Close(); } catch { }
        if (openRes != null) { try { Marshal.ReleaseComObject(openRes); } catch { } openRes = null; }
        if (openProps != null) { try { Marshal.ReleaseComObject(openProps); } catch { } openProps = null; }
        if (openContent != null) { try { Marshal.ReleaseComObject(openContent); } catch { } openContent = null; }
        if (openDev != null) { try { Marshal.ReleaseComObject(openDev); } catch { } openDev = null; }
    }

    static string GetFriendlyName(string devId)
    {
        try
        {
            uint len = 0;
            devMgr.GetDeviceFriendlyName(devId, null, ref len);
            if (len > 0)
            {
                char[] buf = new char[len];
                devMgr.GetDeviceFriendlyName(devId, buf, ref len);
                return new string(buf).TrimEnd('\0').Trim();
            }
        }
        catch { }
        return "Android USB";
    }

    static bool EnsureDeviceOpen()
    {
        devMgr.RefreshDeviceList();
        uint count = 0;
        devMgr.GetDevices(null, ref count);
        if (count == 0)
        {
            CloseDevice();
            return false;
        }
        string[] ids = new string[count];
        devMgr.GetDevices(ids, ref count);
        if (openDev != null && !string.IsNullOrEmpty(openDevId) && !string.IsNullOrEmpty(storageRootId))
        {
            for (int i = 0; i < count; i++)
            {
                if (ids[i] == openDevId) return true;
            }
        }

        CloseDevice();
        for (int i = 0; i < count; i++)
        {
            string candId = ids[i];
            if (string.IsNullOrEmpty(candId)) continue;
            IPortableDeviceValues clientInfo = null;
            IPortableDevice dev = null;
            IPortableDeviceContent content = null;
            IPortableDeviceProperties props = null;
            IPortableDeviceResources res = null;
            try
            {
                clientInfo = (IPortableDeviceValues)new PortableDeviceValuesCoClass();
                PROPERTYKEY pkName = WPD_CLIENT_NAME;
                PROPERTYKEY pkMaj = WPD_CLIENT_MAJOR_VERSION;
                PROPERTYKEY pkMin = WPD_CLIENT_MINOR_VERSION;
                PROPERTYKEY pkRev = WPD_CLIENT_REVISION;
                PROPERTYKEY pkSec = WPD_CLIENT_SECURITY_QUALITY_OF_SERVICE;
                clientInfo.SetStringValue(ref pkName, "TalqaPhone");
                clientInfo.SetUnsignedIntegerValue(ref pkMaj, 1);
                clientInfo.SetUnsignedIntegerValue(ref pkMin, 5);
                clientInfo.SetUnsignedIntegerValue(ref pkRev, 0);
                clientInfo.SetUnsignedIntegerValue(ref pkSec, 0x00020000);

                dev = (IPortableDevice)new PortableDeviceFTMCoClass();
                dev.Open(candId, clientInfo);
                Marshal.ReleaseComObject(clientInfo); clientInfo = null;

                dev.Content(out content);
                content.Properties(out props);
                content.Transfer(out res);

                string rootId = FindStorageRootId(content, props);
                if (!string.IsNullOrEmpty(rootId))
                {
                    openDev = dev;
                    openContent = content;
                    openProps = props;
                    openRes = res;
                    openDevId = candId;
                    openDevName = GetFriendlyName(candId);
                    storageRootId = rootId;
                    return true;
                }
            }
            catch { }
            if (res != null) { try { Marshal.ReleaseComObject(res); } catch { } }
            if (props != null) { try { Marshal.ReleaseComObject(props); } catch { } }
            if (content != null) { try { Marshal.ReleaseComObject(content); } catch { } }
            if (dev != null) { try { dev.Close(); } catch { } try { Marshal.ReleaseComObject(dev); } catch { } }
            if (clientInfo != null) { try { Marshal.ReleaseComObject(clientInfo); } catch { } }
        }
        return false;
    }

    static string FindStorageRootId(IPortableDeviceContent content, IPortableDeviceProperties props)
    {
        IEnumPortableDeviceObjectIDs en = null;
        string firstId = "";
        try
        {
            content.EnumObjects(0, "DEVICE", null, out en);
            string[] batch = new string[16];
            uint fetched;
            while (en.Next(16, batch, out fetched) >= 0 && fetched > 0)
            {
                for (int i = 0; i < fetched; i++)
                {
                    string oid = batch[i];
                    if (string.IsNullOrEmpty(firstId)) firstId = oid;
                    IPortableDeviceValues vals = null;
                    try
                    {
                        props.GetValues(oid, nameKeys, out vals);
                        string nm = TryGetStr(vals, WPD_OBJECT_NAME);
                        if (nm.IndexOf("Internal", StringComparison.OrdinalIgnoreCase) >= 0 ||
                            nm.IndexOf("Phone", StringComparison.OrdinalIgnoreCase) >= 0 ||
                            nm.IndexOf("Shared", StringComparison.OrdinalIgnoreCase) >= 0)
                        {
                            return oid;
                        }
                    }
                    catch { }
                    finally { if (vals != null) try { Marshal.ReleaseComObject(vals); } catch { } }
                }
            }
        }
        finally
        {
            if (en != null) try { Marshal.ReleaseComObject(en); } catch { }
        }
        return firstId;
    }

    static string TryGetStr(IPortableDeviceValues vals, PROPERTYKEY key)
    {
        try
        {
            string s;
            vals.GetStringValue(ref key, out s);
            return s ?? "";
        }
        catch { return ""; }
    }

    static Dictionary<string, string> GetFolderMap(string folderObjId, bool forceRefresh)
    {
        Dictionary<string, string> map;
        if (!forceRefresh && dirCache.TryGetValue(folderObjId, out map)) return map;

        map = new Dictionary<string, string>(StringComparer.OrdinalIgnoreCase);
        IEnumPortableDeviceObjectIDs en = null;
        try
        {
            openContent.EnumObjects(0, folderObjId, null, out en);
            string[] batch = new string[128];
            uint fetched;
            while (en.Next(128, batch, out fetched) >= 0 && fetched > 0)
            {
                for (int i = 0; i < fetched; i++)
                {
                    string oid = batch[i];
                    IPortableDeviceValues vals = null;
                    try
                    {
                        openProps.GetValues(oid, nameKeys, out vals);
                        string orig = TryGetStr(vals, WPD_OBJECT_ORIGINAL_FILE_NAME);
                        string nm = TryGetStr(vals, WPD_OBJECT_NAME);
                        if (!string.IsNullOrEmpty(orig)) map[orig] = oid;
                        if (!string.IsNullOrEmpty(nm) && !map.ContainsKey(nm)) map[nm] = oid;
                    }
                    catch { }
                    finally { if (vals != null) try { Marshal.ReleaseComObject(vals); } catch { } }
                }
            }
        }
        finally
        {
            if (en != null) try { Marshal.ReleaseComObject(en); } catch { }
        }
        if (dirCache.Count >= 200) dirCache.Clear();
        dirCache[folderObjId] = map;
        return map;
    }

    static string ResolvePathToObjectId(string sdPath)
    {
        string rel = (sdPath ?? "").Replace('\\', '/').Trim();
        if (rel.StartsWith("/sdcard/", StringComparison.OrdinalIgnoreCase)) rel = rel.Substring(8);
        else if (rel.Equals("/sdcard", StringComparison.OrdinalIgnoreCase)) rel = "";
        else if (rel.StartsWith("/storage/emulated/0/", StringComparison.OrdinalIgnoreCase)) rel = rel.Substring(20);
        else if (rel.Equals("/storage/emulated/0", StringComparison.OrdinalIgnoreCase)) rel = "";
        rel = rel.Trim('/');
        if (rel.Length == 0) return storageRootId;

        string[] segs = rel.Split(new char[] { '/' }, StringSplitOptions.RemoveEmptyEntries);
        string curId = storageRootId;
        for (int i = 0; i < segs.Length; i++)
        {
            string seg = segs[i];
            Dictionary<string, string> map = GetFolderMap(curId, false);
            string nextId;
            if (!map.TryGetValue(seg, out nextId))
            {
                // Refresh this folder once in case file was recently created
                map = GetFolderMap(curId, true);
                if (!map.TryGetValue(seg, out nextId)) return null;
            }
            curId = nextId;
        }
        return curId;
    }

    static string HandlePing()
    {
        if (!EnsureDeviceOpen()) return "{\"ok\":false}";
        return "{\"ok\":true,\"name\":\"" + Esc(openDevName) + "\"}";
    }

    static string HandlePull(string sdPath, string dstPath)
    {
        if (!EnsureDeviceOpen()) return "{\"ok\":false,\"error\":\"No USB device\"}";
        string objId = ResolvePathToObjectId(sdPath);
        if (string.IsNullOrEmpty(objId)) return "{\"ok\":false,\"error\":\"Not found on USB\"}";

        string dir = Path.GetDirectoryName(dstPath);
        if (!string.IsNullOrEmpty(dir) && !Directory.Exists(dir)) Directory.CreateDirectory(dir);
        string partPath = dstPath + ".part_" + Guid.NewGuid().ToString("N").Substring(0, 8);

        IStream stream = null;
        uint optimal = 1024 * 1024;
        PROPERTYKEY resKey = WPD_RESOURCE_DEFAULT;
        try
        {
            openRes.GetStream(objId, ref resKey, 0 /* STGM_READ */, ref optimal, out stream);
            int bufSize = (int)Math.Max(262144u, Math.Min(2 * 1024 * 1024u, optimal > 0 ? optimal : 1024u * 1024u));
            byte[] buf = new byte[bufSize];
            IntPtr pcbReadPtr = Marshal.AllocHGlobal(4);
            long totalWritten = 0;
            long sinceReport = 0;
            try
            {
                using (FileStream fs = new FileStream(partPath, FileMode.Create, FileAccess.Write, FileShare.None, bufSize))
                {
                    while (true)
                    {
                        Marshal.WriteInt32(pcbReadPtr, 0);
                        stream.Read(buf, bufSize, pcbReadPtr);
                        int rd = Marshal.ReadInt32(pcbReadPtr);
                        if (rd <= 0) break;
                        fs.Write(buf, 0, rd);
                        totalWritten += rd;
                        sinceReport += rd;
                        if (sinceReport >= 262144)
                        {
                            Console.WriteLine("PROG|" + sinceReport + "|" + totalWritten);
                            Console.Out.Flush();
                            sinceReport = 0;
                        }
                    }
                    if (sinceReport > 0)
                    {
                        Console.WriteLine("PROG|" + sinceReport + "|" + totalWritten);
                        Console.Out.Flush();
                    }
                }
            }
            finally
            {
                Marshal.FreeHGlobal(pcbReadPtr);
            }

            if (File.Exists(dstPath)) File.Delete(dstPath);
            File.Move(partPath, dstPath);
            return "{\"ok\":true,\"bytes\":" + totalWritten + "}";
        }
        catch (Exception ex)
        {
            try { if (File.Exists(partPath)) File.Delete(partPath); } catch { }
            CloseDevice();
            return "{\"ok\":false,\"error\":\"" + Esc(ex.Message) + "\"}";
        }
        finally
        {
            if (stream != null) { try { Marshal.ReleaseComObject(stream); } catch { } }
        }
    }

    static string HandleDelete(string sdPath)
    {
        if (!EnsureDeviceOpen()) return "{\"ok\":false,\"error\":\"No USB device\"}";
        string objId = ResolvePathToObjectId(sdPath);
        if (string.IsNullOrEmpty(objId)) return "{\"ok\":false,\"error\":\"Not found on USB\"}";

        IPortableDevicePropVariantCollection ids = null;
        IPortableDevicePropVariantCollection results = null;
        PROPVARIANT pv = new PROPVARIANT();
        try
        {
            ids = (IPortableDevicePropVariantCollection)new PortableDevicePropVariantCollectionCoClass();
            pv.vt = 31; // VT_LPWSTR
            pv.ptrVal = Marshal.StringToCoTaskMemUni(objId);
            ids.Add(ref pv);
            PropVariantClear(ref pv);

            // PORTABLE_DEVICE_DELETE_WITH_RECURSION = 1 (silent native WPD delete, ZERO Windows popup!)
            openContent.Delete(1, ids, out results);
            if (results != null)
            {
                uint rCount = 0;
                results.GetCount(ref rCount);
                if (rCount > 0)
                {
                    PROPVARIANT rpv = new PROPVARIANT();
                    results.GetAt(0, out rpv);
                    int hr = (rpv.vt == 10 || rpv.vt == 19 || rpv.vt == 3) ? unchecked((int)rpv.uintVal) : 0;
                    try { PropVariantClear(ref rpv); } catch { }
                    if (hr < 0) return "{\"ok\":false,\"error\":\"Delete failed (0x" + hr.ToString("X8") + ")\"}";
                }
            }

            try
            {
                dirCache.Remove(objId);
                string norm = (sdPath ?? "").Replace('\\', '/').TrimEnd('/');
                int sl = norm.LastIndexOf('/');
                string parentPath = sl > 0 ? norm.Substring(0, sl) : "/sdcard";
                string fname = sl >= 0 ? norm.Substring(sl + 1) : norm;
                string parentId = ResolvePathToObjectId(parentPath);
                Dictionary<string, string> pMap;
                if (!string.IsNullOrEmpty(parentId) && dirCache.TryGetValue(parentId, out pMap))
                {
                    pMap.Remove(fname);
                }
            }
            catch { }

            return "{\"ok\":true}";
        }
        catch (Exception ex)
        {
            CloseDevice();
            return "{\"ok\":false,\"error\":\"" + Esc(ex.Message) + "\"}";
        }
        finally
        {
            try { if (pv.vt != 0) PropVariantClear(ref pv); } catch { }
            if (results != null) { try { Marshal.ReleaseComObject(results); } catch { } }
            if (ids != null) { try { Marshal.ReleaseComObject(ids); } catch { } }
        }
    }

    static string Esc(string s)
    {
        if (s == null) return "";
        var sb = new StringBuilder(s.Length + 8);
        foreach (char c in s)
        {
            if (c == '\\') sb.Append("\\\\");
            else if (c == '"') sb.Append("\\\"");
            else if (c == '\r') { }
            else if (c == '\n') sb.Append(' ');
            else if (c == '\t') sb.Append("\\t");
            else if (c < 0x20) sb.Append("\\u").Append(((int)c).ToString("x4"));
            else sb.Append(c);
        }
        return sb.ToString();
    }
}
