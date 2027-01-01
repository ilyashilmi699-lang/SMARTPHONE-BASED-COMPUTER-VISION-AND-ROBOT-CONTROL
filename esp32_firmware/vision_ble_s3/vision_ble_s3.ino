#include <BLEDevice.h>
#include <BLEServer.h>
#include <BLEUtils.h>
#include <BLE2902.h>

// Nordic UART Service (NUS) UUIDs — matches VisionEdge Android BLE client
#define SERVICE_UUID           "6E400001-B5A3-F393-E0A9-E50E24DCCA9E"
#define CHARACTERISTIC_UUID_RX "6E400002-B5A3-F393-E0A9-E50E24DCCA9E" // Phone -> ESP32-S3
#define CHARACTERISTIC_UUID_TX "6E400003-B5A3-F393-E0A9-E50E24DCCA9E" // ESP32-S3 -> Phone

#define BLE_DEVICE_NAME "ESP32S3_VISION"

// Onboard NeoPixel on ESP32-S3 DevKitC-1 (GPIO 48 or 38 depending on board revision)
#ifndef RGB_BUILTIN
#define RGB_BUILTIN 48
#endif

// Optional Ultrasonic Sensor pins (HC-SR04) for Sensor Fusion distance hold
const int TRIG_PIN = 4;
const int ECHO_PIN = 5;

BLEServer* pServer = nullptr;
BLECharacteristic* pTxCharacteristic = nullptr;
bool deviceConnected = false;
bool oldDeviceConnected = false;
bool estopActive = false;
String rxBuffer = "";
String cdcBuffer = "";

// Live PID & speed parameters (tunable from Android Setup tab)
float pidKp = 1.20f;
float pidKd = 0.25f;
int motorBaseSpeed = 160;
int pwmStepPerDiv = 25;
unsigned long lastTelemetryMs = 0;

void setNeoPixel(uint8_t r, uint8_t g, uint8_t b) {
  neopixelWrite(RGB_BUILTIN, r, g, b);
}

String extractJsonString(const String& json, const String& key) {
  String pattern = "\"" + key + "\":\"";
  int start = json.indexOf(pattern);
  if (start < 0) return "";
  start += pattern.length();
  int end = json.indexOf("\"", start);
  if (end < 0) return "";
  return json.substring(start, end);
}

String extractJsonNumber(const String& json, const String& key) {
  String pattern = "\"" + key + "\":";
  int start = json.indexOf(pattern);
  if (start < 0) return "";
  start += pattern.length();
  int endComma = json.indexOf(",", start);
  int endBrace = json.indexOf("}", start);
  int end = (endComma >= 0 && (endBrace < 0 || endComma < endBrace)) ? endComma : endBrace;
  if (end < 0) return "";
  return json.substring(start, end);
}

void sendBleText(const String& msg) {
  if (deviceConnected && pTxCharacteristic != nullptr) {
    String line = msg + "\n";
    pTxCharacteristic->setValue((uint8_t*)line.c_str(), line.length());
    pTxCharacteristic->notify();
  }
  // Also transmit back to smartphone if connected via USB CDC
  if (Serial) {
    Serial.println(msg);
  }
}

float readUltrasonicCm() {
  digitalWrite(TRIG_PIN, LOW);
  delayMicroseconds(2);
  digitalWrite(TRIG_PIN, HIGH);
  delayMicroseconds(10);
  digitalWrite(TRIG_PIN, LOW);
  unsigned long duration = pulseIn(ECHO_PIN, HIGH, 12000UL); // 12ms timeout (~2m)
  if (duration == 0) return -1.0f;
  return (duration * 0.0343f) / 2.0f;
}

void handleVisionPacket(const String& packet) {
  String moduleId = extractJsonString(packet, "m");

  // 1. Emergency Stop & Manual / Holonomic Drive Control
  if (moduleId == "ctrl") {
    String cmd = extractJsonString(packet, "cmd");
    String drive = extractJsonString(packet, "drive");
    String vx = extractJsonNumber(packet, "vx");
    String vy = extractJsonNumber(packet, "vy");
    String w = extractJsonNumber(packet, "w");
    if (cmd == "ESTOP") {
      estopActive = true;
      setNeoPixel(60, 0, 0); // Bright Red
      Serial.println("[CTRL] EMERGENCY STOP!");
      sendBleText("ACK:ESTOP");
    } else {
      estopActive = false;
      setNeoPixel(0, 35, 35);
      Serial.print("[CTRL ");
      Serial.print(drive.length() > 0 ? drive : "STANDARD");
      Serial.print("] cmd=");
      Serial.print(cmd);
      if (vx.length() > 0) {
        Serial.print(" vx=");
        Serial.print(vx);
        Serial.print(" vy=");
        Serial.print(vy);
        Serial.print(" w=");
        Serial.print(w);
      }
      Serial.println();
      sendBleText("ACK:CTRL:" + cmd);
    }
    return;
  }

  // 2. Live PID & Grid Speed Tuning (General + LF + Sumo Tuner)
  if (moduleId == "tuner") {
    String profile = extractJsonString(packet, "p");
    String cmd = extractJsonString(packet, "cmd");
    if (cmd.length() > 0) {
      Serial0.print("[TUNER ");
      Serial0.print(profile);
      Serial0.print("] CMD=");
      Serial0.println(cmd);
      setNeoPixel(0, 50, 20);
      sendBleText("ACK:TUNER:" + cmd);
      return;
    }
    if (profile == "LF") {
      pidKp = extractJsonNumber(packet, "kp").toFloat();
      pidKd = extractJsonNumber(packet, "kd").toFloat();
      String baseStr = extractJsonNumber(packet, "base");
      if (baseStr.length() > 0) motorBaseSpeed = constrain(baseStr.toInt(), 60, 255);
      sendBleText("ACK:TUNER:LF_OK");
    } else if (profile == "SUMO") {
      String atkStr = extractJsonNumber(packet, "atk");
      if (atkStr.length() > 0) motorBaseSpeed = constrain(atkStr.toInt(), 60, 255);
      sendBleText("ACK:TUNER:SUMO_OK");
    }
    Serial0.print("[TUNER ");
    Serial0.print(profile);
    Serial0.print("] ");
    Serial0.println(packet);
    setNeoPixel(0, 50, 20);
    return;
  }

  if (moduleId == "tune") {
    pidKp = extractJsonNumber(packet, "kp").toFloat();
    pidKd = extractJsonNumber(packet, "kd").toFloat();
    motorBaseSpeed = extractJsonNumber(packet, "spd").toInt();
    String stepStr = extractJsonNumber(packet, "stepDiv");
    if (stepStr.length() > 0) pwmStepPerDiv = stepStr.toInt();
    Serial0.print("[TUNE] Kp=");
    Serial0.print(pidKp);
    Serial0.print(" Kd=");
    Serial0.print(pidKd);
    Serial0.print(" BasePWM=");
    Serial0.print(motorBaseSpeed);
    Serial0.print(" Step/Div=");
    Serial0.println(pwmStepPerDiv);
    setNeoPixel(0, 50, 20);
    sendBleText("ACK:TUNE_OK");
    return;
  }

  // 3. 9-Axis IMU Streaming
  if (moduleId == "imu") {
    String filter = extractJsonString(packet, "f");
    String x = extractJsonNumber(packet, "x");
    String y = extractJsonNumber(packet, "y");
    String z = extractJsonNumber(packet, "z");
    Serial.print("[IMU ");
    Serial.print(filter);
    Serial.print("] X(Roll)=");
    Serial.print(x);
    Serial.print(" Y(Pitch)=");
    Serial.print(y);
    Serial.print(" Z(Yaw)=");
    Serial.println(z);
    setNeoPixel(25, 0, 35);
    return;
  }

  // 4. Vision / Line / QR Packets
  String label = extractJsonString(packet, "l");
  String value = extractJsonString(packet, "v");
  String cmd = extractJsonString(packet, "cmd");
  String dx = extractJsonNumber(packet, "dx");
  String dy = extractJsonNumber(packet, "dy");
  String divOff = extractJsonNumber(packet, "div");
  String pL = extractJsonNumber(packet, "pL");
  String pR = extractJsonNumber(packet, "pR");

  Serial0.println("----------------------------------------");
  Serial0.print("[RX] Module : ");
  Serial0.println(moduleId);
  Serial0.print("[RX] Label  : ");
  Serial0.println(label);
  if (value.length() > 0) {
    Serial0.print("[RX] Value  : ");
    Serial0.println(value);
  }
  if (cmd.length() > 0) {
    Serial0.print("[MOVE] Cmd  : ");
    Serial0.print(cmd);
    Serial0.print(" | dx=");
    Serial0.print(dx);
    Serial0.print(" dy=");
    Serial0.println(dy);
  }
  if (divOff.length() > 0) {
    Serial0.print("[GRID] div=");
    Serial0.print(divOff);
    Serial0.print(" | pwmL=");
    Serial0.print(pL);
    Serial0.print(" pwmR=");
    Serial0.println(pR);
  }

  if (moduleId == "qr") {
    setNeoPixel(0, 40, 40); // Cyan for QR
    sendBleText("ACK:QR:" + value);
  } else if (moduleId == "line") {
    setNeoPixel(0, 30, 50); // Blue-cyan for Line Follower
    sendBleText("ACK:LINE:" + cmd);
  } else if (moduleId == "obj" || moduleId == "pretrained" || moduleId == "tflite_det") {
    setNeoPixel(40, 28, 0); // Amber for Object Detection
    sendBleText("ACK:OBJ:" + label);
  } else if (moduleId == "ping") {
    setNeoPixel(0, 50, 0); // Bright Green for Ping
    sendBleText("ACK:PONG");
  } else {
    setNeoPixel(25, 0, 35);
    sendBleText("ACK:" + label);
  }

  delay(40);
  if (deviceConnected && !estopActive) {
    setNeoPixel(0, 15, 0);
  }
}

class ServerCallbacks : public BLEServerCallbacks {
  void onConnect(BLEServer* server) override {
    deviceConnected = true;
    estopActive = false;
    Serial.println("[BLE] Smartphone connected");
    setNeoPixel(0, 15, 0);
  }

  void onDisconnect(BLEServer* server) override {
    deviceConnected = false;
    Serial.println("[BLE] Smartphone disconnected");
    setNeoPixel(25, 0, 0);
  }
};

class RxCallbacks : public BLECharacteristicCallbacks {
  void onWrite(BLECharacteristic* characteristic) override {
    String chunk = characteristic->getValue();
    for (size_t i = 0; i < chunk.length(); i++) {
      char c = chunk[i];
      if (c == '\n') {
        rxBuffer.trim();
        if (rxBuffer.length() > 0) {
          handleVisionPacket(rxBuffer);
        }
        rxBuffer = "";
      } else if (rxBuffer.length() < 512) {
        rxBuffer += c;
      }
    }
  }
};

void setup() {
  pinMode(TRIG_PIN, OUTPUT);
  pinMode(ECHO_PIN, INPUT);
  Serial.begin(115200);   // USB CDC port <-> Smartphone (when USB CDC On Boot = Enabled)
  Serial0.begin(115200);  // UART/TTL port <-> Arduino Serial Monitor
  delay(500);
  Serial0.println();
  Serial0.println("=== VisionEdge ESP32-S3 BLE + USB CDC Receiver ===");
  Serial0.println("Enable 'USB CDC On Boot' in Arduino IDE for wired USB CDC.");

  setNeoPixel(0, 0, 20);

  BLEDevice::init(BLE_DEVICE_NAME);
  pServer = BLEDevice::createServer();
  pServer->setCallbacks(new ServerCallbacks());

  BLEService* pService = pServer->createService(SERVICE_UUID);

  pTxCharacteristic = pService->createCharacteristic(
    CHARACTERISTIC_UUID_TX,
    BLECharacteristic::PROPERTY_NOTIFY
  );
  pTxCharacteristic->addDescriptor(new BLE2902());

  BLECharacteristic* pRxCharacteristic = pService->createCharacteristic(
    CHARACTERISTIC_UUID_RX,
    BLECharacteristic::PROPERTY_WRITE | BLECharacteristic::PROPERTY_WRITE_NR
  );
  pRxCharacteristic->setCallbacks(new RxCallbacks());

  pService->start();

  BLEAdvertising* pAdvertising = BLEDevice::getAdvertising();
  pAdvertising->addServiceUUID(SERVICE_UUID);
  pAdvertising->setScanResponse(true);
  BLEDevice::startAdvertising();

  Serial.print("[BLE] Advertising as: ");
  Serial.println(BLE_DEVICE_NAME);
}

void loop() {
  if (!deviceConnected && oldDeviceConnected) {
    delay(300);
    pServer->startAdvertising();
    Serial.println("[BLE] Restarted advertising...");
    setNeoPixel(0, 0, 20);
    oldDeviceConnected = deviceConnected;
  }
  if (deviceConnected && !oldDeviceConnected) {
    oldDeviceConnected = deviceConnected;
  }

  // Read wired USB CDC packets from smartphone (Serial)
  while (Serial.available()) {
    char c = (char)Serial.read();
    if (c == '\n') {
      cdcBuffer.trim();
      if (cdcBuffer.length() > 0) {
        Serial0.print("[CDC RX] ");
        Serial0.println(cdcBuffer);
        handleVisionPacket(cdcBuffer);
      }
      cdcBuffer = "";
    } else if (cdcBuffer.length() < 512) {
      cdcBuffer += c;
    }
  }

  // Send Sensor Fusion distance telemetry back to smartphone every 500ms
  if ((deviceConnected || Serial) && (millis() - lastTelemetryMs >= 500)) {
    lastTelemetryMs = millis();
    float distCm = readUltrasonicCm();
    if (distCm > 0.0f) {
      String tel = "{\"dist\":" + String(distCm, 1) + "}";
      sendBleText(tel);
    }
  }

  delay(15);
}
