package com.mg.smarthome;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.os.IBinder;
import android.os.Handler;
import android.os.Looper;
import java.io.IOException;

/** Python-facing controller; socket and I/O are owned by the bound serial service. */
public final class BluetoothSPP94 implements ServiceConnection {
    private final Context context;
    private final String address;
    private final Handler main = new Handler(Looper.getMainLooper());
    private volatile BluetoothSPPListener listener;
    private volatile MGSerialService service;
    private boolean bound, closed;

    public BluetoothSPP94(Context context, String address, BluetoothSPPListener listener) {
        if (context == null) throw new IllegalArgumentException("context is null");
        this.context = context.getApplicationContext();
        this.address = address;
        this.listener = listener;
    }

    public synchronized void start() {
        if (bound || closed) return;
        post(() -> {
            BluetoothSPPListener l = listener;
            if (l != null) l.onSppConnecting();
        });

        ComponentName component = new ComponentName(context, MGSerialService.class);
        Intent intent = new Intent().setComponent(component);
        String manifestState;
        try {
            ServiceInfo info = context.getPackageManager().getServiceInfo(component, 0);
            manifestState = "declared=true enabled=" + info.enabled
                + " appEnabled=" + info.applicationInfo.enabled
                + " exported=" + info.exported
                + " package=" + context.getPackageName();
        } catch (PackageManager.NameNotFoundException e) {
            failStart("SERVICE_NOT_DECLARED | component=" + component.flattenToShortString()
                + " package=" + context.getPackageName() + " | " + e);
            return;
        } catch (Exception e) {
            manifestState = "manifest_check=" + e.getClass().getSimpleName() + ":" + e.getMessage();
        }

        final String manifestStateForCallback = manifestState;

        try {
            // BIND_AUTO_CREATE creates the service and invokes onBind; no separate
            // startService call is required for this UI-owned serial connection.
            bound = context.bindService(intent, this, Context.BIND_AUTO_CREATE);
            if (!bound) {
                failStart("SERVICE_BIND_RETURNED_FALSE | component="
                    + component.flattenToShortString() + " | " + manifestState);
            } else {
                post(() -> {
                    BluetoothSPPListener l = listener;
                    if (l != null) l.onDiagnostic("SERVICE_BIND_ACCEPTED | " + manifestStateForCallback);
                });
            }
        } catch (Exception e) {
            failStart("SERVICE_BIND_EXCEPTION | " + e.getClass().getName()
                + ": " + e.getMessage() + " | " + manifestState);
        }
    }

    private void failStart(String message) {
        bound = false;
        post(() -> {
            BluetoothSPPListener l = listener;
            if (l != null) l.onConnectError(message);
        });
    }

    @Override public void onServiceConnected(ComponentName name, IBinder binder) {
        MGSerialService current = ((MGSerialService.SerialBinder) binder).getService();
        service = current;
        current.attach(listener);
        try {
            current.connect(address);
        } catch (Exception e) {
            post(() -> {
                BluetoothSPPListener l = listener;
                if (l != null) l.onConnectError("SERVICE_CONNECT | "
                    + e.getClass().getName() + ": " + e.getMessage());
            });
        }
    }

    @Override public void onServiceDisconnected(ComponentName name) {
        service = null;
        post(() -> {
            BluetoothSPPListener l = listener;
            if (l != null) l.onDisconnected("SERIAL_SERVICE_DISCONNECTED");
        });
    }

    public void write(String command) throws IOException {
        MGSerialService current = service;
        if (current == null) throw new IOException("SERIAL_SERVICE_NOT_READY");
        current.write(command);
    }

    public void attach(BluetoothSPPListener value) {
        listener = value;
        MGSerialService current = service;
        if (current != null) current.attach(value);
    }

    public void detach() {
        listener = null;
        MGSerialService current = service;
        if (current != null) current.detach();
    }

    public synchronized void close() {
        if (closed) return;
        closed = true;
        MGSerialService current = service;
        service = null;
        if (current != null) {
            current.detach();
            current.disconnect();
        }
        if (bound) {
            try { context.unbindService(this); }
            catch (IllegalArgumentException ignored) {}
            bound = false;
        }
        try { context.stopService(new Intent().setComponent(
            new ComponentName(context, MGSerialService.class))); }
        catch (Exception ignored) {}
        post(() -> {
            BluetoothSPPListener l = listener;
            if (l != null) l.onDisconnected("");
        });
    }

    private void post(Runnable action) { main.post(action); }
}
