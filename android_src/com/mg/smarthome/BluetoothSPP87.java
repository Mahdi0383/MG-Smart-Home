package com.mg.smarthome;

import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothSocket;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Minimal RFCOMM transport following Kai Morich SerialSocket's connection path.
 * No discovery cancellation, no reflection/channel fallback, no extra socket
 * wrappers: create secure SPP socket -> connect -> read/write raw bytes.
 */
public final class BluetoothSPP87 implements Runnable {
    private static final String TAG = "MG-SMART-HOME-SPP-87";
    private static final String BUILD_ID = "MG_SPP_BUILD_87";
    private static final UUID BLUETOOTH_SPP =
        UUID.fromString("00001101-0000-1000-8000-00805F9B34FB");

    private final BluetoothDevice device;
    private final Handler main = new Handler(Looper.getMainLooper());
    private volatile BluetoothSPP87Listener listener;
    private volatile BluetoothSocket socket;
    private volatile boolean connected;
    private volatile boolean closing;
    private ExecutorService executor;
    private final StringBuilder line = new StringBuilder();

    public BluetoothSPP87(Context context, String address, BluetoothSPP87Listener listener) {
        if (context == null) throw new IllegalArgumentException("context is null");
        this.listener = listener;
        device = android.bluetooth.BluetoothAdapter.getDefaultAdapter().getRemoteDevice(address);
    }

    public synchronized void start() {
        if (executor != null || connected) return;
        closing = false;
        post(() -> {
            BluetoothSPP87Listener l = listener;
            if (l != null) l.onSppConnecting();
        });
        executor = Executors.newSingleThreadExecutor();
        executor.submit(this);
    }

    @Override public void run() {
        String stage = "PREFLIGHT";
        try {
            // Match Serial Bluetooth Terminal's bonded Classic-device selection.
            android.bluetooth.BluetoothAdapter adapter =
                android.bluetooth.BluetoothAdapter.getDefaultAdapter();
            if (adapter == null) throw new IOException("NO_ADAPTER");
            if (!adapter.isEnabled()) throw new IOException("BT_OFF");
            // Do not reject based on getType(): some Android/OEM stacks report
            // bonded serial modules as LE/unknown even when Classic RFCOMM SPP works.
            // The SPP UUID + createRfcommSocketToServiceRecord() is the real transport test.
            if (device.getBondState() != BluetoothDevice.BOND_BONDED)
                throw new IOException("NOT_PAIRED");
            Log.i(TAG, BUILD_ID + " | Preflight OK; name=" + device.getName()
                + " address=" + device.getAddress()
                + " bond=" + device.getBondState()
                + " type=" + device.getType());

            // First try authenticated/encrypted SPP. Some HC-05/HC-06 firmware
            // and Android stacks fail during SDP/authentication on this path with
            // "read failed ... read ret: -1". Retry using Android's insecure SPP
            // socket (same SPP UUID); this is still RFCOMM serial, not BLE.
            stage = "CREATE_SECURE_SPP_SOCKET";
            socket = device.createRfcommSocketToServiceRecord(BLUETOOTH_SPP);
            stage = "RFCOMM_SECURE_CONNECT";
            Exception secureFailure = null;
            try {
                Log.i(TAG, "Trying secure RFCOMM SPP");
                socket.connect();
            } catch (Exception secureError) {
                secureFailure = secureError;
                Log.w(TAG, "Secure SPP failed; retrying insecure RFCOMM SPP", secureError);
                closeSocket();
                stage = "CREATE_INSECURE_SPP_SOCKET";
                socket = device.createInsecureRfcommSocketToServiceRecord(BLUETOOTH_SPP);
                stage = "RFCOMM_INSECURE_CONNECT";
                try {
                    socket.connect();
                } catch (Exception insecureError) {
                    insecureError.addSuppressed(secureFailure);
                    throw insecureError;
                }
            }
            Log.i(TAG, "RFCOMM SPP connected successfully");
            connected = true;
            post(() -> {
                BluetoothSPP87Listener l = listener;
                if (l != null) l.onConnected();
            });
        } catch (Exception e) {
            connected = false;
            Log.e(TAG, "Connection failed at " + stage, e);
            final String message = stage + " | " + detail(e);
            closeSocket();
            post(() -> {
                BluetoothSPP87Listener l = listener;
                if (l != null) l.onConnectError(message);
            });
            shutdownExecutor();
            return;
        }

        byte[] buffer = new byte[1024];
        try {
            while (connected && !closing) {
                int count = socket.getInputStream().read(buffer);
                if (count < 0) throw new IOException("REMOTE_CLOSED");
                for (int i = 0; i < count; i++) {
                    int ch = buffer[i] & 0xff;
                    if (ch == 10 || ch == 13) {
                        if (line.length() > 0) {
                            final String received = line.toString();
                            line.setLength(0);
                            post(() -> {
                                BluetoothSPP87Listener l = listener;
                                if (l != null) l.onLine(received);
                            });
                        }
                    } else if (line.length() < 2048) {
                        line.append((char) ch);
                    }
                }
            }
        } catch (Exception e) {
            if (!closing) {
                final String message = "READ | " + detail(e);
                post(() -> {
                    BluetoothSPP87Listener l = listener;
                    if (l != null) l.onDisconnected(message);
                });
            }
        } finally {
            connected = false;
            closeSocket();
            shutdownExecutor();
        }
    }

    public void write(String command) throws IOException {
        BluetoothSocket s = socket;
        if (!connected || s == null) throw new IOException("NOT_CONNECTED");
        OutputStream out = s.getOutputStream();
        out.write((command + "\r\n").getBytes(StandardCharsets.UTF_8));
        out.flush();
    }

    public void attach(BluetoothSPP87Listener newListener) {
        listener = newListener;
    }

    public void detach() {
        listener = null;
    }

    public void close() {
        closing = true;
        connected = false;
        closeSocket();
        shutdownExecutor();
        post(() -> {
            BluetoothSPP87Listener l = listener;
            if (l != null) l.onDisconnected("");
        });
    }

    private void closeSocket() {
        BluetoothSocket s = socket;
        socket = null;
        if (s != null) try { s.close(); } catch (Exception ignored) {}
    }

    private synchronized void shutdownExecutor() {
        ExecutorService e = executor;
        executor = null;
        if (e != null) e.shutdownNow();
    }

    private void post(Runnable action) {
        main.post(action);
    }

    private String detail(Exception e) {
        // Preserve the complete exception and stack trace in the on-screen log.
        StringWriter trace = new StringWriter();
        e.printStackTrace(new PrintWriter(trace));
        StringBuilder causes = new StringBuilder(trace.toString());
        Throwable cause = e.getCause();
        while (cause != null) {
            causes.append("\nCaused by: ")
                .append(cause.getClass().getName())
                .append(": ")
                .append(cause.getMessage());
            cause = cause.getCause();
        }
        return causes.toString();
    }
}
