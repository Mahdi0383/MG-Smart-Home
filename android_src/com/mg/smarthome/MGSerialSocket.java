package com.mg.smarthome;

import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothSocket;
import android.os.ParcelUuid;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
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
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * MG adaptation of Kai Morich SimpleBluetoothTerminal SerialSocket (MIT).
 * Secure RFCOMM/SPP, asynchronous connect/read, receiver-backed disconnect,
 * and explicit close/unregister lifecycle.
 */
public final class MGSerialSocket {
    private static final String TAG = "MGSerialSocket";
    private static final UUID SPP_UUID =
        UUID.fromString("00001101-0000-1000-8000-00805F9B34FB");
    private final Context context;
    private final BluetoothDevice device;
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private volatile MGSerialListener listener;
    private volatile BluetoothSocket socket;
    private volatile boolean connected;
    private volatile boolean closing;
    private boolean receiverRegistered;
    private final BroadcastReceiver disconnectReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent intent) {
            if (BluetoothDevice.ACTION_ACL_DISCONNECTED.equals(intent.getAction())) {
                fail(new IOException("BLUETOOTH_ACL_DISCONNECTED"));
            }
        }
    };

    public MGSerialSocket(Context context, BluetoothDevice device) {
        if (context == null || device == null) throw new IllegalArgumentException("context/device is null");
        this.context = context.getApplicationContext();
        this.device = device;
    }

    public synchronized void connect(MGSerialListener listener) {
        if (this.listener != null || connected) throw new IllegalStateException("Socket already active");
        this.listener = listener;
        closing = false;
        IntentFilter filter = new IntentFilter(BluetoothDevice.ACTION_ACL_DISCONNECTED);
        if (Build.VERSION.SDK_INT >= 33)
            context.registerReceiver(disconnectReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
        else
            context.registerReceiver(disconnectReceiver, filter);
        receiverRegistered = true;
        executor.submit(() -> {
            String stage = "CREATE_SECURE_RFCOMM";
            long startedAt = android.os.SystemClock.elapsedRealtime();
            BluetoothSocket candidate = null;
            try {
                BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
                boolean discoveringBefore = adapter != null && adapter.isDiscovering();
                String preflight = "CONNECT_PREFLIGHT sdk=" + Build.VERSION.SDK_INT
                    + " address=" + device.getAddress()
                    + " bond=" + device.getBondState()
                    + " type=" + device.getType()
                    + " adapterEnabled=" + (adapter != null && adapter.isEnabled())
                    + " discoveringBefore=" + discoveringBefore
                    + " connectPermission=" + (Build.VERSION.SDK_INT < 31 || context.checkSelfPermission("android.permission.BLUETOOTH_CONNECT") == android.content.pm.PackageManager.PERMISSION_GRANTED)
                    + " scanPermission=" + (Build.VERSION.SDK_INT < 31 || context.checkSelfPermission("android.permission.BLUETOOTH_SCAN") == android.content.pm.PackageManager.PERMISSION_GRANTED)
                    + " uuid=" + SPP_UUID;
                Log.i(TAG, preflight);
                MGSerialListener preflightDiagnosticListener = this.listener;
                if (preflightDiagnosticListener != null) preflightDiagnosticListener.onSerialDiagnostic(preflight);
                // Android's BluetoothSocket.connect() documentation explicitly recommends
                // cancelling discovery before every outgoing connection, even if this app
                // did not initiate discovery. Do it immediately before socket creation/connect.
                stage = "CANCEL_DISCOVERY";
                if (adapter != null && adapter.isEnabled()) {
                    boolean cancelRequested = adapter.cancelDiscovery();
                    boolean discoveringAfter = adapter.isDiscovering();
                    String discoveryResult = "DISCOVERY_CANCEL cancelRequested=" + cancelRequested
                        + " discoveringAfter=" + discoveringAfter;
                    Log.i(TAG, discoveryResult);
                    MGSerialListener discoveryDiagnosticListener = this.listener;
                    if (discoveryDiagnosticListener != null) discoveryDiagnosticListener.onSerialDiagnostic(discoveryResult);
                }
                // Force a fresh Classic SDP lookup before RFCOMM to verify the advertised SPP service.
                stage = "SDP_UUID_DISCOVERY";
                CountDownLatch sdpLatch = new CountDownLatch(1);
                AtomicReference<String> sdpResult = new AtomicReference<>("SDP_UUID_TIMEOUT");
                BroadcastReceiver sdpReceiver = new BroadcastReceiver() {
                    @Override public void onReceive(Context c, Intent intent) {
                        if (!BluetoothDevice.ACTION_UUID.equals(intent.getAction())) return;
                        BluetoothDevice reported = intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE);
                        if (reported == null || !device.getAddress().equals(reported.getAddress())) return;
                        ParcelUuid[] uuids;
                        if (Build.VERSION.SDK_INT >= 33) {
                            uuids = intent.getParcelableArrayExtra(BluetoothDevice.EXTRA_UUID, ParcelUuid.class);
                        } else {
                            // Keep compatibility with the project's minSdk 23.
                            @SuppressWarnings("deprecation")
                            ParcelUuid[] legacyUuids = (ParcelUuid[]) intent.getParcelableArrayExtra(BluetoothDevice.EXTRA_UUID);
                            uuids = legacyUuids;
                        }
                        StringBuilder values = new StringBuilder();
                        boolean sppFound = false;
                        if (uuids != null) {
                            for (ParcelUuid value : uuids) {
                                if (values.length() > 0) values.append(',');
                                values.append(value.toString());
                                if (SPP_UUID.equals(value.getUuid())) sppFound = true;
                            }
                        }
                        sdpResult.set("SDP_UUID_RESULT received=true uuidCount="
                            + (uuids == null ? -1 : uuids.length)
                            + " sppFound=" + sppFound + " uuids=" + values);
                        sdpLatch.countDown();
                    }
                };
                boolean sdpReceiverRegistered = false;
                try {
                    IntentFilter sdpFilter = new IntentFilter(BluetoothDevice.ACTION_UUID);
                    if (Build.VERSION.SDK_INT >= 33)
                        context.registerReceiver(sdpReceiver, sdpFilter, Context.RECEIVER_EXPORTED);
                    else
                        context.registerReceiver(sdpReceiver, sdpFilter);
                    sdpReceiverRegistered = true;
                    boolean sdpRequested = device.fetchUuidsWithSdp();
                    if (!sdpRequested) sdpResult.set("SDP_UUID_REQUEST_REJECTED");
                    else sdpLatch.await(8, TimeUnit.SECONDS);
                } finally {
                    if (sdpReceiverRegistered) {
                        try { context.unregisterReceiver(sdpReceiver); }
                        catch (IllegalArgumentException ignored) {}
                    }
                }
                String sdpDiagnostic = sdpResult.get();
                Log.i(TAG, sdpDiagnostic);
                MGSerialListener sdpDiagnosticListener = this.listener;
                if (sdpDiagnosticListener != null) sdpDiagnosticListener.onSerialDiagnostic(sdpDiagnostic);
                stage = "CREATE_SECURE_RFCOMM";
                candidate = device.createRfcommSocketToServiceRecord(SPP_UUID);
                socket = candidate;
                stage = "RFCOMM_SOCKET_CONNECT";
                String connectBegin = "CONNECT_BEGIN socket=" + candidate + " elapsedMs="
                    + (android.os.SystemClock.elapsedRealtime() - startedAt);
                Log.i(TAG, connectBegin);
                MGSerialListener connectDiagnosticListener = this.listener;
                if (connectDiagnosticListener != null) connectDiagnosticListener.onSerialDiagnostic(connectBegin);
                candidate.connect();
                Log.i(TAG, "CONNECT_SUCCESS elapsedMs="
                    + (android.os.SystemClock.elapsedRealtime() - startedAt));
                if (closing) throw new IOException("CLOSED_DURING_CONNECT");
                connected = true;
                MGSerialListener l = this.listener;
                if (l != null) l.onSerialConnect();
                InputStream in = candidate.getInputStream();
                byte[] buffer = new byte[1024];
                while (!closing && connected) {
                    int count = in.read(buffer);
                    if (count < 0) throw new IOException("REMOTE_CLOSED");
                    if (count > 0) {
                        byte[] data = new byte[count];
                        System.arraycopy(buffer, 0, data, 0, count);
                        MGSerialListener current = this.listener;
                        if (current != null) current.onSerialRead(data);
                    }
                }
            } catch (Exception e) {
                StringWriter trace = new StringWriter();
                e.printStackTrace(new PrintWriter(trace));
                String detail = "stage=" + stage
                    + " elapsedMs=" + (android.os.SystemClock.elapsedRealtime() - startedAt)
                    + " device=" + device.getAddress()
                    + " bond=" + device.getBondState()
                    + " socket=" + candidate
                    + " exception=" + e.getClass().getName()
                    + " message=" + e.getMessage()
                    + "\\n" + trace;
                Log.e(TAG, "RFCOMM_CONNECT_FAILURE " + detail, e);
                if (!closing) {
                    if (!connected) {
                        MGSerialListener l = this.listener;
                        if (l != null) l.onSerialConnectError(new IOException(detail, e));
                    } else {
                        MGSerialListener l = this.listener;
                        if (l != null) l.onSerialIoError(e);
                    }
                }
            } finally {
                connected = false;
                closeSocket();
                unregisterReceiver();
                executor.shutdown();
            }
        });
    }

    public synchronized void write(byte[] data) throws IOException {
        BluetoothSocket current = socket;
        if (!connected || current == null) throw new IOException("NOT_CONNECTED");
        OutputStream out = current.getOutputStream();
        out.write(data);
        out.flush();
    }

    public synchronized void disconnect() {
        closing = true;
        connected = false;
        listener = null;
        closeSocket();
        unregisterReceiver();
        executor.shutdownNow();
    }

    private void fail(Exception e) {
        MGSerialListener l = listener;
        if (l != null && connected) l.onSerialIoError(e);
        disconnect();
    }

    private synchronized void closeSocket() {
        BluetoothSocket current = socket;
        socket = null;
        if (current != null) try { current.close(); } catch (IOException e) {
            Log.w(TAG, "Socket close", e);
        }
    }

    private synchronized void unregisterReceiver() {
        if (receiverRegistered) {
            try { context.unregisterReceiver(disconnectReceiver); }
            catch (IllegalArgumentException ignored) {}
            receiverRegistered = false;
        }
    }
}
