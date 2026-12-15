package com.mg.smarthome;

import android.app.Service;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.content.Intent;
import android.os.Binder;
import android.os.Build;
import android.os.IBinder;
import android.os.Handler;
import android.os.Looper;
import java.io.IOException;
import java.util.ArrayDeque;

/** Bound serial service following the reference app's service/binder lifecycle. */
public final class MGSerialService extends Service implements MGSerialListener {
    public final class SerialBinder extends Binder {
        public MGSerialService getService() { return MGSerialService.this; }
    }

    private final IBinder binder = new SerialBinder();
    private final Handler main = new Handler(Looper.getMainLooper());
    private volatile BluetoothSPPListener appListener;
    private MGSerialSocket socket;
    private boolean connecting;
    private boolean connected;
    private final StringBuilder pendingLine = new StringBuilder();
    private final ArrayDeque<Runnable> pendingEvents = new ArrayDeque<>();

    @Override public IBinder onBind(Intent intent) { return binder; }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        return START_NOT_STICKY;
    }

    public void attach(BluetoothSPPListener listener) {
        main.post(() -> {
            appListener = listener;
            while (appListener != null && !pendingEvents.isEmpty())
                pendingEvents.removeFirst().run();
        });
    }

    public void detach() { main.post(() -> appListener = null); }

    public synchronized void connect(String address) throws Exception {
        if (connecting || connected) return;
        BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
        if (adapter == null) throw new IOException("NO_BLUETOOTH_ADAPTER");
        if (!adapter.isEnabled()) throw new IOException("BT_OFF");
        BluetoothDevice device = adapter.getRemoteDevice(address);
        int bond = device.getBondState();
        String diagnostics = "MG_SPP_BUILD_99 | MG_SERIAL_SERVICE | sdk=" + Build.VERSION.SDK_INT
            + " adapter=ON bond=" + bond + " name=" + device.getName()
            + " address=" + device.getAddress() + " type=" + device.getType()
            + " mode=REFERENCE_SERVICE_SECURE_SPP";
        postDiagnostic(diagnostics);
        if (bond != BluetoothDevice.BOND_BONDED)
            throw new IOException("NOT_PAIRED_IN_ANDROID_SETTINGS bond=" + bond);
        connecting = true;
        pendingLine.setLength(0);
        // Do not call adapter.cancelDiscovery() here.
        // On Android 12+ it requires BLUETOOTH_SCAN even for an already-paired device.
        // This app connects to a known paired MAC via RFCOMM/SPP and does not scan.
        socket = new MGSerialSocket(getApplicationContext(), device);
        socket.connect(this);
    }

    public synchronized void write(String command) throws IOException {
        if (!connected || socket == null) throw new IOException("NOT_CONNECTED");
        socket.write((command + "\r\n").getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    public synchronized void disconnect() {
        connecting = false;
        connected = false;
        MGSerialSocket old = socket;
        socket = null;
        if (old != null) old.disconnect();
    }

    @Override public void onSerialDiagnostic(String message) {
        postDiagnostic(message);
    }

    @Override public void onSerialConnect() {
        main.post(() -> {
            synchronized (MGSerialService.this) { connecting = false; connected = true; }
            dispatch(() -> {
                BluetoothSPPListener l = appListener;
                if (l != null) {
                    l.onDiagnostic("SPP_CONNECTED | service=BOUND");
                    l.onConnected();
                }
            });
        });
    }

    @Override public void onSerialConnectError(Exception e) {
        main.post(() -> {
            synchronized (MGSerialService.this) { connecting = false; connected = false; socket = null; }
            dispatch(() -> {
                BluetoothSPPListener l = appListener;
                if (l != null) l.onConnectError("RFCOMM_SECURE_CONNECT | " + e.getClass().getName() + ": " + e.getMessage());
            });
        });
    }

    @Override public void onSerialRead(byte[] data) {
        String text = new String(data, java.nio.charset.StandardCharsets.UTF_8);
        main.post(() -> {
            for (int i = 0; i < text.length(); i++) {
                char ch = text.charAt(i);
                if (ch == '\r' || ch == '\n') {
                    if (pendingLine.length() > 0) {
                        String line = pendingLine.toString();
                        pendingLine.setLength(0);
                        dispatch(() -> {
                            BluetoothSPPListener l = appListener;
                            if (l != null) l.onLine(line);
                        });
                    }
                } else if (pendingLine.length() < 2048) pendingLine.append(ch);
            }
        });
    }

    @Override public void onSerialIoError(Exception e) {
        main.post(() -> {
            synchronized (MGSerialService.this) { connecting = false; connected = false; socket = null; }
            dispatch(() -> {
                BluetoothSPPListener l = appListener;
                if (l != null) l.onDisconnected("SERIAL_IO | " + e.getClass().getName() + ": " + e.getMessage());
            });
        });
    }

    private void postDiagnostic(String message) {
        dispatch(() -> { BluetoothSPPListener l = appListener; if (l != null) l.onDiagnostic(message); });
    }

    private void dispatch(Runnable event) {
        main.post(() -> {
            if (appListener != null) event.run();
            else if (pendingEvents.size() < 256) pendingEvents.addLast(event);
        });
    }

    @Override public synchronized void onDestroy() {
        disconnect();
        appListener = null;
        pendingEvents.clear();
        super.onDestroy();
    }
}
