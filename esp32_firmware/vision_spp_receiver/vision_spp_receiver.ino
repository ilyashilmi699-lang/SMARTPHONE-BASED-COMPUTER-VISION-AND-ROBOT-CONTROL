#include "BluetoothSerial.h"

#if !defined(CONFIG_BT_ENABLED) || !defined(CONFIG_BLUEDROID_ENABLED)
#error Bluetooth is not enabled! Please enable it in menuconfig.
#endif

BluetoothSerial SerialBT;

const char* BT_DEVICE_NAME = "ESP32_VISION_NODE";
const int LED_PIN = 2; // Onboard LED on most ESP32 DevKit boards

String rxBuffer = "";

String extractJsonString(const String& json, const String& key) {
  String pattern = "\"" + key + "\":\"";
  int start = json.indexOf(pattern);
  if (start < 0) return "";
  start += pattern.length();
  int end = json.indexOf("\"", start);
  if (end < 0) return "";
  return json.substring(start, end);
}

void handleVisionPacket(const String& packet) {
  String moduleId = extractJsonString(packet, "m");
  String label = extractJsonString(packet, "l");
  String value = extractJsonString(packet, "v");

  Serial.print("[VISION] module=");
  Serial.print(moduleId);
  Serial.print(" label=");
  Serial.print(label);
  if (value.length() > 0) {
    Serial.print(" value=");
    Serial.print(value);
  }
  Serial.println();

  // Example actuator trigger: pulse onboard LED on any valid detection
  if (moduleId == "obj" || moduleId == "qr" || moduleId == "ping") {
    digitalWrite(LED_PIN, HIGH);
    delay(30);
    digitalWrite(LED_PIN, LOW);

    // Send compact ACK back to Android Serial Monitor
    String ack = "ACK:" + (value.length() > 0 ? value : label);
    SerialBT.println(ack);
  }
}

void setup() {
  pinMode(LED_PIN, OUTPUT);
  digitalWrite(LED_PIN, LOW);

  Serial.begin(115200);
  SerialBT.begin(BT_DEVICE_NAME);
  Serial.print("Bluetooth SPP ready. Pair with: ");
  Serial.println(BT_DEVICE_NAME);
}

void loop() {
  while (SerialBT.available()) {
    char c = (char)SerialBT.read();
    if (c == '\n') {
      rxBuffer.trim();
      if (rxBuffer.length() > 0) {
        handleVisionPacket(rxBuffer);
      }
      rxBuffer = "";
    } else if (rxBuffer.length() < 256) {
      rxBuffer += c;
    }
  }
  delay(5);
}
