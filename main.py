from kivy.app import App
from kivy.lang import Builder
from kivy.clock import Clock
from kivy.utils import platform
import threading


KV = """
BoxLayout:
    orientation: "vertical"
    padding: "16dp"
    spacing: "10dp"
    Label:
        text: "MG SMART HOME"
        font_size: "24sp"
        bold: True
    Label:
        id: status
        text: "Bluetooth: Not connected"
    Label:
        text: "Target HC-05: FB:B9:60:54:BB:AC"
        size_hint_y: None
        height: "40dp"
    Button:
        text: "CONNECT"
        on_release: app.connect_device()
    BoxLayout:
        size_hint_y: None
        height: "64dp"
        Button:
            text: "TURN ON"
            on_release: app.send("ON")
        Button:
            text: "TURN OFF"
            on_release: app.send("OFF")
    Button:
        text: "VOICE CONTROL (PERSIAN)"
        size_hint_y: None
        height: "56dp"
        on_release: app.voice()
    Label:
        id: lamp
        text: "Lamp status: Unknown"
    Label:
        id: info
        text: "Pair HC-05 in Android Bluetooth settings first."
"""

class MGSmartHome(App):
    MODULE_MAC = "FB:B9:60:54:BB:AC"

    def build(self):
        # Keep startup independent from optional font and RTL packages.
        self.devices = {}
        self.connected = False
        self.connecting = False
        self.bt = None
        self.bt_listener = None
        self.recognizer = None
        if platform == "android":
            Clock.schedule_once(self.permissions, 1)
        return Builder.load_string(KV)

    def set_info(self, msg):
        # Short diagnostic labels fit on every phone screen.
        text = str(msg)
        Clock.schedule_once(lambda dt, value=text: setattr(self.root.ids.info, "text", value), 0)

    def show_error(self, code):
        allowed = {"PERMISSION", "BT_OFF", "NO_ADAPTER", "NOT_PAIRED",
                   "TIMEOUT", "SPP_TIMEOUT", "AUTH", "PAIRING", "PAIR_TIMEOUT", "PAIR_FAILED", "BUSY", "REFUSED", "SOCKET",
                   "SEND", "VOICE", "UNKNOWN"}
        value = str(code).strip()
        # Preserve the short native Android exception detail for diagnosis.
        if len(value) > 115:
            value = value[:115]
        self.set_info("ERROR: " + value)

    def set_status(self, msg):
        # Bluetooth callbacks arrive from a native Java worker thread.
        text = str(msg)
        Clock.schedule_once(lambda dt, value=text: setattr(self.root.ids.status, "text", value), 0)

    def permissions(self, *_):
        try:
            from android.permissions import request_permissions, Permission
            request_permissions([Permission.BLUETOOTH_SCAN, Permission.BLUETOOTH_CONNECT, Permission.RECORD_AUDIO])
        except Exception as e:
            self.show_error("PERMISSION")

    def refresh_devices(self):
        if platform != "android":
            self.set_info("Run this feature in the Android APK.")
            return
        try:
            from android.permissions import check_permission, request_permissions, Permission
            if not check_permission(Permission.BLUETOOTH_SCAN) or not check_permission(Permission.BLUETOOTH_CONNECT):
                request_permissions([Permission.BLUETOOTH_SCAN, Permission.BLUETOOTH_CONNECT])
                self.set_info("Allow Nearby devices permission, then press REFRESH again.")
                return
            from jnius import autoclass
            adapter = autoclass("android.bluetooth.BluetoothAdapter").getDefaultAdapter()
            if adapter is None or not adapter.isEnabled():
                self.show_error("BT_OFF")
                return
            it = adapter.getBondedDevices().iterator()
            values, self.devices = [], {}
            while it.hasNext():
                d = it.next()
                label = str(d.getName()) + " (" + str(d.getAddress()) + ")"
                values.append(label)
                self.devices[label] = str(d.getAddress())
            self.root.ids.device.values = values
            if values:
                self.root.ids.device.text = values[0]
                self.set_info("Select your paired HC-05.")
            else:
                self.root.ids.device.text = "No paired devices"
                self.set_info("Pair HC-05 in Android Bluetooth settings first.")
        except Exception as e:
            self.show_error("PERMISSION" if "permission" in str(e).lower() or "security" in str(e).lower() else "UNKNOWN")

    def connect_device(self):
        if self.connecting:
            self.set_info("Connection attempt is already running.")
            return
        if self.connected:
            self.set_info("Already connected.")
            return
        try:
            from android.permissions import check_permission, request_permissions, Permission
            if not check_permission(Permission.BLUETOOTH_SCAN) or not check_permission(Permission.BLUETOOTH_CONNECT):
                request_permissions([Permission.BLUETOOTH_SCAN, Permission.BLUETOOTH_CONNECT])
                self.set_info("Allow Nearby devices permission, then press CONNECT again.")
                return
            # Connect directly to the configured HC-05 MAC address.
            address = self.MODULE_MAC
            from jnius import autoclass, PythonJavaClass, java_method
            activity = autoclass("org.kivy.android.PythonActivity").mActivity
            app = self

            class BluetoothEvents(PythonJavaClass):
                __javainterfaces__ = ["com/mg/smarthome/BluetoothSPPListener"]
                __javacontext__ = "app"

                @java_method("()V")
                def onConnected(self):
                    app.connecting = False
                    app.connected = True
                    app.set_status("Bluetooth: Connected")
                    app.set_info("Serial link ready. Send/receive enabled.")

                @java_method("()V")
                def onPairingRequired(self):
                    app.set_status("Bluetooth: Pairing...")
                    app.set_info("Accept Android PAIR request. PIN may be 1234 or 0000.")

                @java_method("()V")
                def onSppConnecting(self):
                    app.set_status("Bluetooth: Opening serial link...")
                    app.set_info("Paired. Opening Bluetooth Classic SPP serial connection...")

                @java_method("(Ljava/lang/String;)V")
                def onConnectError(self, message):
                    app.connecting = False
                    app.connected = False
                    app.bt = None
                    app.set_status("Bluetooth: Not connected")
                    app.show_error(str(message))

                @java_method("(Ljava/lang/String;)V")
                def onLine(self, line):
                    value = str(line)
                    Clock.schedule_once(lambda dt, v=value: setattr(app.root.ids.lamp, "text", "Lamp status: " + v), 0)

                @java_method("(Ljava/lang/String;)V")
                def onDisconnected(self, message):
                    app.connected = False
                    app.connecting = False
                    app.bt = None
                    app.set_status("Bluetooth: Disconnected")
                    if message:
                        app.show_error(str(message))

            self.bt_listener = BluetoothEvents()
            BluetoothSPP = autoclass("com.mg.smarthome.BluetoothSPP")
            self.bt = BluetoothSPP(activity.getApplicationContext(), address, self.bt_listener)
            self.connecting = True
            self.set_status("Bluetooth: Connecting...")
            self.set_info("Connecting using native Android SPP...")
            self.bt.start()
        except Exception as e:
            self.connecting = False
            self.bt = None
            self.set_status("Bluetooth: Not connected")
            self.show_error("PERMISSION" if "permission" in str(e).lower() or "security" in str(e).lower() else "UNKNOWN")

    def send(self, command):
        if not self.connected or self.bt is None:
            self.set_info("Connect to HC-05 first.")
            return
        try:
            self.bt.write(str(command))
            self.set_info("Sent: " + str(command))
        except Exception as e:
            self.show_error("SEND")

    def voice(self):
        if platform != "android":
            self.set_info("Voice is available in the Android APK.")
            return
        try:
            from jnius import autoclass, PythonJavaClass, java_method
            from android.runnable import run_on_ui_thread
            activity = autoclass("org.kivy.android.PythonActivity").mActivity
            SR = autoclass("android.speech.SpeechRecognizer")
            RI = autoclass("android.speech.RecognizerIntent")
            Intent = autoclass("android.content.Intent")
            if not SR.isRecognitionAvailable(activity):
                self.set_info("Android speech recognition service unavailable.")
                return
            app = self
            class Recognition(PythonJavaClass):
                __javainterfaces__ = ["android/speech/RecognitionListener"]
                __javacontext__ = "app"
                @java_method("(Landroid/os/Bundle;)V")
                def onReadyForSpeech(self, p): app.set_info("Listening... Speak Persian.")
                @java_method("()V")
                def onBeginningOfSpeech(self): pass
                @java_method("(F)V")
                def onRmsChanged(self, v): pass
                @java_method("([B)V")
                def onBufferReceived(self, v): pass
                @java_method("()V")
                def onEndOfSpeech(self): pass
                @java_method("(I)V")
                def onError(self, e): app.show_error("VOICE")
                @java_method("(Landroid/os/Bundle;)V")
                def onResults(self, bundle):
                    try:
                        arr = bundle.getStringArrayList(SR.RESULTS_RECOGNITION)
                        if arr and arr.size():
                            phrase = str(arr.get(0)).replace("ي", "ی").replace("ك", "ک")
                            app.set_info("Heard: " + phrase)
                            if "روشن" in phrase: app.send("ON")
                            elif "خاموش" in phrase: app.send("OFF")
                            else: app.set_info("Say: چراغ رو روشن کن / چراغ رو خاموش کن")
                    except Exception as ex: app.set_info(str(ex))
                @java_method("(Landroid/os/Bundle;)V")
                def onPartialResults(self, b): pass
                @java_method("(Landroid/os/Bundle;I)V")
                def onEvent(self, e, b): pass
            self.listener = Recognition()
            @run_on_ui_thread
            def start():
                if self.recognizer: self.recognizer.destroy()
                self.recognizer = SR.createSpeechRecognizer(activity)
                self.recognizer.setRecognitionListener(self.listener)
                intent = Intent(RI.ACTION_RECOGNIZE_SPEECH)
                intent.putExtra(RI.EXTRA_LANGUAGE_MODEL, RI.LANGUAGE_MODEL_FREE_FORM)
                intent.putExtra(RI.EXTRA_LANGUAGE, "fa-IR")
                intent.putExtra(RI.EXTRA_LANGUAGE_PREFERENCE, "fa-IR")
                self.recognizer.startListening(intent)
            start()
        except Exception as e:
            self.show_error("VOICE")

    def on_pause(self):
        # Match SerialService.detach(): keep the RFCOMM socket alive and queue events.
        try:
            if self.bt: self.bt.detach()
        except Exception: pass
        return True

    def on_resume(self):
        # Match SerialService.attach(): restore the UI listener and replay queued events.
        try:
            if self.bt and self.bt_listener:
                self.bt.attach(self.bt_listener)
        except Exception:
            pass

    def on_stop(self):
        self.connected = False
        self.connecting = False
        try:
            if self.bt: self.bt.close()
            if self.recognizer: self.recognizer.destroy()
        except Exception: pass

if __name__ == "__main__":
    MGSmartHome().run()
