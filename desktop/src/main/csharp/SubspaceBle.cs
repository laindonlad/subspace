// The Windows half of the Bluetooth Low Energy link, for the JVM to drive over stdin and stdout.
//
// BLE on Windows is WinRT, which JNA cannot reach without hand-written COM vtables. C# can, and
// every Windows 10 and 11 machine already has both the .NET Framework this runs on and the csc.exe
// that builds it, so there is nothing to install. Kept as small as possible on purpose: it finds
// phones and moves bytes. Framing, the handshake and every decision live on the JVM side, in
// BleHelper.kt and WindowsBleTransport.kt.
//
// Compiled by the compileBleHelper task in desktop/build.gradle.kts. C# 5 only: that is as far as
// the compiler shipped with Windows goes.
//
// Messages both ways: one type byte, a 4-byte link id, a 4-byte length, then that many bytes. All
// big-endian.
//
//   to us    O open      address (8 bytes), address type (1 byte: 0 public, 1 random)
//            W write     bytes; answered with A once the phone has acknowledged all of them
//            X close
//   from us  S status    UTF-8, link 0
//            F found     address (8), address type (1), signal strength in dBm (1, signed)
//            C connected
//            D data      bytes the phone sent
//            A written
//            X closed    UTF-8 reason. Always the last word on a link.
//
// Closing stdin ends the process, so a JVM that dies takes its radio with it.

using System;
using System.Collections.Concurrent;
using System.Collections.Generic;
using System.IO;
using System.Text;
using System.Threading;
using System.Threading.Tasks;
using Windows.Devices.Bluetooth;
using Windows.Devices.Bluetooth.Advertisement;
using Windows.Devices.Bluetooth.GenericAttributeProfile;
using Windows.Foundation;
using Windows.Storage.Streams;

static class SubspaceBle
{
    // The same three as BleGattTransport.kt on the phone. Change one end and they never meet.
    static readonly Guid Service = new Guid("7a3f0b53-5c41-4e8d-9b6a-1d2e3f4a5b6c");
    static readonly Guid ToPhone = new Guid("7a3f0b54-5c41-4e8d-9b6a-1d2e3f4a5b6c");
    static readonly Guid FromPhone = new Guid("7a3f0b55-5c41-4e8d-9b6a-1d2e3f4a5b6c");

    const string Listening = "listening for phones";

    static readonly Stream Out = Console.OpenStandardOutput();
    static readonly object OutLock = new object();
    static readonly ConcurrentDictionary<int, Link> Links = new ConcurrentDictionary<int, Link>();
    static BluetoothLEAdvertisementWatcher watcher;
    static volatile bool quitting;

    static int Main()
    {
        // Anything a library prints must not land in the middle of a message.
        Console.SetOut(TextWriter.Null);
        new Thread(ScanLoop) { IsBackground = true }.Start();

        Stream input = Console.OpenStandardInput();
        byte[] header = new byte[9];
        try
        {
            while (ReadFully(input, header, 9))
            {
                char type = (char)header[0];
                int id = ReadInt(header, 1);
                int length = ReadInt(header, 5);
                if (length < 0 || length > 1 << 20) return 2;
                byte[] body = new byte[length];
                if (!ReadFully(input, body, length)) break;
                Handle(type, id, body);
            }
        }
        catch (IOException) { }
        quitting = true;
        try { if (watcher != null) watcher.Stop(); } catch (Exception) { }
        foreach (Link link in Links.Values) link.Close("stopping");
        return 0;
    }

    static void Handle(char type, int id, byte[] body)
    {
        Link link;
        switch (type)
        {
            case 'O':
                if (body.Length < 9) { Send('X', id, Text("bad open request")); return; }
                link = new Link(id);
                Links[id] = link;
                link.Open(ReadLong(body, 0), body[8]).ContinueWith(Ignore);
                break;
            case 'W':
                if (Links.TryGetValue(id, out link)) link.Write(body).ContinueWith(Ignore);
                break;
            case 'X':
                if (Links.TryGetValue(id, out link)) link.Close("done");
                break;
        }
    }

    static void Ignore(Task finished) { }

    // ---- scanning ------------------------------------------------------------

    /// Windows stops the watcher when Bluetooth is switched off and never starts it again.
    static void ScanLoop()
    {
        string said = null;
        while (!quitting)
        {
            string now = null;
            try
            {
                if (watcher == null
                    || watcher.Status == BluetoothLEAdvertisementWatcherStatus.Aborted
                    || watcher.Status == BluetoothLEAdvertisementWatcherStatus.Stopped)
                {
                    BluetoothAdapter adapter = Async(BluetoothAdapter.GetDefaultAsync()).Result;
                    if (adapter == null) now = "no Bluetooth adapter on this PC";
                    else if (!adapter.IsLowEnergySupported) now = "this PC's Bluetooth adapter has no Low Energy support";
                    else if (!adapter.IsCentralRoleSupported) now = "this PC's Bluetooth adapter cannot call out over Low Energy";
                    else StartWatcher();
                }
                if (now == null && watcher != null)
                {
                    BluetoothLEAdvertisementWatcherStatus status = watcher.Status;
                    if (status == BluetoothLEAdvertisementWatcherStatus.Started) now = Listening;
                    else if (status == BluetoothLEAdvertisementWatcherStatus.Aborted) now = "cannot listen - is Bluetooth switched on?";
                }
            }
            catch (Exception e) { now = "cannot listen: " + Why(e); watcher = null; }
            if (now != null && now != said) { said = now; Send('S', 0, Text(now)); }
            Thread.Sleep(said == Listening ? 5000 : 1000);
        }
    }

    static void StartWatcher()
    {
        BluetoothLEAdvertisementWatcher w = new BluetoothLEAdvertisementWatcher();
        // Passive: the service UUID is in the advert itself, so there is nothing to ask for.
        w.ScanningMode = BluetoothLEScanningMode.Passive;
        w.AdvertisementFilter.Advertisement.ServiceUuids.Add(Service);
        w.Received += OnAdvert;
        w.Start();
        watcher = w;
    }

    static void OnAdvert(BluetoothLEAdvertisementWatcher sender, BluetoothLEAdvertisementReceivedEventArgs e)
    {
        try
        {
            byte[] body = new byte[10];
            WriteLong(body, 0, e.BluetoothAddress);
            body[8] = (byte)(e.BluetoothAddressType == BluetoothAddressType.Public ? 0 : 1);
            body[9] = unchecked((byte)Math.Max((short)-128, Math.Min((short)127, e.RawSignalStrengthInDBm)));
            Send('F', 0, body);
        }
        catch (Exception) { }
    }

    // ---- one link ------------------------------------------------------------

    class Link
    {
        readonly int id;
        readonly SemaphoreSlim writing = new SemaphoreSlim(1, 1);
        readonly List<byte[]> early = new List<byte[]>();
        bool open;
        int closed;
        BluetoothLEDevice device;
        GattSession session;
        GattDeviceService service;
        GattCharacteristic toPhone;
        GattCharacteristic fromPhone;

        public Link(int id) { this.id = id; }

        public async Task Open(ulong address, byte type)
        {
            try
            {
                device = await Async(BluetoothLEDevice.FromBluetoothAddressAsync(address,
                    type == 0 ? BluetoothAddressType.Public : BluetoothAddressType.Random));
                if (device == null) { Close("the phone went out of range"); return; }
                // No pairing and no encryption is asked for, so Windows shows no prompt.
                session = await Async(GattSession.FromDeviceIdAsync(device.BluetoothDeviceId));
                session.MaintainConnection = true;

                GattDeviceServicesResult services =
                    await Async(device.GetGattServicesForUuidAsync(Service, BluetoothCacheMode.Uncached));
                if (services.Status != GattCommunicationStatus.Success) { Close("could not connect: " + services.Status); return; }
                if (services.Services.Count == 0) { Close("not running the Subspace app"); return; }
                service = services.Services[0];

                GattCharacteristicsResult all =
                    await Async(service.GetCharacteristicsAsync(BluetoothCacheMode.Uncached));
                if (all.Status != GattCommunicationStatus.Success) { Close("could not read the service: " + all.Status); return; }
                foreach (GattCharacteristic c in all.Characteristics)
                {
                    if (c.Uuid == ToPhone) toPhone = c;
                    if (c.Uuid == FromPhone) fromPhone = c;
                }
                if (toPhone == null || fromPhone == null) { Close("a different version of the app"); return; }

                device.ConnectionStatusChanged += OnConnection;
                // Listening before subscribing: the phone speaks as soon as it sees the
                // subscription. Anything that beats C out is held until C has gone.
                fromPhone.ValueChanged += OnValue;
                GattCommunicationStatus subscribed =
                    await Async(fromPhone.WriteClientCharacteristicConfigurationDescriptorAsync(
                        GattClientCharacteristicConfigurationDescriptorValue.Notify));
                if (subscribed != GattCommunicationStatus.Success) { Close("could not subscribe: " + subscribed); return; }
                lock (early)
                {
                    Send('C', id, new byte[0]);
                    open = true;
                    foreach (byte[] bytes in early) Send('D', id, bytes);
                    early.Clear();
                }
            }
            catch (Exception e) { Close(Why(e)); }
            finally
            {
                // Closed while an await above was still creating things.
                if (closed != 0) Release();
            }
        }

        void OnValue(GattCharacteristic sender, GattValueChangedEventArgs e)
        {
            byte[] bytes = new byte[e.CharacteristicValue.Length];
            DataReader.FromBuffer(e.CharacteristicValue).ReadBytes(bytes);
            lock (early)
            {
                if (open) Send('D', id, bytes); else early.Add(bytes);
            }
        }

        void OnConnection(BluetoothLEDevice sender, object args)
        {
            if (sender.ConnectionStatus == BluetoothConnectionStatus.Disconnected) Close("the phone hung up");
        }

        /// Acknowledged writes, not write-without-response: they are the flow control, and by the
        /// time A goes out the phone really has the bytes, so hanging up cannot lose them.
        public async Task Write(byte[] bytes)
        {
            await writing.WaitAsync();
            try
            {
                if (closed != 0 || toPhone == null) return;
                // An attribute value is at most 512 bytes, however large the packet.
                int room = Math.Min(512, Math.Max(20, session.MaxPduSize - 3));
                for (int at = 0; at < bytes.Length; )
                {
                    int n = Math.Min(room, bytes.Length - at);
                    GattCommunicationStatus status = await Async(toPhone.WriteValueAsync(
                        Buffered(bytes, at, n), GattWriteOption.WriteWithResponse));
                    if (status != GattCommunicationStatus.Success) { Close("write failed: " + status); return; }
                    at += n;
                }
                Send('A', id, new byte[0]);
            }
            catch (Exception e) { Close(Why(e)); }
            finally { writing.Release(); }
        }

        public void Close(string reason)
        {
            if (Interlocked.Exchange(ref closed, 1) != 0) return;
            Link gone;
            Links.TryRemove(id, out gone);
            Release();
            Send('X', id, Text(reason));
        }

        /// Windows only hangs up once every one of these has been let go.
        void Release()
        {
            try { if (fromPhone != null) fromPhone.ValueChanged -= OnValue; } catch (Exception) { }
            try { if (device != null) device.ConnectionStatusChanged -= OnConnection; } catch (Exception) { }
            try { if (session != null) { session.MaintainConnection = false; session.Dispose(); } } catch (Exception) { }
            try { if (service != null) service.Dispose(); } catch (Exception) { }
            try { if (device != null) device.Dispose(); } catch (Exception) { }
        }
    }

    // ---- WinRT, without the Windows SDK ----------------------------------------

    /// What .AsTask() and .AsBuffer() would do. Those need the single Windows.winmd that only the
    /// SDK installs; this needs nothing that is not already in System32.
    static Task<T> Async<T>(IAsyncOperation<T> operation)
    {
        TaskCompletionSource<T> result = new TaskCompletionSource<T>();
        operation.Completed = delegate(IAsyncOperation<T> done, AsyncStatus status)
        {
            // Off the WinRT callback thread, or an await's continuation would run on it and a
            // Dispose in there could wait for the very callback it is standing in.
            ThreadPool.QueueUserWorkItem(delegate
            {
                if (status == AsyncStatus.Error) result.TrySetException(done.ErrorCode);
                else if (status == AsyncStatus.Canceled) result.TrySetCanceled();
                else
                {
                    try { result.TrySetResult(done.GetResults()); }
                    catch (Exception e) { result.TrySetException(e); }
                }
            });
        };
        return result.Task;
    }

    static IBuffer Buffered(byte[] bytes, int at, int length)
    {
        byte[] part = new byte[length];
        System.Buffer.BlockCopy(bytes, at, part, 0, length);
        DataWriter writer = new DataWriter();
        writer.WriteBytes(part);
        return writer.DetachBuffer();
    }

    // ---- bytes ---------------------------------------------------------------

    static void Send(char type, int id, byte[] body)
    {
        byte[] message = new byte[9 + body.Length];
        message[0] = (byte)type;
        WriteInt(message, 1, id);
        WriteInt(message, 5, body.Length);
        System.Buffer.BlockCopy(body, 0, message, 9, body.Length);
        try
        {
            lock (OutLock) { Out.Write(message, 0, message.Length); Out.Flush(); }
        }
        catch (IOException) { Environment.Exit(0); } // the JVM has gone
    }

    static bool ReadFully(Stream input, byte[] into, int length)
    {
        int read = 0;
        while (read < length)
        {
            int n = input.Read(into, read, length - read);
            if (n <= 0) return false;
            read += n;
        }
        return true;
    }

    static byte[] Text(string s) { return Encoding.UTF8.GetBytes(s); }

    static string Why(Exception e)
    {
        AggregateException many = e as AggregateException;
        return (many != null && many.InnerException != null ? many.InnerException : e).Message.Trim();
    }

    static int ReadInt(byte[] b, int at)
    {
        return (b[at] << 24) | (b[at + 1] << 16) | (b[at + 2] << 8) | b[at + 3];
    }

    static ulong ReadLong(byte[] b, int at)
    {
        ulong v = 0;
        for (int i = 0; i < 8; i++) v = (v << 8) | b[at + i];
        return v;
    }

    static void WriteInt(byte[] b, int at, int v)
    {
        for (int i = 0; i < 4; i++) b[at + i] = (byte)(v >> (24 - 8 * i));
    }

    static void WriteLong(byte[] b, int at, ulong v)
    {
        for (int i = 0; i < 8; i++) b[at + i] = (byte)(v >> (56 - 8 * i));
    }
}
