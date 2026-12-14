from kivy.app import App
from kivy.lang import Builder
from kivy.clock import Clock
from kivy.utils import platform

KV = """
#:import dp kivy.metrics.dp
BoxLayout:
    orientation: "vertical"
    padding: dp(18)
    spacing: dp(12)
    canvas.before:
        Color:
            rgba: (0.035, 0.055, 0.085, 1)
        Rectangle:
            pos: self.pos
            size: self.size

    BoxLayout:
        size_hint_y: None
        height: dp(54)
        Label:
            text: "MG SMART HOME"
            font_size: "23sp"
            bold: True
            color: (0.35, 0.85, 0.75, 1)
            halign: "left"
            text_size: self.size
        Label:
            id: build
            text: "APP 2.0"
            size_hint_x: None
            width: dp(75)
            color: (0.65, 0.72, 0.82, 1)

    Label:
        id: connection
        text: "BLUETOOTH  |  DISCONNECTED"
        size_hint_y: None
        height: dp(42)
        bold: True
        color: (1, 0.65, 0.35, 1)

    Label:
        text: "HC-05  •  MG_SMART_HOME"
        size_hint_y: None
        height: dp(28)
        color: (0.72, 0.78, 0.88, 1)

    BoxLayout:
        size_hint_y: None
        height: dp(54)
        spacing: dp(10)
        Button:
            text: "CONNECT"
            on_release: app.connect_device()
        Button:
            text: "DISCONNECT"
            on_release: app.disconnect_device()

    BoxLayout:
        size_hint_y: None
        height: dp(105)
        padding: dp(12)
        canvas.before:
            Color:
                rgba: (0.08, 0.12, 0.17, 1)
            RoundedRectangle:
                pos: self.pos
                size: self.size
                radius: [dp(14)]
        orientation: "vertical"
        Label:
            text: "LAMP STATUS"
            color: (0.65, 0.74, 0.84, 1)
            size_hint_y: None
            height: dp(28)
        Label:
            id: lamp
            text: "UNKNOWN"
            font_size: "27sp"
            bold: True
            color: (0.85, 0.85, 0.85, 1)

    BoxLayout:
        size_hint_y: None
        height: dp(68)
        spacing: dp(10)
        Button:
            text: "TURN ON"
            bold: True
            on_release: app.send("ON")
        Button:
            text: "TURN OFF"
            bold: True
            on_release: app.send("OFF")

    BoxLayout:
        size_hint_y: None
        height: dp(48)
        spacing: dp(10)
        Button:
            text: "REFRESH STATUS"
            on_release: app.send("STATUS")
        Button:
            text: "TEST LINK"
            on_release: app.send("PING")

    Button:
        text: "VOICE CONTROL"
        size_hint_y: None
        height: dp(52)
        on_release: app.voice()

    Label:
        text: "Voice commands: چراغ روشن  /  چراغ خاموش"
        size_hint_y: None
        height: dp(28)
        color: (0.65, 0.72, 0.82, 1)
        font_size: "13sp"

    BoxLayout:
        size_hint_y: None
        height: dp(34)
        Label:
            text: "CONNECTION LOG"
            bold: True
            color: (0.55, 0.82, 0.78, 1)
            halign: "left"
            text_size: self.size
        Button:
            text: "CLEAR"
            size_hint_x: None
            width: dp(76)
            on_release: app.clear_log()

    TextInput:
        id: info
        text: "1. Pair MG_SMART_HOME in Android Bluetooth settings.\\n2. Press CONNECT.\\n3. Use ON, OFF or STATUS."
        readonly: True
        multiline: True
        font_size: "11sp"
        background_color: (0.025, 0.04, 0.06, 1)
        foreground_color: (0.78, 0.9, 0.84, 1)
        cursor_blink: False
        padding: [dp(9), dp(9)]
"""

class MGSmartHome(App):
    # HC-05 address confirmed from the module's AT+ADDR? response.
    MODULE_MAC = "FB:B9:60:54:BB:AC"

    def build(self):
        self.connected = False
        self.connecting = False
        self.bt = None
        self.bt_listener = None
        self.recognizer = None
        self.listener = None
        self._closing = False
        root = Builder.load_string(KV)
        if platform == "android":
            Clock.schedule_once(self.permissions, 1)
        return root

    def set_info(self, message):
        value = str(message)
        def append(_dt):
            if not self.root:
                return
            field = self.root.ids.info
            field.text = (field.text + "\\n" + value).strip()[-10000:]
            lines = field.text.split("\\n")
            field.cursor = (len(lines[-1]), len(lines) - 1)
        Clock.schedule_once(append, 0)

    def clear_log(self):
        self.root.ids.info.text = ""
        self.set_info("Log cleared.")

    def show_error(self, error):
        import traceback
        if isinstance(error, BaseException):
            detail = "".join(traceback.format_exception(
                type(error), error, error.__traceback__))
        else:
            detail = str(error)
        self.set_info("ERROR: " + detail.strip())

    def set_connection(self, text, color):
        def update(_dt):
            self.root.ids.connection.text = "BLUETOOTH  |  " + text
            self.root.ids.connection.color = color
        Clock.schedule_once(update, 0)

    def set_lamp(self, state):
        state = state.upper()
        def update(_dt):
            self.root.ids.lamp.text = state
            if state == "ON":
                self.root.ids.lamp.color = (0.35, 0.95, 0.55, 1)
            elif state == "OFF":
                self.root.ids.lamp.color = (0.75, 0.8, 0.86, 1)
            else:
                self.root.ids.lamp.color = (1, 0.72, 0.35, 1)
        Clock.schedule_once(update, 0)

    def permissions(self, *_):
        # The app connects to a known, already-paired MAC. It does not scan.
        if platform != "android":
            return
        try:
            from android.permissions import request_permissions, Permission
            request_permissions([Permission.BLUETOOTH_CONNECT])
        except Exception as error:
            self.show_error(error)

    def _has_connect_permission(self):
        if platform != "android":
            return True
        try:
            from android.permissions import check_permission, Permission
            return check_permission(Permission.BLUETOOTH_CONNECT)
        except Exception:
            # Android versions before API 31 use the legacy Bluetooth permission.
            return True

    def connect_device(self):
        if self.connected:
            self.set_info("Already connected.")
            return
        if self.connecting:
            self.set_info("Connection attempt is already running.")
            return
        if platform != "android":
            self.set_info("Bluetooth SPP is available in the Android APK.")
            return
        try:
            if not self._has_connect_permission():
                from android.permissions import request_permissions, Permission
                request_permissions([Permission.BLUETOOTH_CONNECT])
                self.set_info("Grant Nearby devices permission, then press CONNECT again.")
                return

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
                    app.set_connection("CONNECTED", (0.35, 0.95, 0.55, 1))
                    app.set_info("SPP connected. Requesting lamp status...")
                    Clock.schedule_once(lambda dt: app.send("STATUS"), 0.35)

                @java_method("()V")
                def onPairingRequired(self):
                    app.set_info("Pair the HC-05 in Android Bluetooth settings.")

                @java_method("()V")
                def onSppConnecting(self):
                    app.set_connection("CONNECTING...", (1, 0.75, 0.3, 1))
                    app.set_info("Opening Bluetooth Classic SPP connection...")

                @java_method("(Ljava/lang/String;)V")
                def onDiagnostic(self, message):
                    app.set_info(str(message))

                @java_method("(Ljava/lang/String;)V")
                def onConnectError(self, message):
                    app.connecting = False
                    app.connected = False
                    app.set_connection("CONNECTION FAILED", (1, 0.35, 0.35, 1))
                    app.show_error(str(message))
                    old = app.bt
                    app.bt = None
                    try:
                        if old:
                            old.close()
                    except Exception as error:
                        app.show_error(error)

                @java_method("(Ljava/lang/String;)V")
                def onLine(self, line):
                    value = str(line).strip()
                    app.set_info("RX: " + value)
                    upper = value.upper().replace(" ", "")
                    if upper in ("STATUS:ON", "LIGHT:ON", "OK:LIGHT_ON"):
                        app.set_lamp("ON")
                    elif upper in ("STATUS:OFF", "LIGHT:OFF", "OK:LIGHT_OFF"):
                        app.set_lamp("OFF")
                    elif upper == "READY":
                        app.set_info("Arduino controller is ready.")
                    elif upper == "PONG":
                        app.set_info("Arduino link test: OK")

                @java_method("(Ljava/lang/String;)V")
                def onDisconnected(self, message):
                    app.connected = False
                    app.connecting = False
                    app.set_connection("DISCONNECTED", (1, 0.65, 0.35, 1))
                    if message:
                        app.set_info(str(message))
                    old = app.bt
                    app.bt = None
                    try:
                        if old:
                            old.close()
                    except Exception as error:
                        app.show_error(error)

            self.bt_listener = BluetoothEvents()
            BluetoothSPP = autoclass("com.mg.smarthome.BluetoothSPP94")
            self.bt = BluetoothSPP(
                activity.getApplicationContext(),
                self.MODULE_MAC,
                self.bt_listener
            )
            self.connecting = True
            self.set_connection("CONNECTING...", (1, 0.75, 0.3, 1))
            self.set_info("MG SMART HOME | HC-05 SPP | UART 9600")
            self.set_info("Target: " + self.MODULE_MAC)
            self.bt.start()
        except Exception as error:
            self.connecting = False
            self.connected = False
            self.bt = None
            self.set_connection("CONNECTION FAILED", (1, 0.35, 0.35, 1))
            self.show_error(error)

    def disconnect_device(self):
        old = self.bt
        self.bt = None
        self.connected = False
        self.connecting = False
        if old:
            try:
                old.close()
            except Exception as error:
                self.show_error(error)
        self.set_connection("DISCONNECTED", (1, 0.65, 0.35, 1))
        self.set_info("Bluetooth disconnected by user.")

    def send(self, command):
        if not self.connected or self.bt is None:
            self.set_info("Connect to the paired HC-05 first.")
            return
        try:
            # Native MGSerialService appends CRLF before writing to the SPP stream.
            self.bt.write(str(command).strip().upper())
            self.set_info("TX: " + str(command).strip().upper())
        except Exception as error:
            self.show_error(error)

    def voice(self):
        if platform != "android":
            self.set_info("Voice control is available in the Android APK.")
            return
        try:
            from android.permissions import check_permission, request_permissions, Permission
            if not check_permission(Permission.RECORD_AUDIO):
                request_permissions([Permission.RECORD_AUDIO])
                self.set_info("Grant microphone permission, then press VOICE CONTROL again.")
                return

            from jnius import autoclass, PythonJavaClass, java_method
            from android.runnable import run_on_ui_thread
            activity = autoclass("org.kivy.android.PythonActivity").mActivity
            SpeechRecognizer = autoclass("android.speech.SpeechRecognizer")
            RecognizerIntent = autoclass("android.speech.RecognizerIntent")
            Intent = autoclass("android.content.Intent")
            if not SpeechRecognizer.isRecognitionAvailable(activity):
                self.set_info("Android speech recognition service is unavailable.")
                return

            app = self
            class Recognition(PythonJavaClass):
                __javainterfaces__ = ["android/speech/RecognitionListener"]
                __javacontext__ = "app"

                @java_method("(Landroid/os/Bundle;)V")
                def onReadyForSpeech(self, params):
                    app.set_info("Listening...")

                @java_method("()V")
                def onBeginningOfSpeech(self): pass

                @java_method("(F)V")
                def onRmsChanged(self, value): pass

                @java_method("([B)V")
                def onBufferReceived(self, value): pass

                @java_method("()V")
                def onEndOfSpeech(self): pass

                @java_method("(I)V")
                def onError(self, error_code):
                    app.set_info("Speech recognition error: " + str(error_code))

                @java_method("(Landroid/os/Bundle;)V")
                def onResults(self, bundle):
                    try:
                        results = bundle.getStringArrayList(
                            SpeechRecognizer.RESULTS_RECOGNITION)
                        if results and results.size():
                            phrase = str(results.get(0)).replace("ي", "ی").replace("ك", "ک")
                            app.set_info("Heard: " + phrase)
                            if "روشن" in phrase:
                                app.send("ON")
                            elif "خاموش" in phrase:
                                app.send("OFF")
                            else:
                                app.set_info("Say: چراغ روشن or چراغ خاموش")
                    except Exception as error:
                        app.show_error(error)

                @java_method("(Landroid/os/Bundle;)V")
                def onPartialResults(self, bundle): pass

                @java_method("(Landroid/os/Bundle;I)V")
                def onEvent(self, event_type, params): pass

            self.listener = Recognition()

            @run_on_ui_thread
            def start_recognition():
                if self.recognizer:
                    self.recognizer.destroy()
                self.recognizer = SpeechRecognizer.createSpeechRecognizer(activity)
                self.recognizer.setRecognitionListener(self.listener)
                intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                                RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE, "fa-IR")
                intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "fa-IR")
                self.recognizer.startListening(intent)

            start_recognition()
        except Exception as error:
            self.show_error(error)

    def on_pause(self):
        # Keep the bound SPP service alive while Android temporarily backgrounds the app.
        return True

    def on_stop(self):
        self.connected = False
        self.connecting = False
        try:
            if self.bt:
                self.bt.close()
                self.bt = None
            if self.recognizer:
                self.recognizer.destroy()
                self.recognizer = None
        except Exception:
            pass

if __name__ == "__main__":
    MGSmartHome().run()
