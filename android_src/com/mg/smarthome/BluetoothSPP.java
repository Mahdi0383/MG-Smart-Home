package com.mg.smarthome;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothSocket;
import android.content.Context;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/*
 * SPP transport modeled on Kai Morich's SerialSocket:
 * secure RFCOMM + standard SPP UUID, connect/read on one worker,
 * raw stream read and direct byte writes. No application protocol.
 */
public final class BluetoothSPP {
    private static final UUID SPP_UUID =
        UUID.fromString("00001101-0000-1000-8000-00805F9B34FB");

    private final String address;
    private final BluetoothSPPListener listener;
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private volatile BluetoothSocket socket;
    private volatile boolean running;
    private volatile boolean connected;
    private volatile boolean started;
    private final StringBuilder line = new StringBuilder();

    public BluetoothSPP(Context context, String address, BluetoothSPPListener listener) {
        // Keep constructor compatible with the Python/Kivy bridge.
        this.address = address;
        this.listener = listener;
    }

    // Equivalent to SerialSocket.connect(listener): queue the blocking
    // RFCOMM connect and receive loop away from the Android UI thread.
    public synchronized void start() {
        if (started) return;
        started = true;
        executor.submit(this::run);
    }

    private String diagnostic(Exception e) {
        String name = e.getClass().getSimpleName();
        String message = e.getMessage();
        if (message == null || message.trim().isEmpty()) return name;
        String detail = name + ": " + message.replace('\n', ' ').replace('\r', ' ');
        return detail.length() > 90 ? detail.substring(0, 90) : detail;
    }

    private void run() {
        try {
            BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
            if (adapter == null) throw new IOException("NO_ADAPTER");
            if (!adapter.isEnabled()) throw new IOException("BT_OFF");

            // Like Serial Bluetooth Terminal: connect to an already bonded
            // device; pairing is handled by Android settings, not the SPP layer.
            BluetoothDevice device = adapter.getRemoteDevice(address);
            if (device.getBondState() != BluetoothDevice.BOND_BONDED)
                throw new IOException("NOT_PAIRED");

            adapter.cancelDiscovery();
            listener.onSppConnecting();

            // Same secure RFCOMM socket creation used by SerialSocket.java.
            BluetoothSocket active = device.createRfcommSocketToServiceRecord(SPP_UUID);
            socket = active;
            active.connect();

            connected = true;
            running = true;
            listener.onConnected();

            // SerialSocket forwards raw InputStream data. We retain only a
            // lightweight CR/LF line adapter for the existing MG status UI.
            InputStream input = active.getInputStream();
            byte[] buffer = new byte[1024];
            while (running) {
                int count = input.read(buffer);
                if (count < 0) throw new IOException("remote stream closed");
                if (count == 0) continue;
                for (int i = 0; i < count; i++) {
                    int ch = buffer[i] & 0xff;
                    if (ch == 10 || ch == 13) {
                        if (line.length() > 0) {
                            listener.onLine(line.toString());
                            line.setLength(0);
                        }
                    } else if (line.length() < 2048) {
                        line.append((char) ch);
                    }
                }
            }
        } catch (Exception e) {
            String detail = diagnostic(e);
            String lower = detail.toLowerCase();
            String code;
            if (lower.contains("securityexception") || lower.contains("permission")) code = "PERMISSION";
            else if (lower.contains("no_adapter")) code = "NO_ADAPTER";
            else if (lower.contains("bt_off")) code = "BT_OFF";
            else if (lower.contains("not_paired")) code = "NOT_PAIRED";
            else if (lower.contains("timeout") || lower.contains("timed out") ||
                     lower.contains("read failed")) code = "SPP_TIMEOUT";
            else if (lower.contains("auth") || lower.contains("bond")) code = "AUTH";
            else if (lower.contains("refused")) code = "REFUSED";
            else if (lower.contains("socket") || lower.contains("rfcomm") ||
                     lower.contains("ioexception")) code = "SOCKET";
            else code = "UNKNOWN";
            String message = code + " | " + detail;
            if (!connected) listener.onConnectError(message);
            else if (running) listener.onDisconnected(message);
        } finally {
            running = false;
            connected = false;
            closeSocket();
        }
    }

    // Equivalent to SerialSocket.write(byte[]): direct bytes to OutputStream.
    // CRLF matches Serial Bluetooth Terminal's default line ending.
    public synchronized void write(String command) throws IOException {
        BluetoothSocket current = socket;
        if (!connected || current == null) throw new IOException("not connected");
        OutputStream output = current.getOutputStream();
        output.write((command + "\r\n").getBytes(StandardCharsets.UTF_8));
        output.flush();
    }

    public synchronized void close() {
        running = false;
        closeSocket();
        executor.shutdownNow();
    }

    private synchronized void closeSocket() {
        BluetoothSocket current = socket;
        socket = null;
        if (current != null) {
            try { current.close(); } catch (Exception ignored) {}
        }
    }
}
