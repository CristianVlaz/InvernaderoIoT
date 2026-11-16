package com.example.invernaderoiot

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.graphics.Paint
import android.os.Build
import android.os.Bundle
import android.util.Base64
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Person
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.example.invernaderoiot.ui.theme.InvernaderoIoTTheme
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.database.DataSnapshot
import com.google.firebase.database.DatabaseError
import com.google.firebase.database.FirebaseDatabase
import com.google.firebase.database.ValueEventListener
import kotlinx.coroutines.delay
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.crypto.Cipher
import javax.crypto.spec.SecretKeySpec

// Clase para guardar los datos de cada usuario
data class Usuario(
    val correo: String,
    var claveHash: String,
    val rol: String, // "ADMIN" o "USUARIO"
    var verificado: Boolean,
    val codigoFirebase: String
)

// Clase simple para guardar cada punto del historial por separado
data class RegistroSensor(
    val hora: String,
    val temperatura: Float,
    val humedad: Float
)

// --- FUNCIONES AUXILIARES DE SEGURIDAD Y NOTIFICACIONES ---

fun esClaveSegura(clave: String): Boolean {
    val largoOk = clave.length >= 8
    val tieneMayus = clave.any { it.isUpperCase() }
    val tieneNum = clave.any { it.isDigit() }
    val tieneSimbolo = clave.any { !it.isLetterOrDigit() }
    return largoOk && tieneMayus && tieneNum && tieneSimbolo
}

fun cifrarSHA256(texto: String): String {
    val bytes = MessageDigest.getInstance("SHA-256").digest(texto.toByteArray(Charsets.UTF_8))
    return bytes.joinToString("") { "%02x".format(it) }
}

fun cifrarAES(texto: String): String {
    return try {
        val llave = "CLAVE_SECRETA_16".toByteArray(Charsets.UTF_8)
        val cipher = Cipher.getInstance("AES/ECB/PKCS5Padding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(llave, "AES"))
        Base64.encodeToString(cipher.doFinal(texto.toByteArray(Charsets.UTF_8)), Base64.NO_WRAP)
    } catch (e: Exception) {
        "ERROR_AES"
    }
}

fun horaActual(): String {
    return SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())
}

fun crearCanalNotificaciones(context: Context) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        val canal = NotificationChannel(
            "canal_invernadero",
            "Alertas Invernadero",
            NotificationManager.IMPORTANCE_HIGH
        )
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.createNotificationChannel(canal)
    }
}

@SuppressLint("MissingPermission")
fun lanzarNotificacion(context: Context, titulo: String, mensaje: String) {
    try {
        val builder = NotificationCompat.Builder(context, "canal_invernadero")
            .setSmallIcon(android.R.drawable.ic_dialog_alert)
            .setContentTitle(titulo)
            .setContentText(mensaje)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
        NotificationManagerCompat.from(context).notify((100..999).random(), builder.build())
    } catch (e: Exception) {
        // Ignorar si no se ha aceptado el permiso
    }
}

// --- ACTIVIDAD PRINCIPAL ---

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        try {
            FirebaseDatabase.getInstance().setPersistenceEnabled(true)
        } catch (e: Exception) {
        }

        crearCanalNotificaciones(this)

        setContent {
            InvernaderoIoTTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    AppInvernaderoCompleta()
                }
            }
        }
    }
}

@Composable
fun AppInvernaderoCompleta() {
    val context = LocalContext.current

    val auth = remember { FirebaseAuth.getInstance() }
    val dbRef = remember { FirebaseDatabase.getInstance().getReference("invernadero") }

    var pantallaActual by remember { mutableStateOf("login") }
    var usuarioActual by remember { mutableStateOf<Usuario?>(null) }

    val listaUsuarios = remember {
        mutableStateListOf(
            Usuario("admin@inacap.cl", cifrarSHA256("Admin123!"), "ADMIN", true, "111111"),
            Usuario("operador@inacap.cl", cifrarSHA256("User123!"), "USUARIO", true, "222222")
        )
    }

    // Variables de sensores y modo de simulación (Automático vs Manual)
    var temperatura by remember { mutableFloatStateOf(25.5f) }
    var humedad by remember { mutableFloatStateOf(58.0f) }
    var sensoresAutomaticos by remember { mutableStateOf(true) }

    // Variables de control a distancia (Automático vs Manual) y actuadores
    var controlAutomatico by remember { mutableStateOf(true) }
    var ventiladorActivo by remember { mutableStateOf(false) }
    var bombaActiva by remember { mutableStateOf(false) }
    var alarmaActiva by remember { mutableStateOf(false) }
    var alarmaMuteadaManual by remember { mutableStateOf(false) }

    // Historial unificado para mostrar gráficos separados de Temperatura y Humedad
    val listaHistorial = remember {
        mutableStateListOf(
            RegistroSensor(horaActual(), 24.5f, 55.0f),
            RegistroSensor(horaActual(), 25.0f, 56.0f),
            RegistroSensor(horaActual(), 25.5f, 58.0f)
        )
    }

    // Variables de seguridad y cola Fail-Safe (solo visibles para Admin)
    var hayInternet by remember { mutableStateOf(true) }
    val colaFailSafe = remember { mutableStateListOf<String>() }
    val registroSeguridad = remember {
        mutableStateListOf("[${horaActual()}] Firebase activo. Cifrado SHA-256 y AES-128 operativos.")
    }

    val permisoNotif = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) {}

    fun actualizarSensoresEnFirebase(nuevaTemp: Float, nuevaHum: Float) {
        val tempLimpia = String.format(Locale.US, "%.1f", nuevaTemp).toDouble()
        val humLimpia = nuevaHum.toInt()

        temperatura = tempLimpia.toFloat()
        humedad = humLimpia.toFloat()

        if (listaHistorial.size >= 8) {
            listaHistorial.removeAt(0)
        }
        listaHistorial.add(RegistroSensor(horaActual(), temperatura, humedad))

        val datosSensor = mapOf(
            "temperatura" to tempLimpia,
            "humedad" to humLimpia,
            "ultima_actualizacion" to horaActual()
        )
        dbRef.child("sensores").setValue(datosSensor)

        if (controlAutomatico) {
            alarmaActiva = false
            alarmaMuteadaManual = false

            // Regulación automática de temperatura con el ventilador
            if (temperatura >= 32f && !ventiladorActivo) {
                ventiladorActivo = true
                dbRef.child("actuadores").child("ventilador_encendido").setValue(true)
                dbRef.child("actuadores").child("comando_ventilador").setValue("V")
                registroSeguridad.add(0, "[${horaActual()}] AUTO: Ventilador ENCENDIDO por alta temp ($tempLimpia°C)")
            } else if (temperatura <= 26f && ventiladorActivo) {
                ventiladorActivo = false
                dbRef.child("actuadores").child("ventilador_encendido").setValue(false)
                dbRef.child("actuadores").child("comando_ventilador").setValue("A")
            }

            // Regulación automática de humedad con la bomba de agua
            if (humedad <= 45f && !bombaActiva) {
                bombaActiva = true
                dbRef.child("actuadores").child("bomba_encendida").setValue(true)
                dbRef.child("actuadores").child("comando_bomba").setValue("B")
                registroSeguridad.add(0, "[${horaActual()}] AUTO: Bomba de agua ENCENDIDA por baja humedad ($humLimpia%)")
            } else if (humedad >= 65f && bombaActiva) {
                bombaActiva = false
                dbRef.child("actuadores").child("bomba_encendida").setValue(false)
                dbRef.child("actuadores").child("comando_bomba").setValue("P")
            }
        } else {
            // En MODO MANUAL: si hay peligro térmico (>=32°C) o sequía (<=35%), suena la alarma para obligar a entrar a la app
            val peligroCritico = temperatura >= 32f || humedad <= 35f
            if (peligroCritico && !alarmaMuteadaManual) {
                alarmaActiva = true
                dbRef.child("actuadores").child("alarma_activa").setValue(true)
                val motivo = if (temperatura >= 32f) "Temp crítica: $tempLimpia°C" else "Humedad crítica: $humLimpia%"
                val cifrado = cifrarAES("ALARMA:$motivo").take(10)

                if (hayInternet) {
                    val logMsg = "[${horaActual()}] ALARMA MANUAL: $motivo (AES:$cifrado)"
                    registroSeguridad.add(0, logMsg)
                    dbRef.child("auditoria").push().setValue(logMsg)
                    lanzarNotificacion(
                        context,
                        "¡ALARMA INVERNADERO (Modo Manual)!",
                        "$motivo. Entra a la app para activar la ventilación o la bomba."
                    )
                } else {
                    if (colaFailSafe.size < 8) {
                        colaFailSafe.add("Alarma Manual: $motivo [AES:$cifrado]")
                        registroSeguridad.add(0, "[${horaActual()}] FAIL-SAFE: Alarma retenida sin conexión.")
                    }
                }
            } else if (!peligroCritico) {
                alarmaActiva = false
                alarmaMuteadaManual = false
                dbRef.child("actuadores").child("alarma_activa").setValue(false)
            }
        }
    }

    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            permisoNotif.launch(Manifest.permission.POST_NOTIFICATIONS)
        }

        listaUsuarios.forEach { u ->
            val idLimpio = u.correo.replace(".", "_")
            dbRef.child("usuarios").child(idLimpio).setValue(u)
        }

        dbRef.child("sensores").addValueEventListener(object : ValueEventListener {
            override fun onDataChange(snapshot: DataSnapshot) {
                val tempNube = snapshot.child("temperatura").getValue(Float::class.java)
                val humNube = snapshot.child("humedad").getValue(Float::class.java)
                val modoSensorNube = snapshot.child("sensores_automaticos").getValue(Boolean::class.java)
                if (tempNube != null) temperatura = tempNube
                if (humNube != null) humedad = humNube
                if (modoSensorNube != null) sensoresAutomaticos = modoSensorNube
            }

            override fun onCancelled(error: DatabaseError) {}
        })

        // Escucha en vivo los botones desde Firebase para sincronizar 2 dispositivos Android
        dbRef.child("actuadores").addValueEventListener(object : ValueEventListener {
            override fun onDataChange(snapshot: DataSnapshot) {
                val ventNube = snapshot.child("ventilador_encendido").getValue(Boolean::class.java)
                val bombaNube = snapshot.child("bomba_encendida").getValue(Boolean::class.java)
                val modoAutoNube = snapshot.child("modo_automatico").getValue(Boolean::class.java)
                val alarmaNube = snapshot.child("alarma_activa").getValue(Boolean::class.java)

                if (ventNube != null) ventiladorActivo = ventNube
                if (bombaNube != null) bombaActiva = bombaNube
                if (modoAutoNube != null) controlAutomatico = modoAutoNube
                if (alarmaNube != null) alarmaActiva = alarmaNube
            }

            override fun onCancelled(error: DatabaseError) {}
        })
    }

    // Ciclo que actualiza sensores cada 4 segundos cuando la simulación automática está activa
    LaunchedEffect(sensoresAutomaticos, ventiladorActivo, bombaActiva, controlAutomatico, hayInternet) {
        while (true) {
            delay(4000)
            if (sensoresAutomaticos) {
                var nuevaT = temperatura
                var nuevaH = humedad

                // El ventilador baja la temperatura; si está apagado, varía sola
                if (ventiladorActivo) {
                    nuevaT -= 1.3f
                } else {
                    nuevaT += (Math.random() * 3.5 - 1.4).toFloat()
                }

                // La bomba de agua sube la humedad; si está apagada, varía sola
                if (bombaActiva) {
                    nuevaH += 4.0f
                } else {
                    nuevaH += (Math.random() * 5.0 - 2.8).toFloat()
                }

                if (nuevaT > 38f) nuevaT = 36.5f
                if (nuevaT < 18f) nuevaT = 20.0f
                if (nuevaH > 95f) nuevaH = 90f
                if (nuevaH < 25f) nuevaH = 28f

                actualizarSensoresEnFirebase(nuevaT, nuevaH)
            } else {
                // En modo de sensores manuales igual mantenemos vivo el historial en tiempo real
                actualizarSensoresEnFirebase(temperatura, humedad)
            }
        }
    }

    if (pantallaActual == "login") {
        PantallaLogin(
            auth = auth,
            dbRef = dbRef,
            listaUsuarios = listaUsuarios,
            registroSeguridad = registroSeguridad,
            alIniciarSesion = { usuarioLogueado ->
                usuarioActual = usuarioLogueado
                pantallaActual = "panel"
            }
        )
    } else if (pantallaActual == "panel" && usuarioActual != null) {
        PantallaPanel(
            usuario = usuarioActual!!,
            temperatura = temperatura,
            humedad = humedad,
            sensoresAutomaticos = sensoresAutomaticos,
            controlAutomatico = controlAutomatico,
            ventiladorActivo = ventiladorActivo,
            bombaActiva = bombaActiva,
            alarmaActiva = alarmaActiva,
            hayInternet = hayInternet,
            colaFailSafe = colaFailSafe,
            registroSeguridad = registroSeguridad,
            alCambiarModoSensores = {
                sensoresAutomaticos = it
                dbRef.child("sensores").child("sensores_automaticos").setValue(it)
            },
            alAjustarSensoresManual = { tManual, hManual ->
                actualizarSensoresEnFirebase(tManual, hManual)
            },
            alCambiarModoControl = { nuevoModoAuto ->
                controlAutomatico = nuevoModoAuto
                dbRef.child("actuadores").child("modo_automatico").setValue(nuevoModoAuto)
                if (nuevoModoAuto) {
                    alarmaActiva = false
                    alarmaMuteadaManual = false
                }
                actualizarSensoresEnFirebase(temperatura, humedad)
            },
            alCambiarVentilador = {
                ventiladorActivo = !ventiladorActivo
                val cmd = if (ventiladorActivo) "V" else "A"
                val cifrado = cifrarAES("CMD:$cmd").take(10)
                dbRef.child("actuadores").child("comando_ventilador").setValue(cmd)
                dbRef.child("actuadores").child("ventilador_encendido").setValue(ventiladorActivo)

                if (hayInternet) {
                    val logMsg = "[${horaActual()}] Control Ventilador Cmd '$cmd' por ${usuarioActual!!.correo} [AES:$cifrado]"
                    registroSeguridad.add(0, logMsg)
                    dbRef.child("auditoria").push().setValue(logMsg)
                } else {
                    colaFailSafe.add("Cmd '$cmd' ventilador [AES:$cifrado]")
                }
            },
            alCambiarBomba = {
                bombaActiva = !bombaActiva
                val cmd = if (bombaActiva) "B" else "P"
                val cifrado = cifrarAES("CMD:$cmd").take(10)
                dbRef.child("actuadores").child("comando_bomba").setValue(cmd)
                dbRef.child("actuadores").child("bomba_encendida").setValue(bombaActiva)

                if (hayInternet) {
                    val logMsg = "[${horaActual()}] Control Bomba Cmd '$cmd' por ${usuarioActual!!.correo} [AES:$cifrado]"
                    registroSeguridad.add(0, logMsg)
                    dbRef.child("auditoria").push().setValue(logMsg)
                } else {
                    colaFailSafe.add("Cmd '$cmd' bomba [AES:$cifrado]")
                }
            },
            alSilenciarAlarma = {
                alarmaActiva = false
                alarmaMuteadaManual = true
                dbRef.child("actuadores").child("alarma_activa").setValue(false)
                val logMsg = "[${horaActual()}] Alarma silenciada manualmente por ${usuarioActual!!.correo}"
                registroSeguridad.add(0, logMsg)
                dbRef.child("auditoria").push().setValue(logMsg)
            },
            alCambiarInternetAdmin = { estadoNuevo ->
                hayInternet = estadoNuevo
                if (estadoNuevo) {
                    FirebaseDatabase.getInstance().goOnline()
                    if (colaFailSafe.isNotEmpty()) {
                        val cantidad = colaFailSafe.size
                        val logMsg = "[${horaActual()}] RECONEXIÓN: $cantidad eventos Fail-Safe sincronizados."
                        registroSeguridad.add(0, logMsg)
                        dbRef.child("auditoria").push().setValue(logMsg)
                        lanzarNotificacion(
                            context,
                            "Fail-Safe Sincronizado",
                            "Se enviaron $cantidad eventos retenidos a Firebase."
                        )
                        colaFailSafe.clear()
                    }
                } else {
                    FirebaseDatabase.getInstance().goOffline()
                    registroSeguridad.add(0, "[${horaActual()}] PRUEBA ADMIN: Modo sin red (Fail-Safe) activado.")
                }
            },
            alIrHistorial = { pantallaActual = "historial" },
            alCerrarSesion = {
                auth.signOut()
                usuarioActual = null
                pantallaActual = "login"
            }
        )
    } else if (pantallaActual == "historial") {
        PantallaHistorial(
            listaHistorial = listaHistorial,
            alVolver = { pantallaActual = "panel" }
        )
    }
}

@Composable
fun PantallaLogin(
    auth: FirebaseAuth,
    dbRef: com.google.firebase.database.DatabaseReference,
    listaUsuarios: MutableList<Usuario>,
    registroSeguridad: MutableList<String>,
    alIniciarSesion: (Usuario) -> Unit
) {
    var modo by remember { mutableStateOf("login") }
    var userTexto by remember { mutableStateOf("admin@inacap.cl") }
    var passTexto by remember { mutableStateOf("") }
    var verClave by remember { mutableStateOf(false) }
    var rolNuevo by remember { mutableStateOf("USUARIO") }

    var codigoIngresado by remember { mutableStateOf("") }
    var codigoMostrado by remember { mutableStateOf("") }

    var mensaje by remember { mutableStateOf("") }
    var esError by remember { mutableStateOf(false) }

    var intentosFallidos by remember { mutableIntStateOf(0) }
    var segundosBloqueo by remember { mutableIntStateOf(0) }

    LaunchedEffect(segundosBloqueo) {
        if (segundosBloqueo > 0) {
            delay(1000)
            segundosBloqueo--
            if (segundosBloqueo == 0) {
                intentosFallidos = 0
                mensaje = "Bloqueo temporal terminado. Puedes reintentar."
                esError = false
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp)
            .verticalScroll(rememberScrollState()),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Icon(
            imageVector = Icons.Default.Lock,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(52.dp)
        )
        Text(
            text = "Invernadero IoT",
            fontSize = 26.sp,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.primary
        )
        Text(
            text = "Control a distancia",
            fontSize = 13.sp,
            color = Color.Gray,
            modifier = Modifier.padding(bottom = 16.dp)
        )

        if (modo != "verificar") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Button(
                    onClick = { modo = "login"; mensaje = "" },
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (modo == "login") MaterialTheme.colorScheme.primary else Color.Gray
                    )
                ) { Text("Ingresar", fontSize = 11.sp) }

                Button(
                    onClick = { modo = "registro"; mensaje = "" },
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (modo == "registro") MaterialTheme.colorScheme.primary else Color.Gray
                    )
                ) { Text("Crear", fontSize = 11.sp) }

                Button(
                    onClick = { modo = "recuperar"; mensaje = "" },
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (modo == "recuperar") MaterialTheme.colorScheme.primary else Color.Gray
                    )
                ) { Text("Recuperar", fontSize = 11.sp) }
            }
            Spacer(modifier = Modifier.height(16.dp))
        }

        if (segundosBloqueo > 0) {
            Card(
                colors = CardDefaults.cardColors(containerColor = Color(0xFFFFEBEE)),
                modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp)
            ) {
                Text(
                    text = "ACCESO BLOQUEADO (3 intentos fallidos).\nEspera ${segundosBloqueo}s para volver a intentar.",
                    color = Color.Red,
                    fontWeight = FontWeight.Bold,
                    fontSize = 13.sp,
                    modifier = Modifier.padding(12.dp)
                )
            }
        }

        OutlinedTextField(
            value = userTexto,
            onValueChange = { userTexto = it; mensaje = "" },
            label = { Text("USER (Correo del usuario)") },
            leadingIcon = { Icon(Icons.Default.Person, contentDescription = null) },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            enabled = segundosBloqueo == 0 && modo != "verificar"
        )

        Spacer(modifier = Modifier.height(12.dp))

        if (modo != "verificar") {
            OutlinedTextField(
                value = passTexto,
                onValueChange = { passTexto = it; mensaje = "" },
                label = { Text(if (modo == "recuperar") "Nueva Contraseña Segura" else "Contraseña") },
                leadingIcon = { Icon(Icons.Default.Lock, contentDescription = null) },
                trailingIcon = {
                    TextButton(onClick = { verClave = !verClave }) {
                        Text(if (verClave) "Ocultar" else "Ver", fontSize = 11.sp)
                    }
                },
                visualTransformation = if (verClave) VisualTransformation.None else PasswordVisualTransformation(),
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                enabled = segundosBloqueo == 0
            )
            Text(
                text = "Mínimo 8 caracteres, 1 mayúscula, 1 número y 1 símbolo.",
                fontSize = 11.sp,
                color = Color.Gray,
                modifier = Modifier.padding(top = 4.dp)
            )
        }

        if (modo == "registro") {
            Spacer(modifier = Modifier.height(10.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Rol: ", fontWeight = FontWeight.Bold, fontSize = 13.sp)
                RadioButton(selected = rolNuevo == "USUARIO", onClick = { rolNuevo = "USUARIO" })
                Text("Usuario", fontSize = 13.sp)
                Spacer(modifier = Modifier.width(8.dp))
                RadioButton(selected = rolNuevo == "ADMIN", onClick = { rolNuevo = "ADMIN" })
                Text("Administrador", fontSize = 13.sp)
            }
        }

        if (modo == "verificar") {
            Spacer(modifier = Modifier.height(12.dp))
            Card(
                colors = CardDefaults.cardColors(containerColor = Color(0xFFE3F2FD)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(12.dp)) {
                    Text("Verificación de Identidad", fontWeight = FontWeight.Bold)
                    Text("Código de verificación: $codigoMostrado", color = Color(0xFF1565C0))
                }
            }
            Spacer(modifier = Modifier.height(10.dp))
            OutlinedTextField(
                value = codigoIngresado,
                onValueChange = { codigoIngresado = it },
                label = { Text("Ingresa el código de 6 dígitos") },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true
            )
        }

        if (mensaje.isNotEmpty()) {
            Spacer(modifier = Modifier.height(10.dp))
            Text(
                text = mensaje,
                color = if (esError) Color.Red else Color(0xFF2E7D32),
                fontWeight = FontWeight.Bold,
                fontSize = 13.sp
            )
        }

        Spacer(modifier = Modifier.height(16.dp))

        Button(
            onClick = {
                val correoLimpio = userTexto.trim().lowercase()
                val usuarioEncontrado = listaUsuarios.find { it.correo == correoLimpio }

                if (modo == "login") {
                    if (usuarioEncontrado == null) {
                        esError = true
                        mensaje = "Error: El usuario '$correoLimpio' no está registrado en el sistema."
                    } else if (usuarioEncontrado.claveHash != cifrarSHA256(passTexto)) {
                        intentosFallidos++
                        esError = true
                        if (intentosFallidos >= 3) {
                            segundosBloqueo = 30
                            mensaje = "Demasiados intentos fallidos. Acceso bloqueado por 30 segundos."
                            val logBloqueo = "[${horaActual()}] Bloqueo por fuerza bruta en cuenta $correoLimpio"
                            registroSeguridad.add(0, logBloqueo)
                            dbRef.child("auditoria").push().setValue(logBloqueo)
                        } else {
                            mensaje = "Contraseña incorrecta. Intento $intentosFallidos de 3."
                        }
                    } else if (!usuarioEncontrado.verificado) {
                        codigoMostrado = usuarioEncontrado.codigoFirebase
                        modo = "verificar"
                        esError = false
                        mensaje = "Debes verificar tu identidad antes de iniciar sesión."
                    } else {
                        intentosFallidos = 0
                        auth.signInWithEmailAndPassword(correoLimpio, passTexto)
                            .addOnFailureListener {
                                auth.createUserWithEmailAndPassword(correoLimpio, passTexto)
                            }
                        val logAcceso = "[${horaActual()}] Acceso Firebase Auth: $correoLimpio (${usuarioEncontrado.rol})"
                        registroSeguridad.add(0, logAcceso)
                        dbRef.child("auditoria").push().setValue(logAcceso)
                        alIniciarSesion(usuarioEncontrado)
                    }
                } else if (modo == "registro") {
                    if (!correoLimpio.contains("@")) {
                        esError = true
                        mensaje = "Ingresa un correo válido."
                    } else if (usuarioEncontrado != null) {
                        esError = true
                        mensaje = "Usuario ya registrado en el sistema."
                    } else if (!esClaveSegura(passTexto)) {
                        esError = true
                        mensaje = "La contraseña debe tener 8+ caracteres, mayúscula, número y símbolo."
                    } else {
                        val nuevoCodigo = (100000..999999).random().toString()
                        val nuevoUsuario = Usuario(correoLimpio, cifrarSHA256(passTexto), rolNuevo, false, nuevoCodigo)
                        listaUsuarios.add(nuevoUsuario)

                        auth.createUserWithEmailAndPassword(correoLimpio, passTexto)
                            .addOnSuccessListener {
                                auth.currentUser?.sendEmailVerification()
                            }
                        dbRef.child("usuarios").child(correoLimpio.replace(".", "_")).setValue(nuevoUsuario)

                        codigoMostrado = nuevoCodigo
                        modo = "verificar"
                        esError = false
                        mensaje = "Cuenta registrada. Ingresa el código de verificación."
                    }
                } else if (modo == "recuperar") {
                    if (usuarioEncontrado == null) {
                        esError = true
                        mensaje = "No existe el usuario '$correoLimpio' en el sistema."
                    } else if (!esClaveSegura(passTexto)) {
                        esError = true
                        mensaje = "La nueva contraseña no cumple los requisitos de seguridad."
                    } else {
                        usuarioEncontrado.claveHash = cifrarSHA256(passTexto)
                        dbRef.child("usuarios").child(correoLimpio.replace(".", "_")).setValue(usuarioEncontrado)
                        auth.sendPasswordResetEmail(correoLimpio)
                        esError = false
                        mensaje = "Contraseña actualizada. Ya puedes ingresar."
                        modo = "login"
                    }
                } else if (modo == "verificar") {
                    if (usuarioEncontrado != null && usuarioEncontrado.codigoFirebase == codigoIngresado.trim()) {
                        usuarioEncontrado.verificado = true
                        dbRef.child("usuarios").child(correoLimpio.replace(".", "_")).setValue(usuarioEncontrado)
                        esError = false
                        mensaje = "Identidad verificada! Ya puedes iniciar sesión."
                        modo = "login"
                    } else {
                        esError = true
                        mensaje = "Código de verificación incorrecto."
                    }
                }
            },
            modifier = Modifier.fillMaxWidth().height(50.dp),
            enabled = segundosBloqueo == 0
        ) {
            Text(
                when (modo) {
                    "login" -> "Iniciar sesión"
                    "registro" -> "Registrarse"
                    "recuperar" -> "Actualizar Contraseña"
                    else -> "Confirmar Código"
                },
                fontWeight = FontWeight.Bold
            )
        }

        Spacer(modifier = Modifier.height(20.dp))

        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = Color(0xFFEEEEEE))
        ) {
            Column(modifier = Modifier.padding(12.dp)) {
                Text("Cuentas de prueba:", fontWeight = FontWeight.Bold, fontSize = 12.sp)
                Text("Admin: admin@inacap.cl | Clave: Admin123!", fontSize = 11.sp)
                Text("Usuario: operador@inacap.cl | Clave: User123!", fontSize = 11.sp)
                Row(
                    modifier = Modifier.padding(top = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = { userTexto = "admin@inacap.cl"; passTexto = "Admin123!"; modo = "login"; mensaje = "" },
                        modifier = Modifier.weight(1f)
                    ) { Text("Cargar Admin", fontSize = 11.sp) }

                    OutlinedButton(
                        onClick = { userTexto = "operador@inacap.cl"; passTexto = "User123!"; modo = "login"; mensaje = "" },
                        modifier = Modifier.weight(1f)
                    ) { Text("Cargar Usuario", fontSize = 11.sp) }
                }
            }
        }
    }
}

@Composable
fun PantallaPanel(
    usuario: Usuario,
    temperatura: Float,
    humedad: Float,
    sensoresAutomaticos: Boolean,
    controlAutomatico: Boolean,
    ventiladorActivo: Boolean,
    bombaActiva: Boolean,
    alarmaActiva: Boolean,
    hayInternet: Boolean,
    colaFailSafe: List<String>,
    registroSeguridad: List<String>,
    alCambiarModoSensores: (Boolean) -> Unit,
    alAjustarSensoresManual: (Float, Float) -> Unit,
    alCambiarModoControl: (Boolean) -> Unit,
    alCambiarVentilador: () -> Unit,
    alCambiarBomba: () -> Unit,
    alSilenciarAlarma: () -> Unit,
    alCambiarInternetAdmin: (Boolean) -> Unit,
    alIrHistorial: () -> Unit,
    alCerrarSesion: () -> Unit
) {
    val esAdmin = usuario.rol == "ADMIN"

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp)
            .verticalScroll(rememberScrollState()),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column {
                Text("Monitoreo de Invernadero", fontSize = 22.sp, fontWeight = FontWeight.Bold)
                Text("Sesión: ${usuario.correo} (${usuario.rol})", fontSize = 12.sp, color = Color.Gray)
            }
            TextButton(onClick = alCerrarSesion) {
                Text("Salir", color = Color.Red, fontWeight = FontWeight.Bold)
            }
        }

        Spacer(modifier = Modifier.height(12.dp))

        // Banner de Alarma (Solo aparece si está en modo manual y hay valores críticos)
        if (alarmaActiva && !controlAutomatico) {
            Card(
                modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp),
                colors = CardDefaults.cardColors(containerColor = Color(0xFFFFEBEE))
            ) {
                Column(modifier = Modifier.padding(14.dp)) {
                    Text(
                        text = "¡ALARMA ACTIVA! (Control en Modo Manual)",
                        color = Color.Red,
                        fontWeight = FontWeight.Bold,
                        fontSize = 15.sp
                    )
                    Text(
                        text = "Valores criticos. Activa la ventilación, la bomba de agua o pasa a Modo Automático.",
                        fontSize = 12.sp,
                        color = Color(0xFFB71C1C)
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Button(
                        onClick = alSilenciarAlarma,
                        colors = ButtonDefaults.buttonColors(containerColor = Color.Red),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Silenciar Alarma Manualmente")
                    }
                }
            }
        }

        // Tarjeta de Telemetría + Opción de ingreso Manual o Automático de sensores
        Card(
            modifier = Modifier.fillMaxWidth(),
            elevation = CardDefaults.cardElevation(defaultElevation = 4.dp)
        ) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(18.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text("Estado Actual del Invernadero", fontWeight = FontWeight.Bold, fontSize = 16.sp)
                Spacer(modifier = Modifier.height(14.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceEvenly
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            text = String.format(Locale.US, "%.1f°C", temperatura),
                            fontSize = 34.sp,
                            fontWeight = FontWeight.Bold,
                            color = if (temperatura >= 32f) Color.Red else Color(0xFF1E88E5)
                        )
                        Text("Temperatura", color = Color.Gray, fontSize = 13.sp)
                    }
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            text = String.format(Locale.US, "%.0f%%", humedad),
                            fontSize = 34.sp,
                            fontWeight = FontWeight.Bold,
                            color = if (humedad <= 35f) Color(0xFFE65100) else Color(0xFF43A047)
                        )
                        Text("Humedad", color = Color.Gray, fontSize = 13.sp)
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))
                HorizontalDivider()
                Spacer(modifier = Modifier.height(10.dp))

                // Selector para cambiar entre Lectura Automática o Manual de sensores
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = if (sensoresAutomaticos) "Sensores: Simulación Automática" else "Sensores: Ingreso Manual",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Switch(
                        checked = sensoresAutomaticos,
                        onCheckedChange = alCambiarModoSensores
                    )
                }

                // Controles para modificar manualmente Temperatura y Humedad cuando está en Manual
                if (!sensoresAutomaticos) {
                    Spacer(modifier = Modifier.height(8.dp))
                    Text(
                        text = "Ajusta manualmente los valores a modo de prueba:",
                        fontSize = 12.sp,
                        color = Color.Gray
                    )
                    Spacer(modifier = Modifier.height(8.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Temperatura:", fontSize = 13.sp, fontWeight = FontWeight.Medium)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onClick = { alAjustarSensoresManual(temperatura - 2.0f, humedad) }) {
                                Text("-2°C")
                            }
                            OutlinedButton(onClick = { alAjustarSensoresManual(temperatura + 2.0f, humedad) }) {
                                Text("+2°C")
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(6.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Humedad:", fontSize = 13.sp, fontWeight = FontWeight.Medium)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onClick = { alAjustarSensoresManual(temperatura, (humedad - 5f).coerceAtLeast(10f)) }) {
                                Text("-5%")
                            }
                            OutlinedButton(onClick = { alAjustarSensoresManual(temperatura, (humedad + 5f).coerceAtMost(100f)) }) {
                                Text("+5%")
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(12.dp))
                OutlinedButton(onClick = alIrHistorial, modifier = Modifier.fillMaxWidth()) {
                    Text("Ver graficos en tiempo real")
                }
            }
        }

        Spacer(modifier = Modifier.height(16.dp))

        // Sección de Control a Larga Distancia (Habilitada tanto para USUARIO como para ADMIN)
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp)) {
                Text("Control a distancia", fontWeight = FontWeight.Bold, fontSize = 17.sp)
                Spacer(modifier = Modifier.height(8.dp))

                // Botón selector de Modo Automático vs Modo Manual
                Button(
                    onClick = { alCambiarModoControl(!controlAutomatico) },
                    modifier = Modifier.fillMaxWidth().height(48.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (controlAutomatico) Color(0xFF1565C0) else Color(0xFFE65100)
                    )
                ) {
                    Text(
                        text = if (controlAutomatico) "Modo de Operación: AUTOMÁTICO (Activo)" else "Modo de Operación: MANUAL (Activo)",
                        fontWeight = FontWeight.Bold
                    )
                }

                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = if (controlAutomatico) {
                        "El sistema activa solo la ventilación (>=32°C) y la bomba de agua (<=45%). La alarma permanece desactivada."
                    } else {
                        "Control manual habilitado. Si la temperatura o humedad llegan a niveles críticos, sonará la alarma."
                    },
                    fontSize = 12.sp,
                    color = Color.DarkGray
                )

                Spacer(modifier = Modifier.height(12.dp))

                // Botón de Ventilación
                Button(
                    onClick = alCambiarVentilador,
                    enabled = !controlAutomatico,
                    modifier = Modifier.fillMaxWidth().height(50.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (ventiladorActivo) Color(0xFF4CAF50) else Color.DarkGray
                    )
                ) {
                    Text(
                        if (ventiladorActivo) "Ventilación: ENCENDIDA" else "Ventilación: APAGADA",
                        fontWeight = FontWeight.Bold
                    )
                }

                Spacer(modifier = Modifier.height(10.dp))

                // Botón de Bomba de Agua (Para resolver problemas de humedad)
                Button(
                    onClick = alCambiarBomba,
                    enabled = !controlAutomatico,
                    modifier = Modifier.fillMaxWidth().height(50.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (bombaActiva) Color(0xFF0288D1) else Color.DarkGray
                    )
                ) {
                    Text(
                        if (bombaActiva) "Bomba de Agua: ENCENDIDA" else "Bomba de Agua: APAGADA",
                        fontWeight = FontWeight.Bold
                    )
                }

                Spacer(modifier = Modifier.height(10.dp))

                // Estado de la Alarma
                Surface(
                    color = if (alarmaActiva && !controlAutomatico) Color(0xFFFFCDD2) else Color(0xFFEEEEEE),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = when {
                            controlAutomatico -> "Estado de Alarma: Desactivada (Modo Automático)"
                            alarmaActiva -> "Estado de Alarma: ¡SONANDO!"
                            else -> "Estado de Alarma: En modo manual"
                        },
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = if (alarmaActiva && !controlAutomatico) Color.Red else Color.DarkGray,
                        modifier = Modifier.padding(10.dp)
                    )
                }
            }
        }

        // Sección de Auditoría EXCLUSIVA para cuenta ADMIN (oculta para Usuario Final)
        if (esAdmin) {
            Spacer(modifier = Modifier.height(16.dp))

            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = Color(0xFF263238))
            ) {
                Column(modifier = Modifier.padding(14.dp)) {
                    Text(
                        text = "Registro privado",
                        color = Color(0xFF80CBC4),
                        fontWeight = FontWeight.Bold,
                        fontSize = 13.sp
                    )
                    Spacer(modifier = Modifier.height(6.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = if (hayInternet) "Conexión Cloud: Activa" else "Modo Prueba (Sin Red)",
                            color = Color.White,
                            fontSize = 12.sp
                        )
                        Switch(checked = hayInternet, onCheckedChange = alCambiarInternetAdmin)
                    }

                    if (colaFailSafe.isNotEmpty()) {
                        Text(
                            text = "Eventos en cola (${colaFailSafe.size}):",
                            color = Color(0xFFFFCC80),
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(top = 4.dp)
                        )
                        colaFailSafe.forEach { item ->
                            Text("• $item", color = Color.Yellow, fontSize = 11.sp)
                        }
                    }

                    Spacer(modifier = Modifier.height(6.dp))
                    registroSeguridad.take(6).forEach { log ->
                        Text(log, color = Color.White, fontSize = 11.sp)
                    }
                }
            }
        }
    }
}

@Composable
fun PantallaHistorial(
    listaHistorial: List<RegistroSensor>,
    alVolver: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp)
            .verticalScroll(rememberScrollState()),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Button(onClick = alVolver) { Text("Volver") }
            Spacer(modifier = Modifier.width(12.dp))
            Text("Historial en tiempo real", fontSize = 20.sp, fontWeight = FontWeight.Bold)
        }

        Spacer(modifier = Modifier.height(16.dp))

        // 1. GRÁFICO SEPARADO DE TEMPERATURA
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = Color.White),
            elevation = CardDefaults.cardElevation(defaultElevation = 4.dp)
        ) {
            Column(modifier = Modifier.padding(16.dp)) {
                Text(
                    text = "1. Historial de temperatura (°C)",
                    fontWeight = FontWeight.Bold,
                    fontSize = 16.sp,
                    color = Color(0xFF1E88E5)
                )
                Text(
                    text = "Verde: Normal (<32°C) | Rojo: Crítico (>=32°C)",
                    fontSize = 11.sp,
                    color = Color.Gray
                )
                Spacer(modifier = Modifier.height(12.dp))

                Box(modifier = Modifier.fillMaxWidth().height(170.dp).padding(horizontal = 12.dp, vertical = 16.dp)) {
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val minEscala = 10f
                        val maxEscala = 45f
                        val anchoPaso = if (listaHistorial.size > 1) size.width / (listaHistorial.size - 1) else 0f
                        val ruta = Path()

                        val paintTexto = Paint().apply {
                            color = android.graphics.Color.BLACK
                            textSize = 28f
                            textAlign = Paint.Align.CENTER
                            isFakeBoldText = true
                        }

                        listaHistorial.forEachIndexed { index, reg ->
                            val x = index * anchoPaso
                            val proporcion = ((reg.temperatura - minEscala) / (maxEscala - minEscala)).coerceIn(0f, 1f)
                            val y = size.height - (proporcion * size.height)

                            if (index == 0) ruta.moveTo(x, y) else ruta.lineTo(x, y)
                        }
                        drawPath(path = ruta, color = Color(0xFF1E88E5), style = Stroke(width = 5f))

                        listaHistorial.forEachIndexed { index, reg ->
                            val x = index * anchoPaso
                            val proporcion = ((reg.temperatura - minEscala) / (maxEscala - minEscala)).coerceIn(0f, 1f)
                            val y = size.height - (proporcion * size.height)

                            val colorPunto = if (reg.temperatura >= 32f) Color.Red else Color(0xFF4CAF50)
                            drawCircle(color = colorPunto, radius = 10f, center = Offset(x, y))

                            // Dibujar el valor exacto encima de cada punto para que se entienda claro
                            drawContext.canvas.nativeCanvas.drawText(
                                "${reg.temperatura}°",
                                x,
                                y - 16f,
                                paintTexto
                            )
                        }
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(16.dp))

        // 2. GRÁFICO SEPARADO DE HUMEDAD
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = Color.White),
            elevation = CardDefaults.cardElevation(defaultElevation = 4.dp)
        ) {
            Column(modifier = Modifier.padding(16.dp)) {
                Text(
                    text = "2. Historial de humedad (%)",
                    fontWeight = FontWeight.Bold,
                    fontSize = 16.sp,
                    color = Color(0xFF0288D1)
                )
                Text(
                    text = "Azul: Normal (>35%) | Naranja: Sequía (<=35%)",
                    fontSize = 11.sp,
                    color = Color.Gray
                )
                Spacer(modifier = Modifier.height(12.dp))

                Box(modifier = Modifier.fillMaxWidth().height(170.dp).padding(horizontal = 12.dp, vertical = 16.dp)) {
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        val anchoPaso = if (listaHistorial.size > 1) size.width / (listaHistorial.size - 1) else 0f
                        val rutaHum = Path()

                        val paintTexto = Paint().apply {
                            color = android.graphics.Color.BLACK
                            textSize = 28f
                            textAlign = Paint.Align.CENTER
                            isFakeBoldText = true
                        }

                        listaHistorial.forEachIndexed { index, reg ->
                            val x = index * anchoPaso
                            val proporcion = (reg.humedad / 100f).coerceIn(0f, 1f)
                            val y = size.height - (proporcion * size.height)

                            if (index == 0) rutaHum.moveTo(x, y) else rutaHum.lineTo(x, y)
                        }
                        drawPath(path = rutaHum, color = Color(0xFF0288D1), style = Stroke(width = 5f))

                        listaHistorial.forEachIndexed { index, reg ->
                            val x = index * anchoPaso
                            val proporcion = (reg.humedad / 100f).coerceIn(0f, 1f)
                            val y = size.height - (proporcion * size.height)

                            val colorPunto = if (reg.humedad <= 35f) Color(0xFFE65100) else Color(0xFF0288D1)
                            drawCircle(color = colorPunto, radius = 10f, center = Offset(x, y))

                            drawContext.canvas.nativeCanvas.drawText(
                                "${reg.humedad.toInt()}%",
                                x,
                                y - 16f,
                                paintTexto
                            )
                        }
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(16.dp))

        // 3. DETALLE DE LECTURAS POR SEPARADO EN TEXTO
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp)) {
                Text("Lecturas recientes", fontWeight = FontWeight.Bold, fontSize = 15.sp)
                Spacer(modifier = Modifier.height(8.dp))
                listaHistorial.reversed().forEach { reg ->
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text("Hora: ${reg.hora}", fontSize = 12.sp, color = Color.DarkGray)
                        Text(
                            text = "Temp: ${reg.temperatura}°C",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            color = if (reg.temperatura >= 32f) Color.Red else Color(0xFF1E88E5)
                        )
                        Text(
                            text = "Humedad: ${reg.humedad.toInt()}%",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            color = if (reg.humedad <= 35f) Color(0xFFE65100) else Color(0xFF2E7D32)
                        )
                    }
                    HorizontalDivider()
                }
            }
        }
    }
}