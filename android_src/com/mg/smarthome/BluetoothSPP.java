package com.mg.smarthome;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothSocket;
import android.content.Context;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * MG adapter for Kai Morich Simple Bluetooth Terminal's SerialSocket flow.
 * Secure RFCOMM SPP -> asynchronous socket.connect() -> raw stream read/write.
 * Python/Kivy UI and the Arduino command format remain unchanged.
 */
public final class BluetoothSPP implements Runnable {
    private static final UUID BLUETOOTH_SPP =
        UUID.fromString("00001101-0000-1000-8000-00805F9B34FB");

    private final Context context;
    private final String address;
    private final BluetoothSPPListener listener;
    private final ExecutorService executor = Executors.newSingleThreadExecutor();

    private volatile BluetoothSocket socket;
    private volatile boolean connected;
    private volatile boolean started;
    private final StringBuilder line = new StringBuilder();

    public BluetoothSPP(Context context, String address, BluetoothSPPListener listener) {
        if (context == null || context instanceof android.app.Activity)
            throw new IllegalArgumentException("expected application context");
        this.context = context;
        this.address = address;
        this.listener = listener;
    }

    /** Same asynchronous single-thread connection model as SerialSocket.connect(). */
    public synchronized void start() {
        if (started) return;
        started = true;
        try {
            BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
            if (adapter == null) throw new IOException("NO_ADAPTER");
            BluetoothDevice device = adapter.getRemoteDevice(address);
            if (device.getBondState() != BluetoothDevice.BOND_BONDED)
                throw new IOException("NOT_PAIRED");
            listener.onSppConnecting();
            executor.submit(this);
        } catch (Exception e) {
            listener.onConnectError("DEVICE | " + detail(e));
        }
    }

    private String detail(Exception e) {
        String message = e.getMessage();
        String value = e.getClass().getSimpleName()
            + (message == null ? "" : ": " + message.replace('\n', ' ').replace('\r', ' '));
        return value.length() > 140 ? value.substring(0, 140) : value;
    }

    @Override
    public void run() {
        try {
            // Exact socket type and UUID used by Kai Morich SerialSocket.
            socket = BluetoothAdapter.getDefaultAdapter()
                .getRemoteDevice(address)
                .createRfcommSocketToServiceRecord(BLUETOOTH_SPP);
            socket.connect();

            // SerialSocket reports connect success after connect() returns.
            connected = true;
            listener.onConnected();

        } catch (Exception e) {
            connected = false;
            listener.onConnectError("SOCKET_CONNECT | " + detail(e));
            closeSocket();
            return;
        }

        try {
            byte[] buffer = new byte[1024];
            int len;
            // Raw RFCOMM bytes, same read loop as the reference implementation.
            while (connected) {
                len = socket.getInputStream().read(buffer);
                if (len < 0) throw new IOException("REMOTE_CLOSED");
                byte[] data = Arrays.copyOf(buffer, len);
                consume(data);
            }
        } catch (Exception e) {
            if (connected) listener.onDisconnected("STREAM_READ | " + detail(e));
        } finally {
            connected = false;
            closeSocket();
        }
    }

    private void consume(byte[] data) {
        for (byte b : data) {
            int ch = b & 0xff;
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

    /** Direct byte-stream write; CRLF matches the current Arduino readStringUntil/trim. */
    public synchronized void write(String command) throws IOException {
        if (!connected || socket == null)
            throw new IOException("NOT_CONNECTED");
        OutputStream output = socket.getOutputStream();
        output.write((command + "\r\n").getBytes(StandardCharsets.UTF_8));
    }

    public synchronized void close() {
        connected = false;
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
