package com.mg.smarthome;

public interface BluetoothSPPListener {
    void onPairingRequired();
    void onSppConnecting();
    void onConnected();
    void onDiagnostic(String message);
    void onConnectError(String message);
    void onLine(String line);
    void onDisconnected(String message);
}
