import queue
import threading
import time
import tkinter as tk
from tkinter import ttk, messagebox
from datetime import datetime

try:
    import serial
    from serial.tools import list_ports
except ImportError:
    serial = None
    list_ports = None

BAUD_RATE = 9600
READ_TIMEOUT = 0.25


class SmartHomeApp:
    def __init__(self, root):
        self.root = root
        self.root.title("MG SMART HOME")
        self.root.geometry("760x570")
        self.root.minsize(680, 500)
        self.root.configure(bg="#101820")
        self.ser = None
        self.stop_event = threading.Event()
        self.events = queue.Queue()
        self.connected = False
        self._style()
        self._build_ui()
        self.refresh_ports()
        self.root.after(100, self._poll_events)
        self.root.protocol("WM_DELETE_WINDOW", self.close)

    def _style(self):
        s = ttk.Style()
        s.theme_use("clam")
        s.configure("TCombobox", padding=6)
        s.configure("Action.TButton", font=("Segoe UI", 10, "bold"), padding=9)
        s.configure("Small.TButton", font=("Segoe UI", 9), padding=5)

    def _build_ui(self):
        h = tk.Frame(self.root, bg="#101820", padx=24, pady=18)
        h.pack(fill="x")
        tk.Label(h, text="MG SMART HOME", fg="#f4f7fa", bg="#101820",
                 font=("Segoe UI", 23, "bold")).pack(anchor="w")
        tk.Label(h, text="Windows controller | HC-05 Bluetooth Classic SPP",
                 fg="#9fb3c8", bg="#101820", font=("Segoe UI", 10)).pack(anchor="w")

        c = tk.Frame(self.root, bg="#1c2b36", padx=18, pady=16)
        c.pack(fill="x", padx=22, pady=(0, 14))
        tk.Label(c, text="SERIAL CONNECTION", fg="#8fb9d8", bg="#1c2b36",
                 font=("Segoe UI", 9, "bold")).grid(row=0, column=0, columnspan=4, sticky="w")
        self.port_var = tk.StringVar()
        self.port_box = ttk.Combobox(c, textvariable=self.port_var, width=28, state="readonly")
        self.port_box.grid(row=1, column=0, padx=(0, 8), pady=(9, 0), sticky="w")
        ttk.Button(c, text="REFRESH", style="Small.TButton",
                   command=self.refresh_ports).grid(row=1, column=1, padx=4, pady=(9, 0))
        self.connect_btn = ttk.Button(c, text="CONNECT", style="Action.TButton",
                                       command=self.toggle_connection)
        self.connect_btn.grid(row=1, column=2, padx=8, pady=(9, 0))
        self.status_var = tk.StringVar(value="DISCONNECTED")
        self.status_label = tk.Label(c, textvariable=self.status_var, fg="#ffbd69",
                                     bg="#1c2b36", font=("Segoe UI", 10, "bold"))
        self.status_label.grid(row=1, column=3, padx=(12, 0), pady=(9, 0), sticky="w")
        c.grid_columnconfigure(3, weight=1)

        area = tk.Frame(self.root, bg="#101820", padx=22)
        area.pack(fill="x")
        tk.Label(area, text="LIGHT CONTROL", fg="#f4f7fa", bg="#101820",
                 font=("Segoe UI", 11, "bold")).pack(anchor="w", pady=(2, 10))
        row = tk.Frame(area, bg="#101820")
        row.pack(fill="x")
        self.on_btn = tk.Button(row, text="TURN ON", command=lambda: self.send("ON"),
                                bg="#16865b", fg="white", font=("Segoe UI", 11, "bold"),
                                relief="flat", padx=18, pady=14, state="disabled")
        self.on_btn.pack(side="left", fill="x", expand=True, padx=(0, 6))
        self.off_btn = tk.Button(row, text="TURN OFF", command=lambda: self.send("OFF"),
                                 bg="#b44343", fg="white", font=("Segoe UI", 11, "bold"),
                                 relief="flat", padx=18, pady=14, state="disabled")
        self.off_btn.pack(side="left", fill="x", expand=True, padx=6)
        self.status_btn = ttk.Button(row, text="REFRESH STATUS", style="Action.TButton",
                                     command=lambda: self.send("STATUS"), state="disabled")
        self.status_btn.pack(side="left", fill="x", expand=True, padx=6)
        self.ping_btn = ttk.Button(row, text="TEST LINK (PING)", style="Action.TButton",
                                   command=lambda: self.send("PING"), state="disabled")
        self.ping_btn.pack(side="left", fill="x", expand=True, padx=(6, 0))

        panel = tk.Frame(self.root, bg="#1c2b36", padx=18, pady=13)
        panel.pack(fill="x", padx=22, pady=16)
        tk.Label(panel, text="CURRENT LIGHT STATE", fg="#9fb3c8", bg="#1c2b36",
                 font=("Segoe UI", 9, "bold")).pack(anchor="w")
        self.light_var = tk.StringVar(value="UNKNOWN")
        tk.Label(panel, textvariable=self.light_var, fg="#f4f7fa", bg="#1c2b36",
                 font=("Segoe UI", 22, "bold")).pack(anchor="w", pady=(3, 0))

        top = tk.Frame(self.root, bg="#101820", padx=22)
        top.pack(fill="x")
        tk.Label(top, text="DIAGNOSTICS", fg="#f4f7fa", bg="#101820",
                 font=("Segoe UI", 10, "bold")).pack(side="left")
        ttk.Button(top, text="CLEAR LOG", style="Small.TButton",
                   command=self.clear_log).pack(side="right")
        self.log = tk.Text(self.root, height=12, bg="#0b1117", fg="#b9d5e8",
                           insertbackground="white", relief="flat", font=("Consolas", 9),
                           padx=10, pady=8, wrap="word")
        self.log.pack(fill="both", expand=True, padx=22, pady=(7, 18))
        self.log.configure(state="disabled")
        self.write_log("Ready. Pair HC-05 in Windows Bluetooth settings, then select its outgoing COM port.")

    def write_log(self, msg):
        stamp = datetime.now().strftime("%H:%M:%S")
        self.log.configure(state="normal")
        self.log.insert("end", f"[{stamp}] {msg}\n")
        self.log.see("end")
        self.log.configure(state="disabled")

    def clear_log(self):
        self.log.configure(state="normal")
        self.log.delete("1.0", "end")
        self.log.configure(state="disabled")

    def refresh_ports(self):
        if list_ports is None:
            return
        ports = list(list_ports.comports())
        self.port_map = {f"{p.device} — {p.description}": p.device for p in ports}
        values = list(self.port_map)
        self.port_box["values"] = values
        if values and self.port_var.get() not in values:
            self.port_var.set(values[0])
        self.write_log("Detected COM ports: " + (", ".join(p.device for p in ports) if ports else "none"))

    def toggle_connection(self):
        self.disconnect() if self.connected else self.connect()

    def connect(self):
        port = getattr(self, "port_map", {}).get(self.port_var.get())
        if not port:
            messagebox.showwarning("Select COM port", "Select the HC-05 outgoing COM port first.")
            return
        try:
            self.ser = serial.Serial(port, BAUD_RATE, timeout=READ_TIMEOUT, write_timeout=2)
            time.sleep(0.8)
            self.ser.reset_input_buffer()
            self.stop_event.clear()
            self.connected = True
            self.set_ui(True)
            self.write_log(f"SERIAL_CONNECTED | port={port} baud={BAUD_RATE}")
            threading.Thread(target=self.reader, daemon=True).start()
            self.send("STATUS")
        except Exception as exc:
            self.write_log(f"CONNECT_ERROR | {type(exc).__name__}: {exc}")
            self.disconnect(log=False)
            messagebox.showerror("Connection failed", str(exc))

    def disconnect(self, log=True):
        self.stop_event.set()
        old, self.ser = self.ser, None
        self.connected = False
        if old:
            try:
                old.close()
            except Exception:
                pass
        self.set_ui(False)
        if log:
            self.write_log("SERIAL_DISCONNECTED")

    def set_ui(self, on):
        self.connect_btn.configure(text="DISCONNECT" if on else "CONNECT")
        state = "normal" if on else "disabled"
        for b in (self.on_btn, self.off_btn, self.status_btn, self.ping_btn):
            b.configure(state=state)
        self.status_var.set("CONNECTED" if on else "DISCONNECTED")
        self.status_label.configure(fg="#54d69a" if on else "#ffbd69")

    def send(self, command):
        if not self.connected or not self.ser:
            self.write_log(f"COMMAND_BLOCKED | {command} | not connected")
            return
        try:
            self.ser.write((command + "\r\n").encode("ascii"))
            self.write_log(f"TX > {command}")
        except Exception as exc:
            self.write_log(f"WRITE_ERROR | {type(exc).__name__}: {exc}")
            self.disconnect()

    def reader(self):
        buf = bytearray()
        while not self.stop_event.is_set():
            current = self.ser
            if current is None:
                break
            try:
                data = current.read(128)
                if not data:
                    continue
                buf.extend(data)
                while b"\n" in buf:
                    raw, _, rest = buf.partition(b"\n")
                    buf = bytearray(rest)
                    line = raw.decode("utf-8", errors="replace").strip("\r \t")
                    if line:
                        self.events.put(("RX", line))
            except Exception as exc:
                if not self.stop_event.is_set():
                    self.events.put(("ERROR", f"{type(exc).__name__}: {exc}"))
                break

    def poll_events(self):
        try:
            while True:
                kind, value = self.events.get_nowait()
                if kind == "RX":
                    self.write_log(f"RX < {value}")
                    u = value.upper().replace(" ", "")
                    if any(x in u for x in ("LIGHT:ON", "STATUS:ON", "OK:LIGHT_ON", "OK:ON")):
                        self.light_var.set("ON")
                    elif any(x in u for x in ("LIGHT:OFF", "STATUS:OFF", "OK:LIGHT_OFF", "OK:OFF")):
                        self.light_var.set("OFF")
                    if "PONG" in u:
                        self.write_log("LINK_TEST_SUCCESS | PONG received")
                else:
                    self.write_log("READ_ERROR | " + value)
                    self.root.after(0, self.disconnect)
        except queue.Empty:
            pass
        self.root.after(100, self.poll_events)

    def close(self):
        self.disconnect(log=False)
        self.root.destroy()


def main():
    root = tk.Tk()
    app = SmartHomeApp(root)
    root.after(100, app.poll_events)
    root.mainloop()


if __name__ == "__main__":
    main()
