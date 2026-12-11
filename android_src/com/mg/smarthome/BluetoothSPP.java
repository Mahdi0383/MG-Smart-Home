package com.mg.smarthome;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothSocket;
import android.content.Context;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.lang.reflect.Method;
import java.lang.reflect.InvocationTargetException;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/*
 * Bluetooth Classic SPP transport. Secure RFCOMM is attempted first,
 * exactly as Kai Morich's SerialSocket. Some HC-05 firmware/Android
 * combinations expose the SPP channel as an insecure RFCOMM endpoint,
 * so an insecure SPP retry is made only if the secure attempt fails.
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
        this.address = address;
        this.listener = listener;
    }

    public synchronized void start() {
        if (started) return;
        started = true;
        executor.submit(this::run);
    }

    private Exception rootCause(Exception e) {
        Exception current = e;
        while (true) {
            if (current instanceof InvocationTargetException && ((InvocationTargetException) current).getTargetException() instanceof Exception) {
                current = (Exception) ((InvocationTargetException) current).getTargetException();
                continue;
            }
            if (current.getCause() instanceof Exception && current.getCause() != current) {
                current = (Exception) current.getCause();
                continue;
            }
            return current;
        }
    }

    private String failureCode(Exception error) {
        Exception e = rootCause(error);
        String m = e.getMessage();
        String lower = m == null ? "" : m.toLowerCase();
        if (lower.contains("read failed") || lower.contains("socket might closed")) return "READ_FAILED";
        if (lower.contains("timeout") || lower.contains("timed out")) return "TIMEOUT";
        if (lower.contains("permission") || e.getClass().getSimpleName().contains("Security")) return "PERMISSION";
        if (lower.contains("refused")) return "REFUSED";
        return e.getClass().getSimpleName().toUpperCase();
    }

    private String detail(Exception error) {
        Exception e = rootCause(error);
        String m = e.getMessage();
        String s = e.getClass().getSimpleName() + (m == null ? "" : ": " + m.replace('\n',' ').replace('\r',' '));
        return s.length() > 100 ? s.substring(0, 100) : s;
    }

    private BluetoothSocket openSocket(BluetoothDevice device, boolean secure) throws IOException {
        BluetoothSocket candidate = secure
            ? device.createRfcommSocketToServiceRecord(SPP_UUID)
            : device.createInsecureRfcommSocketToServiceRecord(SPP_UUID);
        socket = candidate;
        candidate.connect();
        return candidate;
    }

    private void run() {
        String phase = "INIT";
        try {
            BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
            if (adapter == null) throw new IOException("NO_ADAPTER");
            if (!adapter.isEnabled()) throw new IOException("BT_OFF");

            BluetoothDevice device = adapter.getRemoteDevice(address);
            if (device.getBondState() != BluetoothDevice.BOND_BONDED)
                throw new IOException("NOT_PAIRED");

            phase = "DISCOVERY";
            adapter.cancelDiscovery();
            listener.onSppConnecting();

            BluetoothSocket active = null;
            String secureError = "not tried";
            String insecureError = "not tried";
            String channelError = "not tried";
            phase = "CONNECT_SECURE";
            try {
                active = openSocket(device, true);
            } catch (Exception secureFailure) {
                secureError = detail(secureFailure);
                closeSocket();
            }
            if (active == null) {
                phase = "CONNECT_INSECURE";
                try {
                    adapter.cancelDiscovery();
                    active = openSocket(device, false);
                } catch (Exception insecureFailure) {
                    insecureError = detail(insecureFailure);
                    closeSocket();
                }
            }
            if (active == null) {
                phase = "CONNECT_CHANNEL_1";
                try {
                    adapter.cancelDiscovery();
                    Method m = device.getClass().getMethod("createRfcommSocket", int.class);
                    BluetoothSocket fallback = (BluetoothSocket) m.invoke(device, 1);
                    socket = fallback;
                    fallback.connect();
                    active = fallback;
                } catch (Exception channelFailure) {
                    channelError = detail(channelFailure);
                    closeSocket();
                    throw new IOException("SPP_ALL_FAILED S=" + failureCode(new IOException(secureError))
                        + " I=" + failureCode(new IOException(insecureError))
                        + " C1=" + failureCode(channelFailure));
                }
            }

            connected = true;
            running = true;
            listener.onConnected();

            phase = "READ";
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
            String message = phase + " | " + detail(e);
            String lower = message.toLowerCase();
            String code;
            if (lower.contains("securityexception") || lower.contains("permission")) code = "PERMISSION";
            else if (lower.contains("no_adapter")) code = "NO_ADAPTER";
            else if (lower.contains("bt_off")) code = "BT_OFF";
            else if (lower.contains("not_paired")) code = "NOT_PAIRED";
            else if (lower.contains("timeout") || lower.contains("timed out") || lower.contains("read failed")) code = "SPP_TIMEOUT";
            else if (lower.contains("auth") || lower.contains("bond")) code = "AUTH";
            else if (lower.contains("refused")) code = "REFUSED";
            else if (lower.contains("socket") || lower.contains("rfcomm") || lower.contains("ioexception")) code = "SOCKET";
            else code = "UNKNOWN";
            if (!connected) listener.onConnectError(code + " | " + message);
            else if (running) listener.onDisconnected(code + " | " + message);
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