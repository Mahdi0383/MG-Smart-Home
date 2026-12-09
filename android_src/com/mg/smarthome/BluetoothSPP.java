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

public final class BluetoothSPP {
    private static final UUID SPP_UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB");
    private final Context context;
    private final String address;
    private final BluetoothSPPListener listener;
    private volatile BluetoothSocket socket;
    private volatile boolean running;
    private volatile boolean connected;

    public BluetoothSPP(Context context, String address, BluetoothSPPListener listener) {
        this.context = context.getApplicationContext();
        this.address = address;
        this.listener = listener;
    }

    public void start() {
        Thread worker = new Thread(this::connectAndRead, "MG-Bluetooth-SPP");
        worker.setDaemon(true);
        worker.start();
    }

    private void connectAndRead() {
        try {
            BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
            if (adapter == null || !adapter.isEnabled()) throw new IOException("Bluetooth is disabled");
            BluetoothDevice device = adapter.getRemoteDevice(address);
            // Match common HC-05 terminal behavior: stop discovery and try
            // insecure RFCOMM first, then fall back to authenticated SPP.
            try { adapter.cancelDiscovery(); } catch (Exception ignored) {}
            BluetoothSocket candidate = null;
            try {
                candidate = device.createInsecureRfcommSocketToServiceRecord(SPP_UUID);
                socket = candidate;
                candidate.connect();
            } catch (Exception insecureError) {
                try { if (candidate != null) candidate.close(); } catch (Exception ignored) {}
                candidate = device.createRfcommSocketToServiceRecord(SPP_UUID);
                socket = candidate;
                candidate.connect();
            }
            connected = true;
            running = true;
            listener.onConnected();

            InputStream input = candidate.getInputStream();
            byte[] buffer = new byte[512];
            StringBuilder line = new StringBuilder();
            while (running) {
                int count = input.read(buffer);
                if (count < 0) throw new IOException("Remote device closed the SPP stream");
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
            String message = e.getClass().getSimpleName() + ": " +
                (e.getMessage() == null ? "Bluetooth operation failed" : e.getMessage());
            if (!connected) listener.onConnectError(message);
            else if (running) listener.onDisconnected(message);
        } finally {
            running = false;
            connected = false;
            closeSocket();
        }
    }

    public synchronized void write(String command) throws IOException {
        if (!connected || socket == null) throw new IOException("SPP socket is not connected");
        OutputStream output = socket.getOutputStream();
        output.write((command + "\n").getBytes(StandardCharsets.UTF_8));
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
