package com.mg.smarthome;

import java.io.IOException;

public interface MGSerialListener {
    void onSerialConnect();
    void onSerialConnectError(Exception e);
    void onSerialRead(byte[] data);
    void onSerialIoError(Exception e);
    void onSerialDiagnostic(String message);
}
