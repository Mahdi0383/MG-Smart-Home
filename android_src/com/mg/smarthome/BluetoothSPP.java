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
        try {
            if (mode == 0) candidate = device.createRfcommSocketToServiceRecord(SPP_UUID);
            else if (mode == 1) candidate = device.createInsecureRfcommSocketToServiceRecord(SPP_UUID);
            else {
                Method method = device.getClass().getMethod("createRfcommSocket", int.class);
                candidate = (BluetoothSocket) method.invoke(device, 1);
            }
            socket = candidate;
            candidate.connect();
            return candidate;
        } catch (Exception e) {
            if (candidate != null) try { candidate.close(); } catch (Exception ignored) {}
            if (socket == candidate) socket = null;
            throw e;
        }
    }

    private String errorCode(Throwable error) {
        StringBuilder all = new StringBuilder();
        for (Throwable t = error; t != null; t = t.getCause()) {
            all.append(' ').append(t.getClass().getName()).append(' ')
               .append(t.getMessage() == null ? "" : t.getMessage());
        }
        String s = all.toString().toLowerCase();
        if (s.contains("securityexception") || s.contains("permission")) return "PERMISSION";
        if (s.contains("no_adapter")) return "NO_ADAPTER";
        if (s.contains("not_paired")) return "NOT_PAIRED";
        if (s.contains("bluetooth is off") || s.contains("disabled") || s.contains("bt_off")) return "BT_OFF";
        if (s.contains("timeout") || s.contains("timed out") ||
            s.contains("read ret:-1") || s.contains("read failed")) return "TIMEOUT";
        if (s.contains("auth") || s.contains("bond") || s.contains("pair")) return "AUTH";
        if (s.contains("busy") || s.contains("in use")) return "BUSY";
        if (s.contains("refused")) return "REFUSED";
        if (s.contains("socket") || s.contains("rfcomm") || s.contains("ioexception")) return "SOCKET";
        return "UNKNOWN";
    }

    private void connectAndRead() {
        try {
            BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
            if (adapter == null) throw new IOException("NO_ADAPTER");
            if (!adapter.isEnabled()) throw new IOException("BT_OFF");
            BluetoothDevice device = adapter.getRemoteDevice(address);
            if (device.getBondState() != BluetoothDevice.BOND_BONDED)
                throw new IOException("NOT_PAIRED");
            adapter.cancelDiscovery();

            BluetoothSocket active = null;
            StringBuilder failures = new StringBuilder();
            for (int mode = 0; mode < 3 && active == null; mode++) {
                try { active = tryConnect(device, mode); }
                catch (Exception e) {
                    failures.append(' ').append(e.getClass().getName()).append(' ')
                            .append(e.getMessage() == null ? "" : e.getMessage());
                }
            }
            if (active == null) {
                listener.onConnectError(errorCode(new IOException(failures.toString())));
                return;
            }

            connected = true;
            running = true;
            listener.onConnected();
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
                    } else if (line.length() < 2048) line.append((char) ch);
                }
            }
        } catch (Exception e) {
            String code = errorCode(e);
            if (!connected) listener.onConnectError(code);
            else if (running) listener.onDisconnected(code);
        } finally {
            running = false;
            connected = false;
            closeSocket();
        }
    }

    public synchronized void write(String command) throws IOException {
        BluetoothSocket current = socket;
        if (!connected || current == null) throw new IOException("not connected");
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
        if (current != null) try { current.close(); } catch (Exception ignored) {}
    }
}
