#include <BLEDevice.h>
#include <BLEServer.h>
#include <BLEUtils.h>
#include <BLE2902.h>
#include <Wire.h>
#include <Adafruit_VL53L0X.h>
#include <Adafruit_GFX.h>
#include <Adafruit_SSD1306.h>

// Nordic UART Service (NUS) UUIDs — matches VisionEdge Android BLE client
#define SERVICE_UUID           "6E400001-B5A3-F393-E0A9-E50E24DCCA9E"
#define CHARACTERISTIC_UUID_RX "6E400002-B5A3-F393-E0A9-E50E24DCCA9E" // Phone -> ESP32-C3
#define CHARACTERISTIC_UUID_TX "6E400003-B5A3-F393-E0A9-E50E24DCCA9E" // ESP32-C3 -> Phone

#define BLE_DEVICE_NAME "ESP32C3_VISION"

// Onboard LED on ESP32-C3 SuperMini (active-LOW). Uncomment USE_NEOPIXEL for DevKitM-1 RGB LED.
// #define USE_NEOPIXEL
const int LED_PIN = 8;

// Shared I2C bus (VL53L0X ToF + SSD1306 OLED)
const int I2C_SDA_PIN = 8;
const int I2C_SCL_PIN = 9;

// OLED 128x64 I2C (usually 0x3C)
#define SCREEN_WIDTH 128
#define SCREEN_HEIGHT 64
#define OLED_ADDR 0x3C
Adafruit_SSD1306 display(SCREEN_WIDTH, SCREEN_HEIGHT, &Wire, -1);
bool oledReady = false;

// VL53L0X Time-of-Flight Distance Sensor
Adafruit_VL53L0X lox = Adafruit_VL53L0X();
bool vl53Ready = false;

// 4-Motor Mecanum Pinout (2-pin PWM per motor for DRV8833 / MX1508 / L9110S / L298N jumpered ENA/ENB)
const int FL_IN1 = 1,  FL_IN2 = 2;   // Front-Left
const int FR_IN1 = 3,  FR_IN2 = 4;   // Front-Right
const int BL_IN1 = 20,  BL_IN2 = 21;   // Back-Left
const int BR_IN1 = 10, BR_IN2 = 0;  // Back-Right (GPIO 20 free when using Native USB CDC)

BLEServer* pServer = nullptr;
BLECharacteristic* pTxCharacteristic = nullptr;
bool deviceConnected = false;
bool oldDeviceConnected = false;
bool estopActive = false;
String rxBuffer = "";
String cdcBuffer = "";

// Live tuning & telemetry state
float pidKp = 1.20f;
float pidKd = 0.25f;
int motorBaseSpeed = 160;
int pwmStepPerDiv = 25;
float lastDistCm = -1.0f;
String lastCmd = "STOP";
String lastInfo = "IDLE";
int lastPwmFL = 0, lastPwmFR = 0, lastPwmBL = 0, lastPwmBR = 0;

unsigned long lastTelemetryMs = 0;
unsigned long lastOledMs = 0;
bool usbConnected = false;
unsigned long lastUsbMs = 0;

void setStatusLed(bool on, uint8_t r = 0, uint8_t g = 20, uint8_t b = 0) {
#ifdef USE_NEOPIXEL
  neopixelWrite(LED_PIN, on ? r : 0, on ? g : 0, on ? b : 0);
#else
  digitalWrite(LED_PIN, on ? LOW : HIGH);
#endif
}

// Drive a single motor (-255 .. +255) using 2-pin PWM
void setMotor(int pinA, int pinB, int speed) {
  int s = constrain(speed, -255, 255);
  if (s > 0) {
    analogWrite(pinA, s);
    analogWrite(pinB, 0);
  } else if (s < 0) {
    analogWrite(pinA, 0);
    analogWrite(pinB, -s);
  } else {
    analogWrite(pinA, 0);
    analogWrite(pinB, 0);
  }
}

void stopAllMotors() {
  lastPwmFL = lastPwmFR = lastPwmBL = lastPwmBR = 0;
  setMotor(FL_IN1, FL_IN2, 0);
  setMotor(FR_IN1, FR_IN2, 0);
  setMotor(BL_IN1, BL_IN2, 0);
  setMotor(BR_IN1, BR_IN2, 0);
}

/**
 * Mecanum 4-wheel inverse kinematics:
 *  vx: strafe (-1.0 left .. +1.0 right)
 *  vy: forward (-1.0 reverse .. +1.0 forward)
 *  w : rotate (-1.0 CCW/left .. +1.0 CW/right)
 */
void driveMecanum(float vx, float vy, float w) {
  if (estopActive) {
    stopAllMotors();
    return;
  }

  float fl = vy + vx + w;
  float fr = vy - vx - w;
  float bl = vy - vx + w;
  float br = vy + vx - w;

  float maxMag = max(1.0f, max(max(fabsf(fl), fabsf(fr)), max(fabsf(bl), fabsf(br))));
  lastPwmFL = (int)((fl / maxMag) * motorBaseSpeed);
  lastPwmFR = (int)((fr / maxMag) * motorBaseSpeed);
  lastPwmBL = (int)((bl / maxMag) * motorBaseSpeed);
  lastPwmBR = (int)((br / maxMag) * motorBaseSpeed);

  setMotor(FL_IN1, FL_IN2, lastPwmFL);
  setMotor(FR_IN1, FR_IN2, lastPwmFR);
  setMotor(BL_IN1, BL_IN2, lastPwmBL);
  setMotor(BR_IN1, BR_IN2, lastPwmBR);
}

void driveDifferentialPwm(int leftPwm, int rightPwm) {
  if (estopActive) {
    stopAllMotors();
    return;
  }
  lastPwmFL = lastPwmBL = constrain(leftPwm, -255, 255);
  lastPwmFR = lastPwmBR = constrain(rightPwm, -255, 255);
  setMotor(FL_IN1, FL_IN2, lastPwmFL);
  setMotor(BL_IN1, BL_IN2, lastPwmBL);
  setMotor(FR_IN1, FR_IN2, lastPwmFR);
  setMotor(BR_IN1, BR_IN2, lastPwmBR);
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

void sendTextToPhone(const String& msg) {
  if (deviceConnected && pTxCharacteristic != nullptr) {
    String line = msg + "\n";
    pTxCharacteristic->setValue((uint8_t*)line.c_str(), line.length());
    pTxCharacteristic->notify();
  }
  if (Serial) {
    Serial.println(msg);
  }
}

float readDistanceCm() {
  if (!vl53Ready) return -1.0f;
  VL53L0X_RangingMeasurementData_t measure;
  lox.rangingTest(&measure, false);
  if (measure.RangeStatus != 4 && measure.RangeMilliMeter > 0 && measure.RangeMilliMeter < 2000) {
    return measure.RangeMilliMeter / 10.0f;
  }
  return -1.0f;
}

void updateOled() {
  if (!oledReady) return;
  display.clearDisplay();
  display.setTextSize(1);
  display.setTextColor(SSD1306_WHITE);

  // Header
  display.setCursor(0, 0);
  display.print("VisionEdge C3 ");
  if (estopActive) {
    display.print("[ESTP]");
  } else if (deviceConnected) {
    display.print("[BLE]");
  }else if (usbConnected) {
  display.print("[USB]");
  } else {
    display.print("[WAIT]");
  }

  // Command & Distance
  display.setCursor(0, 14);
  display.print("CMD: ");
  display.print(lastCmd);

  display.setCursor(0, 26);
  display.print("DIST: ");
  if (lastDistCm > 0.0f) {
    display.print(lastDistCm, 1);
    display.print(" cm");
  } else {
    display.print("--");
  }

  // Object / QR / IMU info
  display.setCursor(0, 38);
  display.print(lastInfo.substring(0, 20));

  // Motor PWM readout
  display.setCursor(0, 52);
  display.print("FL:");
  display.print(lastPwmFL);
  display.print(" FR:");
  display.print(lastPwmFR);

  display.display();
}

void handleVisionPacket(const String& packet) {
  String moduleId = extractJsonString(packet, "m");

  // 1. Emergency Stop & Manual / Mecanum Holonomic Control
  if (moduleId == "ctrl") {
    String cmd = extractJsonString(packet, "cmd");
    if (cmd == "ESTOP") {
      estopActive = true;
      lastCmd = "ESTOP";
      lastInfo = "EMERGENCY STOP";
      stopAllMotors();
      setStatusLed(true, 60, 0, 0);
      sendTextToPhone("ACK:ESTOP");
    } else {
      estopActive = false;
      lastCmd = cmd.length() > 0 ? cmd : "STOP";
      String vxStr = extractJsonNumber(packet, "vx");
      String vyStr = extractJsonNumber(packet, "vy");
      String wStr = extractJsonNumber(packet, "w");
      float vx = vxStr.toFloat();
      float vy = vyStr.toFloat();
      float w = wStr.toFloat();

      // If button-only command sent without vx/vy/w, map common actions
      if (vx == 0.0f && vy == 0.0f && w == 0.0f) {
        if (cmd == "FWD") vy = 1.0f;
        else if (cmd == "REV") vy = -1.0f;
        else if (cmd == "STRAFE_L" || cmd == "LEFT") vx = -1.0f;
        else if (cmd == "STRAFE_R" || cmd == "RIGHT") vx = 1.0f;
        else if (cmd == "ROT_L") w = -1.0f;
        else if (cmd == "ROT_R") w = 1.0f;
      }

      driveMecanum(vx, vy, w);
      lastInfo = "CTRL:" + lastCmd;
      setStatusLed(true, 0, 35, 35);
      sendTextToPhone("ACK:CTRL:" + lastCmd);
    }
    return;
  }

  // 2. Live PID & Grid Speed Tuning (General + LF + Sumo Tuner)
  if (moduleId == "tuner") {
    String profile = extractJsonString(packet, "p");
    String cmd = extractJsonString(packet, "cmd");
    if (cmd.length() > 0) {
      lastInfo = "TUNER:" + profile + ":" + cmd;
      setStatusLed(true, 0, 50, 20);
      sendTextToPhone("ACK:TUNER:" + cmd);
      return;
    }
    if (profile == "LF") {
      pidKp = extractJsonNumber(packet, "kp").toFloat();
      pidKd = extractJsonNumber(packet, "kd").toFloat();
      String baseStr = extractJsonNumber(packet, "base");
      if (baseStr.length() > 0) motorBaseSpeed = constrain(baseStr.toInt(), 60, 255);
      lastInfo = "LF Kp:" + String(pidKp, 2) + " Kd:" + String(pidKd, 2);
      setStatusLed(true, 0, 50, 20);
      sendTextToPhone("ACK:TUNER:LF_OK");
    } else if (profile == "SUMO") {
      String atkStr = extractJsonNumber(packet, "atk");
      String distStr = extractJsonNumber(packet, "dist");
      if (atkStr.length() > 0) motorBaseSpeed = constrain(atkStr.toInt(), 60, 255);
      lastInfo = "SUMO ATK:" + atkStr + " D:" + distStr;
      setStatusLed(true, 40, 20, 0);
      sendTextToPhone("ACK:TUNER:SUMO_OK");
    }
    Serial.print("[TUNER ");
    Serial.print(profile);
    Serial.print("] ");
    Serial.println(packet);
    return;
  }

  if (moduleId == "tune") {
    pidKp = extractJsonNumber(packet, "kp").toFloat();
    pidKd = extractJsonNumber(packet, "kd").toFloat();
    motorBaseSpeed = constrain(extractJsonNumber(packet, "spd").toInt(), 60, 255);
    String stepStr = extractJsonNumber(packet, "stepDiv");
    if (stepStr.length() > 0) pwmStepPerDiv = stepStr.toInt();
    lastInfo = "PWM:" + String(motorBaseSpeed) + " S:" + String(pwmStepPerDiv);
    setStatusLed(true, 0, 50, 20);
    sendTextToPhone("ACK:TUNE_OK");
    return;
  }

  // 3. 9-Axis IMU Streaming
  if (moduleId == "imu") {
    String x = extractJsonNumber(packet, "x");
    String y = extractJsonNumber(packet, "y");
    String act = extractJsonString(packet, "act");
    lastInfo = "X:" + x + " Y:" + y + " " + act;
    setStatusLed(true, 25, 0, 35);
    return;
  }

  // 4. Vision / Line / QR Packets (+ Grid PWM & VL53L0X distance safety stop)
  String label = extractJsonString(packet, "l");
  String value = extractJsonString(packet, "v");
  String cmd = extractJsonString(packet, "cmd");
  String pLStr = extractJsonNumber(packet, "pL");
  String pRStr = extractJsonNumber(packet, "pR");

  if (moduleId == "qr") {
    lastInfo = "QR:" + value;
    setStatusLed(true, 0, 40, 40);
    sendTextToPhone("ACK:QR:" + value);
  } else if (moduleId == "line" || moduleId == "obj" || moduleId == "pretrained" || moduleId == "tflite_det") {
    lastCmd = cmd.length() > 0 ? cmd : "STOP";
    lastInfo = label + " " + lastCmd;

    // Sensor fusion safety stop using VL53L0X physical distance (< 20 cm)
    if (lastCmd == "STOP" || (lastDistCm > 0.0f && lastDistCm <= 20.0f)) {
      lastCmd = "STOP";
      stopAllMotors();
    } else if (pLStr.length() > 0 && pRStr.length() > 0) {
      driveDifferentialPwm(pLStr.toInt(), pRStr.toInt());
    } else if (lastCmd == "LEFT") {
      driveMecanum(0.0f, 0.0f, -0.7f);
    } else if (lastCmd == "RIGHT") {
      driveMecanum(0.0f, 0.0f, 0.7f);
    } else if (lastCmd == "FWD") {
      driveMecanum(0.0f, 0.8f, 0.0f);
    }

    setStatusLed(true, 40, 28, 0);
    sendTextToPhone("ACK:OBJ:" + label);
  } else if (moduleId == "ping") {
    lastInfo = "PING OK";
    setStatusLed(true, 0, 50, 0);
    sendTextToPhone("ACK:PONG");
  } else {
    lastInfo = label;
    setStatusLed(true, 25, 0, 35);
    sendTextToPhone("ACK:" + label);
  }
}

class ServerCallbacks : public BLEServerCallbacks {
  void onConnect(BLEServer* server) override {
    deviceConnected = true;
    estopActive = false;
    lastInfo = "BLE CONNECTED";
    setStatusLed(false);
  }

  void onDisconnect(BLEServer* server) override {
    deviceConnected = false;
    lastCmd = "STOP";
    lastInfo = "BLE LOST";
    stopAllMotors();
    setStatusLed(true, 25, 0, 0);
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
  pinMode(LED_PIN, OUTPUT);
  pinMode(FL_IN1, OUTPUT); pinMode(FL_IN2, OUTPUT);
  pinMode(FR_IN1, OUTPUT); pinMode(FR_IN2, OUTPUT);
  pinMode(BL_IN1, OUTPUT); pinMode(BL_IN2, OUTPUT);
  pinMode(BR_IN1, OUTPUT); pinMode(BR_IN2, OUTPUT);
  stopAllMotors();
  setStatusLed(true, 0, 0, 20);

  Serial.begin(115200);
  delay(400);
  Serial.println();
  Serial.println("=== VisionEdge ESP32-C3 Mecanum + VL53L0X + OLED ===");

  Wire.begin(I2C_SDA_PIN, I2C_SCL_PIN);

  // Init OLED SSD1306 (0x3C)
  oledReady = display.begin(SSD1306_SWITCHCAPVCC, OLED_ADDR);
  if (oledReady) {
    display.clearDisplay();
    display.setTextSize(1);
    display.setTextColor(SSD1306_WHITE);
    display.setCursor(0, 16);
    display.println("VisionEdge ESP32-C3");
    display.setCursor(0, 32);
    display.println("Mecanum + VL53L0X");
    display.display();
  } else {
    Serial.println("[OLED] SSD1306 not found at 0x3C");
  }

  // Init VL53L0X ToF distance sensor
  vl53Ready = lox.begin();
  if (vl53Ready) {
    Serial.println("[TOF] VL53L0X ready (SDA=4, SCL=5)");
  } else {
    Serial.println("[TOF] VL53L0X not found!");
  }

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
    setStatusLed(true, 0, 0, 20);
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
        handleVisionPacket(cdcBuffer);
      }
      cdcBuffer = "";
    } else if (cdcBuffer.length() < 512) {
      cdcBuffer += c;
    }
  }

  // Read VL53L0X & send telemetry back to smartphone every 500ms
  if (millis() - lastTelemetryMs >= 500) {
    lastTelemetryMs = millis();
    lastDistCm = readDistanceCm();
    if (lastDistCm > 0.0f && (deviceConnected || Serial)) {
      String tel = "{\"dist\":" + String(lastDistCm, 1) + "}";
      sendTextToPhone(tel);
    }
  }

  // Refresh OLED every 150ms
  if (oledReady && (millis() - lastOledMs >= 150)) {
    lastOledMs = millis();
    updateOled();
  }

  delay(10);
}
