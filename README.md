# MG Smart Home

Android controller for Arduino UNO + MAX4466 + HC-05 Bluetooth Classic SPP.

## Current Arduino / app protocol

The HC-05 is configured as a slave (ROLE=0), named `MG_SMART_HOME`, with normal UART speed `9600,0,0`. The app connects to the already-paired module using its Bluetooth Classic SPP MAC address `FB:B9:60:54:BB:AC` and standard UUID `00001101-0000-1000-8000-00805F9B34FB`.

Commands are newline-terminated by the Android serial service:
- `ON` — turn the lamp on and latch it on.
- `OFF` — turn the lamp off.
- `STATUS` — return the current lamp state.
- `PING` — return `PONG`.

The app recognizes Arduino replies including `LIGHT: ON`, `LIGHT: OFF`, `STATUS:ON`, `STATUS:OFF`, `OK:LIGHT_ON`, `OK:LIGHT_OFF`, `READY`, and `PONG`. The app displays the lamp state, connection state, TX/RX diagnostics, and supports Persian speech commands (چراغ روشن / چراغ خاموش).

## Setup

1. Pair `MG_SMART_HOME` in Android Bluetooth settings first (PIN configured on the module; if unchanged, use the module's current pairing PIN).
2. Open the app and press CONNECT.
3. Grant Nearby devices / Bluetooth Connect permission.
4. Use TURN ON, TURN OFF, REFRESH STATUS, or VOICE CONTROL.

The app connects directly to the known paired MAC; it does not perform device discovery. Therefore it requests `BLUETOOTH_CONNECT` at runtime and does not require runtime Bluetooth scanning permission for this connection flow. Microphone permission is requested only when voice control is used.

## Arduino wiring

- HC-05 TXD -> Arduino D10 (SoftwareSerial RX).
- Arduino D11 (SoftwareSerial TX) -> HC-05 RXD through a 5V-to-3.3V resistor divider.
- MAX4466 OUT -> A0, VCC -> 5V, GND -> GND.
- D7 -> transistor/relay-driver input.

**Electrical safety:** Do not connect a bare relay coil directly to Arduino D7. Use a suitable transistor/MOSFET driver, a base/gate resistor, and a flyback diode across a DC relay coil. Use a properly rated isolated relay driver for mains loads.

## Build and verification

GitHub Actions workflow: `.github/workflows/build-apk.yml`. It compiles Python, builds the arm64-v8a debug APK, and checks that the bound serial service, secure RFCOMM socket, and standard SPP UUID are packaged. A successful CI build verifies compilation/packaging; real Bluetooth operation still needs testing with the paired HC-05 on an Android phone.
