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

/**
 * Minimal Bluetooth Classic SPP transport following Kai Morich's
 * SerialSocket connection sequence: bonded device, secure RFCOMM,
 * socket.connect(), then raw input/output streams.
 *
 * No insecure socket, reflection channel, or custom protocol is used.
 */
public final class BluetoothSPP implements Runnable {
    private static final UUID SPP_UUID =
        UUID.fromString("00001101-0000-1000-8000-00805F9B34FB");

    private final Context context;
    private final String address;
    private final BluetoothSPPListener listener;

    private volatile BluetoothSocket socket;
    private volatile boolean connected;
    private volatile boolean running;
    private volatile boolean started;
    private final StringBuilder line = new StringBuilder();

    public BluetoothSPP(Context context, String address, BluetoothSPPListener listener) {
        this.context = context.getApplicationContext();
        this.address = address;
        this.listener = listener;
    }

    public synchronized void start() {
        if (started) return;
        started = true;
        Thread worker = new Thread(this, "MG-SPP");
        worker.setDaemon(true);
        worker.start();
    }

    private String detail(Exception e) {
        String message = e.getMessage();
        String result = e.getClass().getSimpleName()
            + (message == null ? "" : ": " + message.replace('\n', ' ').replace('\r', ' '));
        return result.length() > 140 ? result.substring(0, 140) : result;
    }

    @Override
    public void run() {
        String phase = "INIT";
        BluetoothSocket local = null;
        try {
            BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
            if (adapter == null) throw new IOException("NO_ADAPTER");
            if (!adapter.isEnabled()) throw new IOException("BT_OFF");

            phase = "GET_DEVICE";
            BluetoothDevice device = adapter.getRemoteDevice(address);
            if (device.getBondState() != BluetoothDevice.BOND_BONDED)
                throw new IOException("NOT_PAIRED");

            listener.onSppConnecting();

            // Deliberately mirrors SerialSocket.java: no reflection,
            // insecure RFCOMM retry, channel probing, or extra handshake.
            phase = "CREATE_SECURE_SPP";
            local = device.createRfcommSocketToServiceRecord(SPP_UUID);
            socket = local;

            phase = "SOCKET_CONNECT";
            local.connect();

            connected = true;
            running = true;
            listener.onConnected();

            phase = "STREAM_READ";
            InputStream input = local.getInputStream();
            byte[] buffer = new byte[1024];
            while (running) {
                int count = input.read(buffer);
                if (count < 0) throw new IOException("REMOTE_CLOSED");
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
            String message = phase + " | " + detail(e);
            if (!connected) {
                listener.onConnectError(message);
            } else if (running) {
                listener.onDisconnected(message);
            }
        } finally {
            running = false;
            connected = false;
            closeSocket();
        }
    }

    public synchronized void write(String command) throws IOException {
        BluetoothSocket current = socket;
        if (!connected || current == null || !current.isConnected())
            throw new IOException("NOT_CONNECTED");
        OutputStream output = current.getOutputStream();
        output.write((command + "\r\n").getBytes(StandardCharsets.UTF_8));
        output.flush();
    }

    public synchronized void close() {
        running = false;
        closeSocket();
    }

    private synchronized void closeSocket() {
        BluetoothSocket current = socket;
        socket = null;
        if (current != null) {
            try { current.close(); } catch (Exception ignored) {}
        }
    }
}
