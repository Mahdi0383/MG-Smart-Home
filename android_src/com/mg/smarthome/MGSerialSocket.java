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
import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.Arrays;
import java.util.UUID;
import java.util.concurrent.ThreadFactory;

/**
 * Minimal MG adaptation of Kai Morich SimpleBluetoothTerminal SerialSocket.
 * The connection sequence intentionally mirrors the reference implementation:
 * create secure SPP socket -> connect -> notify -> read loop.
 */
public final class MGSerialSocket {
    private static final String TAG = "MGSerialSocket";
    private static final UUID SPP_UUID =
        UUID.fromString("00001101-0000-1000-8000-00805F9B34FB");

    private final Context context;
    private final BluetoothDevice device;
    private volatile MGSerialListener listener;
    private volatile BluetoothSocket socket;
    private volatile boolean connected;
    private volatile boolean closing;
    private boolean receiverRegistered;

    private final BroadcastReceiver disconnectReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent intent) {
            if (BluetoothDevice.ACTION_ACL_DISCONNECTED.equals(intent.getAction())) {
                MGSerialListener current = listener;
                if (current != null) current.onSerialIoError(new IOException("background disconnect"));
                disconnect();
            }
        }
    };

    public MGSerialSocket(Context context, BluetoothDevice device) {
        if (context == null || device == null)
            throw new IllegalArgumentException("context/device is null");
        if (context instanceof android.app.Activity)
            throw new IllegalArgumentException("expected non UI context");
        this.context = context;
        this.device = device;
    }

    public void connect(MGSerialListener listener) throws IOException {
        this.listener = listener;
        closing = false;
        IntentFilter filter = new IntentFilter(BluetoothDevice.ACTION_ACL_DISCONNECTED);
        if (Build.VERSION.SDK_INT >= 33)
            context.registerReceiver(disconnectReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
        else
            context.registerReceiver(disconnectReceiver, filter);
        receiverRegistered = true;
        Thread worker = new Thread(this::run, "MG-HC05-SPP");
        worker.setDaemon(true);
        worker.start();
    }

    public synchronized void disconnect() {
        listener = null;
        closing = true;
        connected = false;
        closeSocket();
        unregisterReceiver();
    }

    public synchronized void write(byte[] data) throws IOException {
        if (!connected || socket == null)
            throw new IOException("not connected");
        socket.getOutputStream().write(data);
    }

    private void run() {
        long startedAt = android.os.SystemClock.elapsedRealtime();
        BluetoothSocket current = null;
        try {
            // Keep this sequence identical to the known-working reference app.
            current = device.createRfcommSocketToServiceRecord(SPP_UUID);
            socket = current;
            String begin = "REFERENCE_SPP_CONNECT_BEGIN address=" + device.getAddress()
                + " elapsedMs=" + (android.os.SystemClock.elapsedRealtime() - startedAt);
            Log.i(TAG, begin);
            MGSerialListener diagnosticListener = listener;
            if (diagnosticListener != null) diagnosticListener.onSerialDiagnostic(begin);

            current.connect();

            Log.i(TAG, "REFERENCE_SPP_CONNECT_SUCCESS elapsedMs="
                + (android.os.SystemClock.elapsedRealtime() - startedAt));
            if (listener != null)
                listener.onSerialConnect();
        } catch (Exception e) {
            StringWriter trace = new StringWriter();
            e.printStackTrace(new PrintWriter(trace));
            String detail = "stage=REFERENCE_RFCOMM_CONNECT elapsedMs="
                + (android.os.SystemClock.elapsedRealtime() - startedAt)
                + " address=" + device.getAddress()
                + " exception=" + e.getClass().getName()
                + " message=" + e.getMessage()
                + "\\n" + trace;
            Log.e(TAG, "REFERENCE_SPP_CONNECT_FAILURE " + detail, e);
            MGSerialListener currentListener = listener;
            if (currentListener != null && !closing)
                currentListener.onSerialConnectError(new IOException(detail, e));
            closeSocket();
            unregisterReceiver();
            return;
        }

        connected = true;
        try {
            InputStream in = current.getInputStream();
            byte[] buffer = new byte[1024];
            int len;
            while (!closing) {
                len = in.read(buffer);
                if (len < 0) throw new IOException("remote disconnected");
                byte[] data = Arrays.copyOf(buffer, len);
                MGSerialListener currentListener = listener;
                if (currentListener != null) currentListener.onSerialRead(data);
            }
        } catch (Exception e) {
            connected = false;
            MGSerialListener currentListener = listener;
            if (currentListener != null && !closing) currentListener.onSerialIoError(e);
            closeSocket();
            unregisterReceiver();
        }
    }

    private synchronized void closeSocket() {
        BluetoothSocket current = socket;
        socket = null;
        if (current != null) {
            try { current.close(); } catch (Exception ignored) {}
        }
    }

    private synchronized void unregisterReceiver() {
        if (receiverRegistered) {
            try { context.unregisterReceiver(disconnectReceiver); }
            catch (Exception ignored) {}
            receiverRegistered = false;
        }
    }
}
