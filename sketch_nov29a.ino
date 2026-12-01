#include <WiFi.h>
#include <WiFiClientSecure.h>
#include <HTTPClient.h>
#include <ArduinoJson.h>
#include <DHT.h>
#include <time.h>

// ================== CONFIGURACIÓN  ==================
const char* WIFI_SSID     = "iPhone";
const char* WIFI_PASSWORD = "12345678";

const String FIREBASE_URL = "https://invernaderoiot-6cf60-default-rtdb.firebaseio.com";
// =================================================================

// Hora Chile continental (UTC-3)
const long GMT_OFFSET_SEC      = -3 * 3600;
const int  DAYLIGHT_OFFSET_SEC = 0;

// Pines
#define PIN_DHT        4   // DHT11 señal (OUT / S)
#define TIPO_DHT       DHT11
#define PIN_VENTILADOR 26  // Relé Canal 1 (IN1)
#define PIN_BOMBA      27  // Relé Canal 2 (IN2)

// Umbrales del modo automático
const float TEMP_UMBRAL = 32.0; // Enciende ventilador si temp >= 32 °C
const float HUM_UMBRAL  = 45.0; // Enciende bomba si humedad <= 45 %

// Tiempos de actualización
const unsigned long INTERVALO_ACTUADORES = 1200; 
const unsigned long INTERVALO_SENSORES   = 3000; 

DHT dht(PIN_DHT, TIPO_DHT);

unsigned long ultimoTiempoActuadores = 0;
unsigned long ultimoTiempoSensores   = 0;

// Estado local
float ultimaTemp = 0.0;
float ultimaHum  = 0.0;
bool lecturaValida = false;

bool modoAutomatico    = false;
bool comandoVentilador = false;
bool comandoBomba      = false;

bool estadoVentilador = false;
bool estadoBomba      = false;
bool ultimoVentiladorEnviado = false;
bool ultimaBombaEnviada      = false;
bool primerEnvioEstado       = true;

String obtenerHoraActual() {
  struct tm timeinfo;
  if (!getLocalTime(&timeinfo, 100)) {
    return "";
  }
  char buffer[9];
  strftime(buffer, sizeof(buffer), "%H:%M:%S", &timeinfo);
  return String(buffer);
}

void conectarWiFi() {
  if (WiFi.status() == WL_CONNECTED) return;

  Serial.print("Conectando a Wi-Fi: ");
  Serial.println(WIFI_SSID);
  WiFi.mode(WIFI_STA);
  WiFi.begin(WIFI_SSID, WIFI_PASSWORD);

  int intentos = 0;
  while (WiFi.status() != WL_CONNECTED && intentos < 30) {
    delay(500);
    Serial.print(".");
    intentos++;
  }

  if (WiFi.status() == WL_CONNECTED) {
    Serial.println("\nWi-Fi conectado! IP: " + WiFi.localIP().toString());
    configTime(GMT_OFFSET_SEC, DAYLIGHT_OFFSET_SEC, "pool.ntp.org", "time.google.com");
  } else {
    Serial.println("\nNo se pudo conectar al Wi-Fi. Reintentando en el ciclo...");
  }
}

void enviarSensoresFirebase() {
  float h = dht.readHumidity();
  float t = dht.readTemperature();

  if (isnan(h) || isnan(t)) {
    Serial.println("ERROR: No se pudo leer el DHT11 (revisa 3V3, GPIO 4 y GND)");
    return;
  }

  ultimaTemp = t;
  ultimaHum  = h;
  lecturaValida = true;

  WiFiClientSecure client;
  client.setInsecure();
  HTTPClient http;

  String url = FIREBASE_URL + "/invernadero/sensores.json";
  String json = "{\"temperatura\":" + String(t, 1) +
                ",\"humedad\":" + String(h, 0);

  String hora = obtenerHoraActual();
  if (hora.length() > 0) {
    json += ",\"ultima_actualizacion\":\"" + hora + "\"";
  }
  json += "}";

  http.begin(client, url);
  http.addHeader("Content-Type", "application/json");
  int code = http.PATCH(json);

  if (code == 200) {
    Serial.printf("Sensores enviados [%s] -> Temp: %.1f C | Hum: %.0f %%\n",
                  hora.length() > 0 ? hora.c_str() : "sin hora", t, h);
  } else {
    Serial.printf("Error enviando sensores (HTTP %d)\n", code);
  }
  http.end();
}

void leerComandosFirebase() {
  WiFiClientSecure client;
  client.setInsecure();
  HTTPClient http;

  String url = FIREBASE_URL + "/invernadero/actuadores.json";
  http.begin(client, url);
  int code = http.GET();

  if (code == 200) {
    String payload = http.getString();
    if (payload != "null" && payload.length() > 2) {
      JsonDocument doc;
      DeserializationError err = deserializeJson(doc, payload);
      if (!err) {
        modoAutomatico = doc["modo_automatico"] | false;

        // Lee los comandos tipo texto que escribe la app ("V"/"A" y "B"/"P")
        const char* cmdVent  = doc["comando_ventilador"] | "A";
        const char* cmdBomba = doc["comando_bomba"]      | "P";

        comandoVentilador = (String(cmdVent)  == "V");
        comandoBomba      = (String(cmdBomba) == "B");
      } else {
        Serial.println("Error parseando JSON de actuadores");
      }
    }
  } else {
    Serial.printf("Error leyendo actuadores (HTTP %d)\n", code);
  }
  http.end();
}

void aplicarRelesYReportarEstado() {
  if (modoAutomatico) {
    if (lecturaValida) {
      estadoVentilador = (ultimaTemp >= TEMP_UMBRAL);
      estadoBomba      = (ultimaHum  <= HUM_UMBRAL);
    }
  } else {
    estadoVentilador = comandoVentilador;
    estadoBomba      = comandoBomba;
  }

  // Relés activos 
  digitalWrite(PIN_VENTILADOR, estadoVentilador ? LOW : HIGH);
  digitalWrite(PIN_BOMBA,      estadoBomba      ? LOW : HIGH);

  // Reporta el estado real a Firebase solo cuando cambia o al iniciar
  if (primerEnvioEstado ||
      estadoVentilador != ultimoVentiladorEnviado ||
      estadoBomba != ultimaBombaEnviada) {

    WiFiClientSecure client;
    client.setInsecure();
    HTTPClient http;

    String url = FIREBASE_URL + "/invernadero/actuadores.json";
    String json = "{\"ventilador_encendido\":" + String(estadoVentilador ? "true" : "false") +
                  ",\"bomba_encendida\":"      + String(estadoBomba      ? "true" : "false") + "}";

    http.begin(client, url);
    http.addHeader("Content-Type", "application/json");
    int code = http.PATCH(json);

    if (code == 200) {
      ultimoVentiladorEnviado = estadoVentilador;
      ultimaBombaEnviada      = estadoBomba;
      primerEnvioEstado       = false;
      Serial.printf("Estado actualizado [%s] -> Ventilador: %s | Bomba: %s\n",
                    modoAutomatico ? "AUTO" : "MANUAL",
                    estadoVentilador ? "ON" : "OFF",
                    estadoBomba ? "ON" : "OFF");
    } else {
      Serial.printf("Error reportando estado (HTTP %d)\n", code);
    }
    http.end();
  }
}

void setup() {
  Serial.begin(115200);

  // Inicia relés 
  digitalWrite(PIN_VENTILADOR, HIGH);
  digitalWrite(PIN_BOMBA, HIGH);
  pinMode(PIN_VENTILADOR, OUTPUT);
  pinMode(PIN_BOMBA, OUTPUT);

  dht.begin();
  conectarWiFi();

  enviarSensoresFirebase();
  leerComandosFirebase();
  aplicarRelesYReportarEstado();
}

void loop() {
  if (WiFi.status() != WL_CONNECTED) {
    conectarWiFi();
    delay(1000);
    return;
  }

  unsigned long ahora = millis();

  if (ahora - ultimoTiempoSensores >= INTERVALO_SENSORES) {
    ultimoTiempoSensores = ahora;
    enviarSensoresFirebase();
  }

  if (ahora - ultimoTiempoActuadores >= INTERVALO_ACTUADORES) {
    ultimoTiempoActuadores = ahora;
    leerComandosFirebase();
    aplicarRelesYReportarEstado();
  }
}