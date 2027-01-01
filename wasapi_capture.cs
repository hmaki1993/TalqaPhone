using System;
using System.IO;
using System.Runtime.InteropServices;
using System.Threading;

class WasapiLoopbackCapture
{
    const int eRender = 0;
    const int eConsole = 0;
    const int CLSCTX_ALL = 23;
    const int AUDCLNT_SHAREMODE_SHARED = 0;
    const int AUDCLNT_STREAMFLAGS_LOOPBACK = 0x00020000;
    const uint AUDCLNT_BUFFERFLAGS_DATA_DISCONTINUITY = 0x1;
    const uint AUDCLNT_BUFFERFLAGS_SILENT = 0x2;
    const int TARGET_RATE = 48000;

    static readonly Guid CLSID_MMDeviceEnumerator = new Guid("BCDE0395-E52F-467C-8E3D-C4579291692E");
    static readonly Guid IID_IAudioClient = new Guid("1CB9AD4C-DBFA-4c32-B178-C2F568A703B2");
    static readonly Guid IID_IAudioCaptureClient = new Guid("C8ADBD64-E71E-48a0-A4DE-185C395CD317");

    [ComImport, Guid("A95664D2-9614-4F35-A746-DE8DB63617E6"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    interface IMMDeviceEnumerator
    {
        [PreserveSig] int EnumAudioEndpoints(int dataFlow, int dwStateMask, out IntPtr ppDevices);
        [PreserveSig] int GetDefaultAudioEndpoint(int dataFlow, int role, out IMMDevice ppDevice);
    }

    [ComImport, Guid("D666063F-1587-4E43-81F1-B948E807363F"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    interface IMMDevice
    {
        [PreserveSig] int Activate(ref Guid iid, int dwClsCtx, IntPtr pActivationParams, [MarshalAs(UnmanagedType.IUnknown)] out object ppInterface);
        [PreserveSig] int OpenPropertyStore(int stgmAccess, out IntPtr ppProperties);
        [PreserveSig] int GetId([MarshalAs(UnmanagedType.LPWStr)] out string ppstrId);
        [PreserveSig] int GetState(out int pdwState);
    }

    [ComImport, Guid("1CB9AD4C-DBFA-4c32-B178-C2F568A703B2"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    interface IAudioClient
    {
        [PreserveSig] int Initialize(int shareMode, int streamFlags, long hnsBufferDuration, long hnsPeriodicity, IntPtr pFormat, IntPtr audioSessionGuid);
        [PreserveSig] int GetBufferSize(out uint pNumBufferFrames);
        [PreserveSig] int GetStreamLatency(out long phnsLatency);
        [PreserveSig] int GetCurrentPadding(out uint pNumPaddingFrames);
        [PreserveSig] int IsFormatSupported(int shareMode, IntPtr pFormat, out IntPtr ppClosestMatch);
        [PreserveSig] int GetMixFormat(out IntPtr ppDeviceFormat);
        [PreserveSig] int GetDevicePeriod(out long phnsDefaultDevicePeriod, out long phnsMinimumDevicePeriod);
        [PreserveSig] int Start();
        [PreserveSig] int Stop();
        [PreserveSig] int Reset();
        [PreserveSig] int SetEventHandle(IntPtr eventHandle);
        [PreserveSig] int GetService(ref Guid riid, [MarshalAs(UnmanagedType.IUnknown)] out object ppv);
    }

    [ComImport, Guid("C8ADBD64-E71E-48a0-A4DE-185C395CD317"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    interface IAudioCaptureClient
    {
        [PreserveSig] int GetBuffer(out IntPtr ppData, out uint pNumFramesToRead, out uint pdwFlags, out ulong pu64DevicePosition, out ulong pu64QPCPosition);
        [PreserveSig] int ReleaseBuffer(uint numFramesRead);
        [PreserveSig] int GetNextPacketSize(out uint pNumFramesInNextPacket);
    }

    [DllImport("winmm.dll")]
    static extern uint timeBeginPeriod(uint uPeriod);

    [DllImport("winmm.dll")]
    static extern uint timeEndPeriod(uint uPeriod);

    static string TryGetDefaultDeviceId(IMMDeviceEnumerator enumerator)
    {
        IMMDevice dev = null;
        try
        {
            if (enumerator.GetDefaultAudioEndpoint(eRender, eConsole, out dev) == 0 && dev != null)
            {
                string id;
                if (dev.GetId(out id) == 0) return id;
            }
        }
        catch { }
        finally
        {
            if (dev != null) { try { Marshal.ReleaseComObject(dev); } catch { } }
        }
        return null;
    }

    static int Main()
    {
        timeBeginPeriod(1);
        IntPtr pMixFormat = IntPtr.Zero;
        IMMDeviceEnumerator enumerator = null;
        IMMDevice device = null;
        IAudioClient audioClient = null;
        IAudioCaptureClient captureClient = null;
        try
        {
            Type enumeratorType = Type.GetTypeFromCLSID(CLSID_MMDeviceEnumerator);
            enumerator = (IMMDeviceEnumerator)Activator.CreateInstance(enumeratorType);
            Marshal.ThrowExceptionForHR(enumerator.GetDefaultAudioEndpoint(eRender, eConsole, out device));

            string activeDevId = null;
            try { device.GetId(out activeDevId); } catch { }

            object clientObj;
            Guid iidClient = IID_IAudioClient;
            Marshal.ThrowExceptionForHR(device.Activate(ref iidClient, CLSCTX_ALL, IntPtr.Zero, out clientObj));
            audioClient = (IAudioClient)clientObj;

            Marshal.ThrowExceptionForHR(audioClient.GetMixFormat(out pMixFormat));

            ushort formatTag = (ushort)Marshal.ReadInt16(pMixFormat, 0);
            ushort channels = (ushort)Marshal.ReadInt16(pMixFormat, 2);
            int sampleRate = Marshal.ReadInt32(pMixFormat, 4);
            ushort bitsPerSample = (ushort)Marshal.ReadInt16(pMixFormat, 14);
            ushort cbSize = (ushort)Marshal.ReadInt16(pMixFormat, 16);
            if (channels == 0 || sampleRate <= 0) throw new InvalidOperationException("Invalid audio mix format");

            bool isFloat = (formatTag == 3);
            if (formatTag == 0xFFFE && cbSize >= 22) // WAVE_FORMAT_EXTENSIBLE
            {
                int subFormatFirstInt = Marshal.ReadInt32(pMixFormat, 24);
                isFloat = (subFormatFirstInt == 3);
            }

            long hnsBuffer = 500000; // 50ms
            Marshal.ThrowExceptionForHR(audioClient.Initialize(
                AUDCLNT_SHAREMODE_SHARED,
                AUDCLNT_STREAMFLAGS_LOOPBACK,
                hnsBuffer,
                0,
                pMixFormat,
                IntPtr.Zero));

            object captureObj;
            Guid iidCapture = IID_IAudioCaptureClient;
            Marshal.ThrowExceptionForHR(audioClient.GetService(ref iidCapture, out captureObj));
            captureClient = (IAudioCaptureClient)captureObj;

            // Always normalize output to 48000Hz Stereo Int16 so Android matches 1:1 even on 44.1kHz or Mono devices!
            Console.Error.WriteLine("FORMAT:" + TARGET_RATE + ":2:int16");
            Console.Error.Flush();

            Marshal.ThrowExceptionForHR(audioClient.Start());

            Stream stdout = Console.OpenStandardOutput();
            short[] stereoIn = new short[32768];
            byte[] outBuf = new byte[131072];
            byte[] silentKeepBuf = new byte[3840]; // 20ms silence @ 48kHz stereo 16-bit
            float[] floatBuf = new float[32768];
            short[] int16Buf = new short[32768];
            byte[] rawBuf = new byte[65536];
            double resamplePos = 0.0;
            short prevL = 0, prevR = 0;
            bool hasPrev = false;
            double ratio = (double)sampleRate / (double)TARGET_RATE;
            int lastDeviceCheckTick = Environment.TickCount;
            int idleSilentTicks = 0;

            while (true)
            {
                int nowTick = Environment.TickCount;
                if (activeDevId != null && (nowTick - lastDeviceCheckTick) >= 1500)
                {
                    lastDeviceCheckTick = nowTick;
                    string curId = TryGetDefaultDeviceId(enumerator);
                    if (curId != null && curId != activeDevId)
                    {
                        Console.Error.WriteLine("DEFAULT_DEVICE_CHANGED");
                        break;
                    }
                }

                uint packetLength;
                int hr = captureClient.GetNextPacketSize(out packetLength);
                if (hr < 0) break;

                if (packetLength == 0)
                {
                    Thread.Sleep(5);
                    idleSilentTicks++;
                    if (idleSilentTicks >= 4) // ~20ms
                    {
                        idleSilentTicks = 0;
                        stdout.Write(silentKeepBuf, 0, silentKeepBuf.Length);
                        stdout.Flush();
                    }
                    continue;
                }
                idleSilentTicks = 0;

                while (packetLength > 0)
                {
                    IntPtr pData;
                    uint numFrames;
                    uint flags;
                    ulong devPos, qpcPos;

                    hr = captureClient.GetBuffer(out pData, out numFrames, out flags, out devPos, out qpcPos);
                    if (hr < 0) break;

                    int inFrames = (int)numFrames;
                    try
                    {
                        if ((flags & AUDCLNT_BUFFERFLAGS_DATA_DISCONTINUITY) != 0)
                        {
                            resamplePos = 0.0;
                            hasPrev = false;
                        }
                        if (stereoIn.Length < inFrames * 2) stereoIn = new short[inFrames * 2];

                        if ((flags & AUDCLNT_BUFFERFLAGS_SILENT) != 0 || inFrames == 0)
                        {
                            Array.Clear(stereoIn, 0, inFrames * 2);
                        }
                        else if (isFloat && bitsPerSample == 32)
                        {
                            int totalFloats = inFrames * channels;
                            if (floatBuf.Length < totalFloats) floatBuf = new float[totalFloats];
                            Marshal.Copy(pData, floatBuf, 0, totalFloats);

                            for (int f = 0; f < inFrames; f++)
                            {
                                int srcBase = f * channels;
                                float l = floatBuf[srcBase];
                                float r = (channels >= 2) ? floatBuf[srcBase + 1] : l;
                                if (channels >= 3)
                                {
                                    float c = floatBuf[srcBase + 2] * 0.707f;
                                    l += c; r += c;
                                }
                                if (channels >= 6)
                                {
                                    l += floatBuf[srcBase + 4] * 0.5f;
                                    r += floatBuf[srcBase + 5] * 0.5f;
                                }
                                if (l > 1.0f) l = 1.0f; else if (l < -1.0f) l = -1.0f;
                                if (r > 1.0f) r = 1.0f; else if (r < -1.0f) r = -1.0f;
                                stereoIn[f * 2] = (short)(l * 32767.0f);
                                stereoIn[f * 2 + 1] = (short)(r * 32767.0f);
                            }
                        }
                        else if (!isFloat && bitsPerSample == 16)
                        {
                            int totalShorts = inFrames * channels;
                            if (int16Buf.Length < totalShorts) int16Buf = new short[totalShorts];
                            Marshal.Copy(pData, int16Buf, 0, totalShorts);

                            for (int f = 0; f < inFrames; f++)
                            {
                                int srcBase = f * channels;
                                int l = int16Buf[srcBase];
                                int r = (channels >= 2) ? int16Buf[srcBase + 1] : l;
                                if (channels >= 3)
                                {
                                    int c = (int16Buf[srcBase + 2] * 707) / 1000;
                                    l += c; r += c;
                                }
                                if (l > 32767) l = 32767; else if (l < -32768) l = -32768;
                                if (r > 32767) r = 32767; else if (r < -32768) r = -32768;
                                stereoIn[f * 2] = (short)l;
                                stereoIn[f * 2 + 1] = (short)r;
                            }
                        }
                        else if (!isFloat && (bitsPerSample == 24 || bitsPerSample == 32))
                        {
                            int bytesPerSample = bitsPerSample / 8;
                            int totalBytes = inFrames * channels * bytesPerSample;
                            if (rawBuf.Length < totalBytes) rawBuf = new byte[totalBytes];
                            Marshal.Copy(pData, rawBuf, 0, totalBytes);
                            for (int f = 0; f < inFrames; f++)
                            {
                                int baseOff = f * channels * bytesPerSample;
                                int l = (bitsPerSample == 24)
                                    ? ((sbyte)rawBuf[baseOff + 2] << 8) | rawBuf[baseOff + 1]
                                    : ((sbyte)rawBuf[baseOff + 3] << 8) | rawBuf[baseOff + 2];
                                int r = (channels >= 2)
                                    ? ((bitsPerSample == 24)
                                        ? ((sbyte)rawBuf[baseOff + 5] << 8) | rawBuf[baseOff + 4]
                                        : ((sbyte)rawBuf[baseOff + 7] << 8) | rawBuf[baseOff + 6])
                                    : l;
                                stereoIn[f * 2] = (short)l;
                                stereoIn[f * 2 + 1] = (short)r;
                            }
                        }
                        else
                        {
                            Array.Clear(stereoIn, 0, inFrames * 2);
                        }
                    }
                    finally
                    {
                        captureClient.ReleaseBuffer(numFrames);
                    }

                    int outBytes;
                    if (sampleRate == TARGET_RATE)
                    {
                        outBytes = inFrames * 4;
                        if (outBuf.Length < outBytes) outBuf = new byte[outBytes];
                        Buffer.BlockCopy(stereoIn, 0, outBuf, 0, outBytes);
                    }
                    else if (inFrames > 0)
                    {
                        int maxOutFrames = (int)Math.Ceiling((inFrames + 2) / ratio) + 4;
                        if (outBuf.Length < maxOutFrames * 4) outBuf = new byte[maxOutFrames * 4];
                        int outIdx = 0;
                        while (resamplePos < inFrames - 1)
                        {
                            int i0 = (int)Math.Floor(resamplePos);
                            double frac = resamplePos - i0;
                            short l0, r0, l1, r1;
                            if (i0 < 0)
                            {
                                l0 = hasPrev ? prevL : stereoIn[0];
                                r0 = hasPrev ? prevR : stereoIn[1];
                                l1 = stereoIn[0];
                                r1 = stereoIn[1];
                            }
                            else
                            {
                                int i1 = i0 + 1;
                                l0 = stereoIn[i0 * 2]; r0 = stereoIn[i0 * 2 + 1];
                                l1 = stereoIn[i1 * 2]; r1 = stereoIn[i1 * 2 + 1];
                            }
                            short outL = (short)Math.Round(l0 + (l1 - l0) * frac);
                            short outR = (short)Math.Round(r0 + (r1 - r0) * frac);
                            outBuf[outIdx++] = (byte)(outL & 0xFF);
                            outBuf[outIdx++] = (byte)((outL >> 8) & 0xFF);
                            outBuf[outIdx++] = (byte)(outR & 0xFF);
                            outBuf[outIdx++] = (byte)((outR >> 8) & 0xFF);
                            resamplePos += ratio;
                        }
                        // Shift across packet boundary so next packet interpolates smoothly between prevL/R and stereoIn[0]!
                        resamplePos -= inFrames;
                        prevL = stereoIn[(inFrames - 1) * 2];
                        prevR = stereoIn[(inFrames - 1) * 2 + 1];
                        hasPrev = true;
                        outBytes = outIdx;
                    }
                    else
                    {
                        outBytes = 0;
                    }

                    if (outBytes > 0)
                    {
                        stdout.Write(outBuf, 0, outBytes);
                        stdout.Flush();
                    }

                    hr = captureClient.GetNextPacketSize(out packetLength);
                    if (hr < 0) break;
                }
            }

            return 0;
        }
        catch (Exception ex)
        {
            Console.Error.WriteLine("ERROR:" + ex.Message);
            return 1;
        }
        finally
        {
            if (audioClient != null)
            {
                try { audioClient.Stop(); } catch { }
            }
            if (captureClient != null) { try { Marshal.ReleaseComObject(captureClient); } catch { } }
            if (audioClient != null) { try { Marshal.ReleaseComObject(audioClient); } catch { } }
            if (device != null) { try { Marshal.ReleaseComObject(device); } catch { } }
            if (enumerator != null) { try { Marshal.ReleaseComObject(enumerator); } catch { } }
            if (pMixFormat != IntPtr.Zero)
            {
                try { Marshal.FreeCoTaskMem(pMixFormat); } catch { }
            }
            timeEndPeriod(1);
        }
    }
}
