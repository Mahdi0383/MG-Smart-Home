package com.mg.smarthome;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothSocket;
import android.content.Context;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.UUID;

public final class BluetoothSPP {
    private static final UUID SPP_UUID =
        UUID.fromString("00001101-0000-1000-8000-00805F9B34FB");

    private final Context context;
    private final String address;
    private final BluetoothSPPListener listener;
    private volatile BluetoothSocket socket;
    private volatile boolean running;
    private volatile boolean connected;
    private final StringBuilder line = new StringBuilder();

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

    private BluetoothSocket tryConnect(BluetoothDevice device, int mode) throws Exception {
        BluetoothSocket candidate = null;
        String methodName = "RFCOMM";
        try {
            if (mode == 0) {
                methodName = "secure SPP";
                candidate = device.createRfcommSocketToServiceRecord(SPP_UUID);
            } else if (mode == 1) {
                methodName = "insecure SPP";
                candidate = device.createInsecureRfcommSocketToServiceRecord(SPP_UUID);
            } else {
                methodName = "RFCOMM channel 1";
                Method method = device.getClass().getMethod("createRfcommSocket", int.class);
                candidate = (BluetoothSocket) method.invoke(device, 1);
            }
            socket = candidate;
            candidate.connect();
            return candidate;
        } catch (Exception e) {
            if (candidate != null) {
                try { candidate.close(); } catch (Exception ignored) {}
            }
            if (socket == candidate) socket = null;
            Throwable cause = e;
            while (cause.getCause() != null && cause.getCause() != cause) cause = cause.getCause();
            String detail = cause.getClass().getName() + ": " +
                (cause.getMessage() == null ? "(no detail)" : cause.getMessage());
            throw new IOException(methodName + " failed -> " + detail, e);
        }
    }

    private void connectAndRead() {
        try {
            BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
            if (adapter == null) throw new IOException("Bluetooth adapter unavailable");
            if (!adapter.isEnabled()) throw new IOException("Bluetooth is disabled");
            BluetoothDevice device = adapter.getRemoteDevice(address);
            try { adapter.cancelDiscovery(); } catch (SecurityException ignored) {}

            BluetoothSocket active = null;
            StringBuilder failures = new StringBuilder();
            for (int mode = 0; mode < 3 && active == null; mode++) {
                try {
                    active = tryConnect(device, mode);
                } catch (Exception e) {
                    if (failures.length() > 0) failures.append(" | ");
                    failures.append(e.getMessage());
                }
            }
            if (active == null) {
                throw new IOException("All SPP connection methods failed: " + failures);
            }

            connected = true;
            running = true;
            listener.onConnected();

            InputStream input = active.getInputStream();
            byte[] buffer = new byte[1024];
            while (running) {
                int count = input.read(buffer);
                if (count < 0) throw new IOException("Remote device closed the SPP stream");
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
            String message = e.getClass().getName() + ": " +
                (e.getMessage() == null ? "(no detail)" : e.getMessage());
            if (!connected) listener.onConnectError(message);
            else if (running) listener.onDisconnected(message);
        } finally {
            running = false;
            connected = false;
            closeSocket();
        }
    }

    public synchronized void write(String command) throws IOException {
        BluetoothSocket current = socket;
        if (!connected || current == null) throw new IOException("SPP socket is not connected");
        OutputStream output = current.getOutputStream();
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
