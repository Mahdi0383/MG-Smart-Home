#include <SoftwareSerial.h>
SoftwareSerial bluetooth(10, 11); // Arduino RX, TX
const byte OUTPUT_PIN = 7; // logic output to your completed relay driver
bool outputState = false;
void report() { bluetooth.println(outputState ? "ON" : "OFF"); }
void setOutput(bool on) {
  outputState = on;
  digitalWrite(OUTPUT_PIN, on ? HIGH : LOW);
  report();
}
void setup() {
  pinMode(OUTPUT_PIN, OUTPUT);
  digitalWrite(OUTPUT_PIN, LOW);
  bluetooth.begin(9600);
  bluetooth.println("READY");
}
void loop() {
  if (bluetooth.available()) {
    String c = bluetooth.readStringUntil('\n');
    c.trim(); c.toUpperCase();
    if (c == "ON") setOutput(true);
    else if (c == "OFF") setOutput(false);
    else if (c == "STATUS") report();
  }
}
