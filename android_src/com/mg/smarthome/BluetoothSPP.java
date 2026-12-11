package com.mg.smarthome;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothSocket;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Handler;
import android.os.Looper;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * MG's complete serial lifecycle adapter, following Kai Morich's
 * SerialSocket -> SerialService -> UI listener pattern:
 * asynchronous RFCOMM connect, raw byte streams, main-thread callbacks,
 * attach/detach event buffering, explicit disconnect and ACL disconnect handling.
 */
public final class BluetoothSPP implements Runnable {
    private static final UUID SPP_UUID =
        UUID.fromString("00001101-0000-1000-8000-00805F9B34FB");

    private final Context context;
    private final BluetoothDevice device;
    private final String address;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Object lock = new Object();
    private final ArrayDeque<Event> pending = new ArrayDeque<>();

    private BluetoothSPPListener listener;
    private BluetoothSocket socket;
    private InputStream input;
    private OutputStream output;
    private ExecutorService executor;
    private volatile boolean connecting;
    private volatile boolean connected;
    private volatile boolean closing;
    private boolean receiverRegistered;
    private final StringBuilder receiveLine = new StringBuilder();

    private static final class Event {
        final int type;
        final String value;
        Event(int type, String value) { this.type = type; this.value = value; }
    }

    private final BroadcastReceiver disconnectReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent intent) {
            if (!BluetoothDevice.ACTION_ACL_DISCONNECTED.equals(intent.getAction())) return;
            BluetoothDevice gone = intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE);
            if (gone != null && address.equalsIgnoreCase(gone.getAddress()))
                handleIoFailure("REMOTE_DISCONNECTED");
        }
    };

    public BluetoothSPP(Context suppliedContext, String address, BluetoothSPPListener listener) {
        if (suppliedContext == null) throw new IllegalArgumentException("context is null");
        this.context = suppliedContext.getApplicationContext();
        this.address = address;
        this.listener = listener;
        BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
        if (adapter == null) throw new IllegalStateException("NO_ADAPTER");
        this.device = adapter.getRemoteDevice(address);
    }

    /** SerialService.attach(): bind the UI listener and replay queued lifecycle/data events. */
    public void attach(BluetoothSPPListener newListener) {
        if (Looper.myLooper() != Looper.getMainLooper())
            throw new IllegalStateException("attach must run on main thread");
        synchronized (lock) {
            listener = newListener;
            while (!pending.isEmpty()) dispatchLocked(pending.removeFirst());
        }
    }

    /** SerialService.detach(): retain the socket and buffer events while UI is away. */
    public void detach() {
        if (Looper.myLooper() != Looper.getMainLooper())
            throw new IllegalStateException("detach must run on main thread");
        synchronized (lock) { listener = null; }
    }

    public synchronized void start() {
        if (connecting || connected) return;
        if (device.getBondState() != BluetoothDevice.BOND_BONDED) {
            postEvent(3, "NOT_PAIRED");
            return;
        }
        closing = false;
        connecting = true;
        registerDisconnectReceiver();
        postEvent(1, "");
        executor = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "MG-SPP-SerialSocket");
            t.setDaemon(true);
            return t;
        });
        executor.submit(this);
    }

    private void registerDisconnectReceiver() {
        if (receiverRegistered) return;
        try {
            context.registerReceiver(disconnectReceiver,
                new IntentFilter(BluetoothDevice.ACTION_ACL_DISCONNECTED));
            receiverRegistered = true;
        } catch (Exception e) {
            postEvent(3, "RECEIVER | " + detail(e));
        }
    }

    private synchronized void unregisterDisconnectReceiver() {
        if (!receiverRegistered) return;
        try { context.unregisterReceiver(disconnectReceiver); }
        catch (Exception ignored) {}
        receiverRegistered = false;
    }

    @Override public void run() {
        BluetoothSocket candidate = null;
        try {
            // Android recommends stopping discovery before RFCOMM connect.
            // Discovery can keep the controller busy and cause connect() to fail
            // with "read failed, socket might closed or timeout".
            BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
            if (adapter == null || !adapter.isEnabled())
                throw new IOException("BT_OFF");
            try {
                if (adapter.isDiscovering()) adapter.cancelDiscovery();
            } catch (SecurityException e) {
                throw new IOException("BLUETOOTH_PERMISSION", e);
            }
            candidate = device.createRfcommSocketToServiceRecord(SPP_UUID);
            synchronized (this) { socket = candidate; }
            candidate.connect();
            InputStream in = candidate.getInputStream();
            OutputStream out = candidate.getOutputStream();
            synchronized (this) {
                if (closing) throw new IOException("CANCELLED");
                input = in;
                output = out;
                connecting = false;
                connected = true;
            }
            postEvent(2, "");
        } catch (Exception e) {
            synchronized (this) { connecting = false; connected = false; }
            postEvent(3, "CONNECT | " + detail(e));
            closeTransport();
            return;
        }

        byte[] buffer = new byte[1024];
        try {
            while (connected && !closing) {
                int count = input.read(buffer);
                if (count < 0) throw new IOException("REMOTE_CLOSED");
                if (count > 0) consume(buffer, count);
            }
        } catch (Exception e) {
            if (!closing) handleIoFailure("READ | " + detail(e));
        } finally {
            synchronized (this) { connected = false; connecting = false; }
            closeTransport();
        }
    }

    private void consume(byte[] bytes, int count) {
        for (int i = 0; i < count; i++) {
            int ch = bytes[i] & 0xff;
            if (ch == 10 || ch == 13) {
                if (receiveLine.length() > 0) {
                    postEvent(5, receiveLine.toString());
                    receiveLine.setLength(0);
                }
            } else if (receiveLine.length() < 2048) {
                receiveLine.append((char) ch);
            }
        }
    }

    /** SerialService.write(): send raw bytes, without an application-level protocol. */
    public void write(String command) throws IOException {
        OutputStream stream;
        synchronized (this) {
            if (!connected || output == null) throw new IOException("NOT_CONNECTED");
            stream = output;
        }
        stream.write((command + "\r\n").getBytes(StandardCharsets.UTF_8));
        stream.flush();
    }

    public void close() {
        closing = true;
        synchronized (this) { connected = false; connecting = false; }
        closeTransport();
        ExecutorService old;
        synchronized (this) { old = executor; executor = null; }
        if (old != null) old.shutdownNow();
        unregisterDisconnectReceiver();
        postEvent(6, "");
    }

    private void handleIoFailure(String reason) {
        if (closing) return;
        closing = true;
        synchronized (this) { connected = false; connecting = false; }
        postEvent(6, reason);
        closeTransport();
        unregisterDisconnectReceiver();
    }

    private synchronized void closeTransport() {
        try { if (input != null) input.close(); } catch (Exception ignored) {}
        try { if (output != null) output.close(); } catch (Exception ignored) {}
        try { if (socket != null) socket.close(); } catch (Exception ignored) {}
        input = null;
        output = null;
        socket = null;
    }

    private String detail(Exception e) {
        String m = e.getMessage();
        String s = e.getClass().getSimpleName() + (m == null ? "" : ": " + m);
        s = s.replace('\n', ' ').replace('\r', ' ');
        return s.length() > 150 ? s.substring(0, 150) : s;
    }

    private void postEvent(int type, String value) {
        main.post(() -> {
            synchronized (lock) {
                if (listener == null) {
                    // Coalesce serial input to avoid an unbounded queue while UI is detached.
                    if (type == 5 && !pending.isEmpty() && pending.peekLast().type == 5) {
                        Event old = pending.removeLast();
                        String merged = old.value + value;
                        pending.addLast(new Event(5, merged.length() > 8192 ? merged.substring(merged.length()-8192) : merged));
                    } else {
                        if (pending.size() >= 128) pending.removeFirst();
                        pending.addLast(new Event(type, value));
                    }
                } else {
                    dispatchLocked(new Event(type, value));
                }
            }
        });
    }

    private void dispatchLocked(Event e) {
        if (listener == null) return;
        try {
            switch (e.type) {
                case 1: listener.onSppConnecting(); break;
                case 2: listener.onConnected(); break;
                case 3: listener.onConnectError(e.value); break;
                case 5: listener.onLine(e.value); break;
                case 6: listener.onDisconnected(e.value); break;
            }
        } catch (Exception ignored) {}
    }
}
