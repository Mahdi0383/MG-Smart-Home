from kivy.app import App
from kivy.lang import Builder
from kivy.clock import Clock
from kivy.utils import platform
from kivy.core.text import LabelBase
import os
import threading

import arabic_reshaper
from bidi.algorithm import get_display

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
    Spinner:
        id: device
        text: "Select paired HC-05"
        values: []
        size_hint_y: None
        height: "48dp"
    Button:
        text: "REFRESH PAIRED DEVICES"
        on_release: app.refresh_devices()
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
        font_name: app.persian_font
"""

class MGSmartHome(App):
    def build(self):
        self.persian_font = os.path.join(os.path.dirname(__file__), "assets", "Vazirmatn-Regular.ttf")
        if os.path.exists(self.persian_font):
            LabelBase.register(name="Vazirmatn", fn_regular=self.persian_font)
            self.persian_font = "Vazirmatn"
        self.sock = None
        self.devices = {}
        self.connected = False
        self.connecting = False
        self.listener = None
        self.recognizer = None
        if platform == "android":
            Clock.schedule_once(self.permissions, 1)
        return Builder.load_string(KV)

    def set_info(self, msg):
        text = str(msg)
        # Shape Persian/Arabic letters and apply right-to-left display ordering.
        if any("\u0600" <= ch <= "\u06ff" for ch in text):
            try:
                text = get_display(arabic_reshaper.reshape(text))
            except Exception:
                pass
        Clock.schedule_once(lambda dt, value=text: setattr(self.root.ids.info, "text", value), 0)

    def permissions(self, *_):
        try:
            from android.permissions import request_permissions, Permission
            request_permissions([Permission.BLUETOOTH_CONNECT, Permission.RECORD_AUDIO])
        except Exception as e:
            self.set_info("Permission request: " + str(e))

    def refresh_devices(self):
        if platform != "android":
            self.set_info("Run this feature in the Android APK.")
            return
        try:
            from jnius import autoclass
            adapter = autoclass("android.bluetooth.BluetoothAdapter").getDefaultAdapter()
            if adapter is None or not adapter.isEnabled():
                self.set_info("Enable Bluetooth in Android settings.")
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
            self.set_info("Bluetooth error: " + str(e))

    def connect_device(self):
        if self.connecting:
            self.set_info("Connection attempt is already running.")
            return
        address = self.devices.get(self.root.ids.device.text)
        if not address:
            self.set_info("Select a paired HC-05 device first.")
            return
        self.connecting = True
        self.root.ids.status.text = "Bluetooth: Connecting..."
        self.set_info("Connecting to HC-05...")
        threading.Thread(target=self._connect, args=(address,), daemon=True).start()

    def _connect(self, address):
        from jnius import autoclass
        adapter = None
        device = None
        sockets = []
        errors = []
        try:
            BluetoothAdapter = autoclass("android.bluetooth.BluetoothAdapter")
            adapter = BluetoothAdapter.getDefaultAdapter()
            if adapter is None or not adapter.isEnabled():
                raise Exception("Bluetooth is disabled. Turn it on and retry.")
            # Android recommends stopping discovery before an RFCOMM connection.
            try:
                adapter.cancelDiscovery()
            except Exception:
                pass
            device = adapter.getRemoteDevice(address)
            UUID = autoclass("java.util.UUID")
            uid = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")

            # HC-05 firmware varies: try standard secure SPP, then insecure SPP,
            # then the commonly supported RFCOMM channel 1 fallback.
            try:
                sockets.append(device.createRfcommSocketToServiceRecord(uid))
            except Exception as e:
                errors.append("secure socket: " + str(e))
            try:
                sockets.append(device.createInsecureRfcommSocketToServiceRecord(uid))
            except Exception as e:
                errors.append("insecure socket: " + str(e))

            for index, sock in enumerate(sockets):
                try:
                    try:
                        adapter.cancelDiscovery()
                    except Exception:
                        pass
                    sock.connect()
                    self.sock = sock
                    self.connected = True
                    self.connecting = False
                    Clock.schedule_once(lambda dt: setattr(self.root.ids.status, "text", "Bluetooth: Connected"), 0)
                    self.set_info("HC-05 connected successfully.")
                    threading.Thread(target=self._reader, daemon=True).start()
                    self.send("STATUS")
                    return
                except Exception as e:
                    errors.append(("secure" if index == 0 else "insecure") + ": " + str(e))
                    try:
                        sock.close()
                    except Exception:
                        pass

            # Last-resort channel 1 socket, commonly used by HC-05 modules.
            try:
                fallback = device.getClass().getMethod(
                    "createRfcommSocket", autoclass("java.lang.Class[]")()
                )
            except Exception:
                fallback = None
            try:
                method = device.getClass().getMethod(
                    "createRfcommSocket", [autoclass("java.lang.Integer").TYPE]
                )
                sock = method.invoke(device, [autoclass("java.lang.Integer").valueOf(1)])
                adapter.cancelDiscovery()
                sock.connect()
                self.sock = sock
                self.connected = True
                self.connecting = False
                Clock.schedule_once(lambda dt: setattr(self.root.ids.status, "text", "Bluetooth: Connected"), 0)
                self.set_info("HC-05 connected using RFCOMM channel 1.")
                threading.Thread(target=self._reader, daemon=True).start()
                self.send("STATUS")
                return
            except Exception as e:
                errors.append("channel 1 fallback: " + str(e))
            raise Exception("All connection methods failed. " + " | ".join(errors[-3:]))
        except Exception as e:
            self.connected = False
            self.connecting = False
            self.sock = None
            Clock.schedule_once(lambda dt: setattr(self.root.ids.status, "text", "Bluetooth: Not connected"), 0)
            self.set_info("Connection failed: " + str(e))

    def _reader(self):
        buf = bytearray()
        try:
            stream = self.sock.getInputStream()
            while self.connected:
                b = stream.read()
                if b < 0: break
                if b in (10, 13):
                    if buf:
                        line = bytes(buf).decode("utf-8", "ignore").strip()
                        buf.clear()
                        Clock.schedule_once(lambda dt, v=line: setattr(self.root.ids.lamp, "text", "Lamp status: " + v), 0)
                else:
                    buf.append(b)
        except Exception as e:
            self.set_info("Bluetooth read error: " + str(e))
        self.connected = False
        Clock.schedule_once(lambda dt: setattr(self.root.ids.status, "text", "Bluetooth: Disconnected"), 0)

    def send(self, command):
        if not self.connected or not self.sock:
            self.set_info("Connect to HC-05 first.")
            return
        def worker():
            try:
                out = self.sock.getOutputStream()
                out.write((command + "\n").encode("utf-8"))
                out.flush()
                self.set_info("Sent: " + command)
            except Exception as e:
                self.set_info("Send error: " + str(e))
        threading.Thread(target=worker, daemon=True).start()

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
                def onError(self, e): app.set_info("Speech error: " + str(e))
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
            self.set_info("Voice error: " + str(e))

    def on_stop(self):
        self.connected = False
        try:
            if self.sock: self.sock.close()
            if self.recognizer: self.recognizer.destroy()
        except Exception: pass

if __name__ == "__main__":
    MGSmartHome().run()
