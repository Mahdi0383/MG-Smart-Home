# MG SMART HOME — Windows Controller

Windows 10 desktop controller for Arduino UNO + HC-05 over Bluetooth Classic SPP.

## Pair HC-05
1. Pair HC-05 in Windows Settings → Bluetooth & other devices.
2. Open More Bluetooth options → COM Ports, or Device Manager → Ports.
3. Select the outgoing COM port assigned to HC-05, not the incoming port.
4. Select that port in the app and press CONNECT.

The Arduino Bluetooth serial link must use 9600 baud.

## Controls
- TURN ON sends ON
- TURN OFF sends OFF
- REFRESH STATUS sends STATUS
- TEST LINK sends PING and expects PONG

Commands use CRLF line endings. The app accepts LIGHT:ON/OFF, STATUS:ON/OFF, OK:ON/OFF, and PONG.

## Build locally
Install Python 3.11, then run:
python -m pip install -r requirements.txt pyinstaller
pyinstaller --noconfirm --clean --onefile --windowed --name MG-Smart-Home main.py

The executable is created in dist\MG-Smart-Home.exe.
