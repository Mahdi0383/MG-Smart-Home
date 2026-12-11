#include <SoftwareSerial.h>
#include <string.h>

// HC-05: module TX -> Arduino D10, module RX <- Arduino D11 through
// a 5V-to-3.3V resistor divider. Bluetooth UART: 9600 baud.
SoftwareSerial bluetooth(10, 11); // Arduino RX, TX

// D7 drives a transistor/relay-driver stage, NOT a bare relay coil.
const byte OUTPUT_PIN = 7;
bool outputState = false;

char commandBuffer[16];
byte commandLength = 0;
bool discardUntilNewline = false;

void reportStatus() {
  bluetooth.println(outputState ? "LIGHT: ON" : "LIGHT: OFF");
}

void setOutput(bool enabled) {
  outputState = enabled;
  digitalWrite(OUTPUT_PIN, enabled ? HIGH : LOW);
  reportStatus();
}

void processCommand() {
  commandBuffer[commandLength] = '\0';

  // Normalize ASCII lowercase without allocating Arduino String objects.
  for (byte i = 0; i < commandLength; i++) {
    if (commandBuffer[i] >= 'a' && commandBuffer[i] <= 'z') {
      commandBuffer[i] -= ('a' - 'A');
    }
  }

  if (strcmp(commandBuffer, "ON") == 0) {
    setOutput(true);
  } else if (strcmp(commandBuffer, "OFF") == 0) {
    setOutput(false);
  } else if (strcmp(commandBuffer, "STATUS") == 0) {
    reportStatus();
  } else if (commandLength > 0) {
    bluetooth.println("ERR: UNKNOWN COMMAND");
  }
}

void setup() {
  pinMode(OUTPUT_PIN, OUTPUT);
  digitalWrite(OUTPUT_PIN, LOW);
  outputState = false;

  bluetooth.begin(9600);
  bluetooth.println("READY");
  reportStatus();
}

void loop() {
  while (bluetooth.available() > 0) {
    const char incoming = (char)bluetooth.read();

    if (incoming == '\r') {
      continue;
    }

    if (incoming == '\n') {
      if (!discardUntilNewline) {
        processCommand();
      } else {
        bluetooth.println("ERR: COMMAND TOO LONG");
      }
      commandLength = 0;
      discardUntilNewline = false;
      continue;
    }

    if (!discardUntilNewline) {
      if (commandLength < sizeof(commandBuffer) - 1) {
        commandBuffer[commandLength++] = incoming;
      } else {
        discardUntilNewline = true;
      }
    }
  }
}
