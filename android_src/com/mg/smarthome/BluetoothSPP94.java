package com.mg.smarthome;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothSocket;
import android.content.Context;
import android.content.BroadcastReceiver;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** Minimal Android Classic RFCOMM transport matching Serial Bluetooth Terminal's secure SPP path. */
public final class BluetoothSPP94 implements Runnable {
    private static final String TAG = "MG-SMART-HOME-SPP-94";
    private static final String BUILD_ID = "MG_SPP_BUILD_94";
    private static final UUID SPP_UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB");

    private final BluetoothDevice device;
    private final Context appContext;
    private final Handler main = new Handler(Looper.getMainLooper());
    private volatile BluetoothSPPListener listener;
    private volatile BluetoothSocket socket;
    private volatile boolean connected;
    private volatile boolean closing;
    private ExecutorService executor;
    private final StringBuilder line = new StringBuilder();

    public BluetoothSPP94(Context context, String address, BluetoothSPPListener listener) {
        if (context == null) throw new IllegalArgumentException("context is null");
        this.listener = listener;
        this.appContext = context.getApplicationContext();
        BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
        if (adapter == null) throw new IllegalStateException("NO_BLUETOOTH_ADAPTER");
        device = adapter.getRemoteDevice(address);
    }

    public synchronized void start() {
        if (executor != null || connected) return;
        closing = false;
        post(() -> { BluetoothSPPListener l=listener; if(l!=null) l.onSppConnecting(); });
        executor = Executors.newSingleThreadExecutor();
        executor.submit(this);
    }

    @Override public void run() {
        String stage = "PREFLIGHT";
        try {
            BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
            if (adapter == null) throw new IOException("NO_ADAPTER");
            if (!adapter.isEnabled()) throw new IOException("BT_OFF");
            int bond = device.getBondState();
            String name = device.getName();
            if (bond != BluetoothDevice.BOND_BONDED) {
                stage = "PAIR_DEVICE";
                ensureBonded(adapter);
            } else {
                Log.i(TAG, "Device already bonded; no redundant pair request needed.");
            }
            bond = device.getBondState();
            if (bond != BluetoothDevice.BOND_BONDED) throw new IOException("PAIR_NOT_COMPLETED bond=" + bond);
            int type = device.getType();
            boolean discovering = adapter.isDiscovering();
            StringBuilder uuidInfo = new StringBuilder("unavailable");
            try {
                android.os.ParcelUuid[] uuids = device.getUuids();
                if (uuids != null) {
                    uuidInfo.setLength(0);
                    for (android.os.ParcelUuid u : uuids) uuidInfo.append(u.toString()).append(";");
                }
            } catch (Exception ignored) { uuidInfo.append("(read denied)"); }
            String diagnostics = BUILD_ID + " | sdk=" + Build.VERSION.SDK_INT
                + " adapter=ON bond=" + bond + " name=" + name
                + " address=" + device.getAddress() + " type=" + type
                + " discovering=" + discovering + " cachedUUIDs=" + uuidInfo;
            Log.i(TAG, diagnostics);
            post(() -> { BluetoothSPPListener l=listener; if(l!=null) l.onDiagnostic(diagnostics); });

            // Android requires discovery to be cancelled before opening RFCOMM,
            // even when another system component started discovery.
            stage = "CANCEL_DISCOVERY";
            if (adapter.isDiscovering()) {
                adapter.cancelDiscovery();
                long deadline = System.currentTimeMillis() + 1500;
                while (adapter.isDiscovering() && System.currentTimeMillis() < deadline) Thread.sleep(50);
            }
            Log.i(TAG, "Discovery stopped before RFCOMM connect");
            // Match Serial Bluetooth Terminal's secure SPP UUID/socket API.
            stage = "CREATE_SECURE_SPP_SOCKET";
            socket = device.createRfcommSocketToServiceRecord(SPP_UUID);
            stage = "RFCOMM_SECURE_CONNECT";
            Log.i(TAG, "Connecting with createRfcommSocketToServiceRecord(SPP_UUID)");
            socket.connect();
            if (closing) throw new IOException("CLOSED_DURING_CONNECT");
            connected = true;
            Log.i(TAG, "SPP_CONNECTED");
            post(() -> { BluetoothSPPListener l=listener; if(l!=null) l.onConnected(); });
        } catch (Exception e) {
            connected = false;
            String message = stage + " | " + e.getClass().getName() + ": " + e.getMessage()
                + " | sdk=" + Build.VERSION.SDK_INT + " bond=" + safeBond();
            Log.e(TAG, message, e);
            closeSocket();
            post(() -> { BluetoothSPPListener l=listener; if(l!=null) l.onConnectError(message); });
            shutdownExecutor();
            return;
        }

        byte[] buffer = new byte[1024];
        try {
            InputStream in = socket.getInputStream();
            while (connected && !closing) {
                int count = in.read(buffer);
                if (count < 0) throw new IOException("REMOTE_CLOSED");
                for (int i=0;i<count;i++) {
                    int ch=buffer[i]&0xff;
                    if (ch==10 || ch==13) {
                        if (line.length()>0) {
                            String received=line.toString(); line.setLength(0);
                            post(() -> { BluetoothSPPListener l=listener; if(l!=null) l.onLine(received); });
                        }
                    } else if (line.length()<2048) line.append((char)ch);
                }
            }
        } catch (Exception e) {
            if (!closing) {
                String message="READ | "+e.getClass().getName()+": "+e.getMessage();
                post(() -> { BluetoothSPPListener l=listener; if(l!=null) l.onDisconnected(message); });
            }
        } finally {
            connected=false; closeSocket(); shutdownExecutor();
        }
    }


    /** Pair before RFCOMM; retry once after a failed/declined first request. */
    private void ensureBonded(BluetoothAdapter adapter) throws Exception {
        if (device.getBondState() == BluetoothDevice.BOND_BONDED) return;
        final CountDownLatch[] changed = new CountDownLatch[] { new CountDownLatch(1) };
        final BroadcastReceiver receiver = new BroadcastReceiver() {
            @Override public void onReceive(Context context, Intent intent) {
                if (BluetoothDevice.ACTION_BOND_STATE_CHANGED.equals(intent.getAction())) {
                    BluetoothDevice d = intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE);
                    if (d != null && device.getAddress().equals(d.getAddress())) {
                        int state = intent.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, BluetoothDevice.ERROR);
                        int previous = intent.getIntExtra(BluetoothDevice.EXTRA_PREVIOUS_BOND_STATE, BluetoothDevice.ERROR);
                        Log.i(TAG, "BOND_STATE " + previous + " -> " + state);
                        if (state == BluetoothDevice.BOND_BONDED || state == BluetoothDevice.BOND_NONE) changed[0].countDown();
                    }
                }
            }
        };
        IntentFilter filter = new IntentFilter(BluetoothDevice.ACTION_BOND_STATE_CHANGED);
        if (Build.VERSION.SDK_INT >= 33) appContext.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED);
        else appContext.registerReceiver(receiver, filter);
        try {
            for (int attempt = 1; attempt <= 2; attempt++) {
                changed[0] = new CountDownLatch(1);
                int current = device.getBondState();
                if (current == BluetoothDevice.BOND_BONDED) return;
                if (current != BluetoothDevice.BOND_BONDING) {
                    post(() -> { BluetoothSPPListener l=listener; if(l!=null) l.onPairingRequired(); });
                    Log.i(TAG, "PAIR_REQUEST attempt=" + attempt + "/2");
                    boolean started = device.createBond();
                    Log.i(TAG, "createBond returned=" + started + " attempt=" + attempt);
                    if (!started && device.getBondState() == BluetoothDevice.BOND_NONE) {
                        if (attempt == 2) throw new IOException("PAIR_REQUEST_REJECTED");
                        Thread.sleep(800);
                        continue;
                    }
                }
                boolean event = changed[0].await(25, TimeUnit.SECONDS);
                current = device.getBondState();
                if (current == BluetoothDevice.BOND_BONDED) {
                    Log.i(TAG, "PAIR_SUCCESS attempt=" + attempt);
                    return;
                }
                Log.w(TAG, "PAIR_ATTEMPT_FAILED attempt=" + attempt + " event=" + event + " state=" + current);
                if (attempt == 2) throw new IOException("PAIR_TIMEOUT_OR_REJECTED state=" + current);
                if (current == BluetoothDevice.BOND_BONDING) {
                    long deadline = System.currentTimeMillis() + 10000;
                    while (device.getBondState() == BluetoothDevice.BOND_BONDING && System.currentTimeMillis() < deadline) Thread.sleep(200);
                    if (device.getBondState() == BluetoothDevice.BOND_BONDED) return;
                }
                Thread.sleep(800);
            }
        } finally {
            try { appContext.unregisterReceiver(receiver); } catch (Exception ignored) {}
        }
    }

    public void write(String command) throws IOException {
        BluetoothSocket s=socket;
        if (!connected || s==null || !s.isConnected()) throw new IOException("NOT_CONNECTED");
        OutputStream out=s.getOutputStream();
        out.write((command+"\r\n").getBytes(StandardCharsets.UTF_8));
        out.flush();
    }
    public void attach(BluetoothSPPListener value) { listener=value; }
    public void detach() { listener=null; }
    public void close() {
        closing=true; connected=false; closeSocket(); shutdownExecutor();
        post(() -> { BluetoothSPPListener l=listener; if(l!=null) l.onDisconnected(""); });
    }
    private int safeBond() { try { return device.getBondState(); } catch(Exception e) { return -1; } }
    private void closeSocket() { BluetoothSocket s=socket; socket=null; if(s!=null) try{s.close();}catch(Exception ignored){} }
    private synchronized void shutdownExecutor() { ExecutorService e=executor; executor=null; if(e!=null)e.shutdownNow(); }
    private void post(Runnable action) { main.post(action); }
}
