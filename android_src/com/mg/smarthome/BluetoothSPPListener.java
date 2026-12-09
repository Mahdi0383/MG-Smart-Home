package com.mg.smarthome;

public interface BluetoothSPPListener {
    void onConnected();
    void onConnectError(String message);
    void onLine(String line);
    void onDisconnected(String message);
}
