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
        Exception secureFailure = null;
        Exception insecureFailure = null;
        try {
            // Attempt 1: authenticated SPP using the standard UUID (reference behavior).
            current = device.createRfcommSocketToServiceRecord(SPP_UUID);
            socket = current;
            reportDiagnostic("SPP_ATTEMPT_SECURE_SDP");
            current.connect();
            reportDiagnostic("SPP_SECURE_CONNECTED");
        } catch (Exception e) {
            secureFailure = e;
            closeCandidate(current);
            current = null;
            if (closing) return;
            Log.w(TAG, "Secure SDP SPP failed; trying insecure SDP fallback", e);
        }

        if (current == null && !closing) {
            try {
                // Attempt 2: same SPP UUID, without authenticated-link requirement.
                current = device.createInsecureRfcommSocketToServiceRecord(SPP_UUID);
                socket = current;
                reportDiagnostic("SPP_ATTEMPT_INSECURE_SDP");
                current.connect();
                reportDiagnostic("SPP_INSECURE_CONNECTED");
            } catch (Exception e) {
                insecureFailure = e;
                closeCandidate(current);
                current = null;
                if (closing) return;
                Log.w(TAG, "Insecure SDP SPP failed; trying HC-05 channel-1 fallback", e);
            }
        }

        if (current == null && !closing) {
            try {
                // Attempt 3: HC-05/HC-06 commonly expose SPP on RFCOMM channel 1.
                // This is a compatibility fallback for broken/missing SDP responses.
                java.lang.reflect.Method method =
                    device.getClass().getMethod("createRfcommSocket", int.class);
                current = (BluetoothSocket) method.invoke(device, 1);
                socket = current;
                reportDiagnostic("SPP_ATTEMPT_CHANNEL_1");
                current.connect();
                reportDiagnostic("SPP_CHANNEL_1_CONNECTED");
            } catch (Exception channelFailure) {
                closeCandidate(current);
                current = null;
                String detail = "stage=RFCOMM_ALL_ATTEMPTS_FAILED elapsedMs="
                    + (android.os.SystemClock.elapsedRealtime() - startedAt)
                    + " address=" + device.getAddress()
                    + " secure=" + describe(secureFailure)
                    + " insecure=" + describe(insecureFailure)
                    + " channel1=" + describe(channelFailure);
                Log.e(TAG, detail, channelFailure);
                MGSerialListener currentListener = listener;
                if (currentListener != null && !closing)
                    currentListener.onSerialConnectError(new IOException(detail, channelFailure));
                closeSocket();
                unregisterReceiver();
                return;
            }
        }

        if (current == null || closing) {
            closeSocket();
            unregisterReceiver();
            return;
        }

        socket = current;
        Log.i(TAG, "REFERENCE_SPP_CONNECT_SUCCESS elapsedMs="
            + (android.os.SystemClock.elapsedRealtime() - startedAt));
        connected = true;
        MGSerialListener connectedListener = listener;
        if (connectedListener != null) connectedListener.onSerialConnect();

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

    private void reportDiagnostic(String message) {
        String line = message + " address=" + device.getAddress();
        Log.i(TAG, line);
        MGSerialListener currentListener = listener;
        if (currentListener != null) currentListener.onSerialDiagnostic(line);
    }

    private static String describe(Exception e) {
        if (e == null) return "not_attempted";
        return e.getClass().getSimpleName() + ":" + String.valueOf(e.getMessage());
    }

    private static void closeCandidate(BluetoothSocket candidate) {
        if (candidate != null) {
            try { candidate.close(); } catch (Exception ignored) {}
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
