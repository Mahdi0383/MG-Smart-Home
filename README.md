# MG Smart Home

Android controller for an Arduino UNO + HC-05 Bluetooth Classic serial link.

## Android app
- Target module: HC-05, Bluetooth MAC: `FB:B9:60:54:BB:AC`
- Transport: Bluetooth Classic RFCOMM SPP, UUID `00001101-0000-1000-8000-00805F9B34FB`
- Android permission: Nearby devices / `BLUETOOTH_CONNECT`
- Voice feature: Persian speech recognition; microphone permission is requested only when voice control is used.
- Pair HC-05 in Android Bluetooth settings before pressing CONNECT.
- CONNECT opens the secure RFCOMM SPP socket. After connection the app sends `STATUS` and shows the returned lamp state.
- Commands: `ON`, `OFF`, `STATUS`; each command is sent with CRLF.
- Diagnostics remain visible in the app log. Use CLEAR LOG to clear the display.

## Arduino wiring
- HC-05 TXD -> Arduino D10 (SoftwareSerial RX).
- Arduino D11 (SoftwareSerial TX) -> HC-05 RXD **through a 5V-to-3.3V resistor divider**.
- HC-05 VCC/GND -> suitable regulated supply/GND (follow the breakout board's input-voltage rating).
- Arduino D7 -> transistor/relay-driver input.

**Electrical safety:** Do not connect a bare relay coil directly to Arduino D7. Use a suitable transistor or MOSFET driver, a base/gate resistor, and a flyback diode across a DC relay coil. Use an isolated, properly rated relay module/driver for mains loads; keep mains wiring enclosed and disconnected while assembling. Never route mains voltage onto a breadboard.

## Arduino firmware
Open `arduino/mg_smart_home.ino` in Arduino IDE, select the correct board/port, and upload. The HC-05 UART baud rate is 9600. The firmware accepts newline-terminated commands and replies with `READY`, `LIGHT: ON`, or `LIGHT: OFF`.

## Build
GitHub Actions workflow: `.github/workflows/build-apk.yml`. It validates Python syntax and builds an arm64-v8a debug APK. A successful CI build verifies compilation/packaging, but Bluetooth operation still requires a real HC-05 + Android device test.
