package com.mg.smarthome;

import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothSocket;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Build;
import android.util.Log;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * MG adaptation of Kai Morich SimpleBluetoothTerminal SerialSocket (MIT).
 * Secure RFCOMM/SPP, asynchronous connect/read, receiver-backed disconnect,
 * and explicit close/unregister lifecycle.
 */
public final class MGSerialSocket {
    private static final String TAG = "MGSerialSocket";
    private static final UUID SPP_UUID =
        UUID.fromString("00001101-0000-1000-8000-00805F9B34FB");
    private final Context context;
    private final BluetoothDevice device;
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private volatile MGSerialListener listener;
    private volatile BluetoothSocket socket;
    private volatile boolean connected;
    private volatile boolean closing;
    private boolean receiverRegistered;
    private final BroadcastReceiver disconnectReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent intent) {
            if (BluetoothDevice.ACTION_ACL_DISCONNECTED.equals(intent.getAction())) {
                fail(new IOException("BLUETOOTH_ACL_DISCONNECTED"));
            }
        }
    };

    public MGSerialSocket(Context context, BluetoothDevice device) {
        if (context == null || device == null) throw new IllegalArgumentException("context/device is null");
        this.context = context.getApplicationContext();
        this.device = device;
    }

    public synchronized void connect(MGSerialListener listener) {
        if (this.listener != null || connected) throw new IllegalStateException("Socket already active");
        this.listener = listener;
        closing = false;
        IntentFilter filter = new IntentFilter(BluetoothDevice.ACTION_ACL_DISCONNECTED);
        if (Build.VERSION.SDK_INT >= 33)
            context.registerReceiver(disconnectReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
        else
            context.registerReceiver(disconnectReceiver, filter);
        receiverRegistered = true;
        executor.submit(() -> {
            try {
                BluetoothSocket candidate = device.createRfcommSocketToServiceRecord(SPP_UUID);
                socket = candidate;
                candidate.connect();
                if (closing) throw new IOException("CLOSED_DURING_CONNECT");
                connected = true;
                MGSerialListener l = this.listener;
                if (l != null) l.onSerialConnect();
                InputStream in = candidate.getInputStream();
                byte[] buffer = new byte[1024];
                while (!closing && connected) {
                    int count = in.read(buffer);
                    if (count < 0) throw new IOException("REMOTE_CLOSED");
                    if (count > 0) {
                        byte[] data = new byte[count];
                        System.arraycopy(buffer, 0, data, 0, count);
                        MGSerialListener current = this.listener;
                        if (current != null) current.onSerialRead(data);
                    }
                }
            } catch (Exception e) {
                if (!closing) {
                    if (!connected) {
                        MGSerialListener l = this.listener;
                        if (l != null) l.onSerialConnectError(e);
                    } else {
                        MGSerialListener l = this.listener;
                        if (l != null) l.onSerialIoError(e);
                    }
                }
            } finally {
                connected = false;
                closeSocket();
                unregisterReceiver();
                executor.shutdown();
            }
        });
    }

    public synchronized void write(byte[] data) throws IOException {
        BluetoothSocket current = socket;
        if (!connected || current == null) throw new IOException("NOT_CONNECTED");
        OutputStream out = current.getOutputStream();
        out.write(data);
        out.flush();
    }

    public synchronized void disconnect() {
        closing = true;
        connected = false;
        listener = null;
        closeSocket();
        unregisterReceiver();
        executor.shutdownNow();
    }

    private void fail(Exception e) {
        MGSerialListener l = listener;
        if (l != null && connected) l.onSerialIoError(e);
        disconnect();
    }

    private synchronized void closeSocket() {
        BluetoothSocket current = socket;
        socket = null;
        if (current != null) try { current.close(); } catch (IOException e) {
            Log.w(TAG, "Socket close", e);
        }
    }

    private synchronized void unregisterReceiver() {
        if (receiverRegistered) {
            try { context.unregisterReceiver(disconnectReceiver); }
            catch (IllegalArgumentException ignored) {}
            receiverRegistered = false;
        }
    }
}
