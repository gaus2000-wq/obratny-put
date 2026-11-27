package ru.pavel.obratnyput

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.*
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import kotlin.math.roundToInt

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            ObratnyPutScreen()
        }
    }
}

@Composable
fun ObratnyPutScreen() {
    val context = LocalContext.current
    // Постоянная память телефона (как куки в браузере — не сотрётся даже при перезагрузке)
    val prefs = remember { context.getSharedPreferences("backtrack_prefs", Context.MODE_PRIVATE) }

    // Переключатель темы: false = День (светлая), true = Ночь (тёмная)
    var isDarkTheme by remember { mutableStateOf(prefs.getBoolean("dark_theme", false)) }

    // Сохранённые координаты точки возврата
    var savedLat by remember { mutableStateOf(prefs.getString("lat", null)?.toDoubleOrNull()) }
    var savedLon by remember { mutableStateOf(prefs.getString("lon", null)?.toDoubleOrNull()) }
    val hasSavedPoint = savedLat != null && savedLon != null

    // Текущие координаты от спутников GPS
    var currentLocation by remember { mutableStateOf<Location?>(null) }
    var statusText by remember { mutableStateOf("Поиск спутников GPS...") }

    // Режим «В обратный путь» (включён или выключен)
    var isReturning by remember { mutableStateOf(false) }

    // Окна подтверждения записи новой точки
    var showConfirmDialog by remember { mutableStateOf(false) }

    // Угол поворота телефона в пространстве (азимут устройства)
    var phoneAzimuth by remember { mutableFloatStateOf(0f) }

    // Проверка и запрос разрешения на GPS у пользователя
    var hasLocationPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        )
    }
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { perms ->
        hasLocationPermission = perms[Manifest.permission.ACCESS_FINE_LOCATION] == true ||
                perms[Manifest.permission.ACCESS_COARSE_LOCATION] == true
    }

    LaunchedEffect(Unit) {
        if (!hasLocationPermission) {
            permissionLauncher.launch(
                arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
            )
        }
    }

    // Подключаем GPS-приёмник телефона
    DisposableEffect(hasLocationPermission) {
        val locationManager = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        val listener = object : LocationListener {
            override fun onLocationChanged(location: Location) {
                currentLocation = location
                statusText = "Спутники пойманы (точность ±${location.accuracy.roundToInt()} м)"
            }
            override fun onProviderDisabled(provider: String) {
                statusText = "Включите геолокацию (GPS) в шторке телефона!"
            }
            override fun onProviderEnabled(provider: String) {
                statusText = "Поиск спутников GPS..."
            }
        }
        if (hasLocationPermission) {
            try {
                if (locationManager.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
                    locationManager.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1500L, 1f, listener)
                }
                if (locationManager.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) {
                    locationManager.requestLocationUpdates(LocationManager.NETWORK_PROVIDER, 2000L, 2f, listener)
                }
            } catch (_: SecurityException) { }
        } else {
            statusText = "Нет разрешения на доступ к GPS"
        }
        onDispose { locationManager.removeUpdates(listener) }
    }

    // Подключаем датчики ориентации телефона (чтобы стрелка крутилась при повороте в руке)
    DisposableEffect(Unit) {
        val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
        val accelerometer = sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        val magnetometer = sensorManager.getDefaultSensor(Sensor.TYPE_MAGNETIC_FIELD)
        val gravity = FloatArray(3)
        val geomagnetic = FloatArray(3)
        val rotationMatrix = FloatArray(9)
        val orientation = FloatArray(3)

        val sensorListener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                if (event.sensor.type == Sensor.TYPE_ACCELEROMETER) {
                    for (i in 0..2) gravity[i] = 0.85f * gravity[i] + 0.15f * event.values[i]
                }
                if (event.sensor.type == Sensor.TYPE_MAGNETIC_FIELD) {
                    for (i in 0..2) geomagnetic[i] = 0.85f * geomagnetic[i] + 0.15f * event.values[i]
                }
                if (SensorManager.getRotationMatrix(rotationMatrix, null, gravity, geomagnetic)) {
                    SensorManager.getOrientation(rotationMatrix, orientation)
                    val degrees = Math.toDegrees(orientation[0].toDouble()).toFloat()
                    phoneAzimuth = (degrees + 360f) % 360f
                }
            }
            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
        }
        sensorManager.registerListener(sensorListener, accelerometer, SensorManager.SENSOR_DELAY_UI)
        sensorManager.registerListener(sensorListener, magnetometer, SensorManager.SENSOR_DELAY_UI)
        onDispose { sensorManager.unregisterListener(sensorListener) }
    }

    // Функция сохранения текущей точки с короткой вибрацией
    fun saveCurrentPoint() {
        val loc = currentLocation ?: return
        savedLat = loc.latitude
        savedLon = loc.longitude
        prefs.edit()
            .putString("lat", loc.latitude.toString())
            .putString("lon", loc.longitude.toString())
            .apply()
        isReturning = false

        // Короткая вибрация 200 миллисекунд строго при записи точки
        val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            (context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager).defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            context.getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            vibrator.vibrate(VibrationEffect.createOneShot(200, VibrationEffect.DEFAULT_AMPLITUDE))
        } else {
            @Suppress("DEPRECATION")
            vibrator.vibrate(200)
        }
    }

    // Расчёт расстояния и угла поворота стрелки на цель
    var distanceMeters by remember { mutableFloatStateOf(0f) }
    var arrowAngle by remember { mutableFloatStateOf(0f) }

    if (hasSavedPoint && currentLocation != null) {
        val targetLoc = Location("").apply {
            latitude = savedLat!!
            longitude = savedLon!!
        }
        distanceMeters = currentLocation!!.distanceTo(targetLoc)
        val bearingToTarget = (currentLocation!!.bearingTo(targetLoc) + 360f) % 360f
        arrowAngle = (bearingToTarget - phoneAzimuth + 360f) % 360f
    }

    // Цвета интерфейса для режимов «День» и «Ночь»
    val bgColor = if (isDarkTheme) Color(0xFF121212) else Color(0xFFF7F7F7)
    val textColor = if (isDarkTheme) Color(0xFFFFFFFF) else Color(0xFF111111)
    val arrowColor = if (isDarkTheme) Color(0xFFFFD600) else Color(0xFFD32F2F)

        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
            modifier = Modifier.weight(1f)
        ) {
            Text(
                text = statusText,
                fontSize = 16.sp,
                color = textColor.copy(alpha = 0.75f),
                textAlign = TextAlign.Center
            )
          }
       }



            Spacer(modifier = Modifier.height(24.dp))

            if (isReturning && hasSavedPoint && currentLocation != null) {
                Canvas(modifier = Modifier.size(220.dp)) {
                    rotate(degrees = arrowAngle) {
                        val path = Path().apply {
                            moveTo(size.width / 2f, 0f)
                            lineTo(size.width * 0.85f, size.height * 0.85f)
                            lineTo(size.width / 2f, size.height * 0.65f)
                            lineTo(size.width * 0.15f, size.height * 0.85f)
                            close()
                        }
                        drawPath(path = path, color = arrowColor)
                    }
                }

                Spacer(modifier = Modifier.height(24.dp))

                val distanceLabel = when {
                    distanceMeters < 10f -> "Вы на месте!"
                    distanceMeters < 1000f -> "${distanceMeters.roundToInt()} м"
                    else -> String.format("%.2f км", distanceMeters / 1000f)
                }
                Text(
                    text = distanceLabel,
                    fontSize = 48.sp,
                    fontWeight = FontWeight.ExtraBold,
                    color = textColor
                )
            } else {
                Text(
                    text = if (hasSavedPoint)
                        "Точка возврата сохранена.\nНажмите «В обратный путь»,\nкогда соберётесь домой."
                    else
                        "Встаньте в начальной точке\nи нажмите «Вернуться сюда».",
                    fontSize = 22.sp,
                    fontWeight = FontWeight.Medium,
                    color = textColor,
                    textAlign = TextAlign.Center,
                    lineHeight = 30.sp
                )
            }
        }

        Column(modifier = Modifier.fillMaxWidth()) {
            Button(
                onClick = {
                    if (currentLocation != null) {
                        showConfirmDialog = true
                    }
                },
                enabled = currentLocation != null,
                shape = RoundedCornerShape(16.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF1976D2)),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(76.dp)
            ) {
                Text(
                    text = "ВЕРНУТЬСЯ СЮДА",
                    fontSize = 22.sp,
                    fontWeight = FontWeight.Bold,
                    color = Color.White
                )
            }

            Spacer(modifier = Modifier.height(16.dp))

            Button(
                onClick = { isReturning = !isReturning },
                enabled = hasSavedPoint,
                shape = RoundedCornerShape(16.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (isReturning) Color(0xFFE65100) else Color(0xFF2E7D32)
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(76.dp)
            ) {
                Text(
                    text = if (isReturning) "ОСТАНОВИТЬ ВЕДЕНИЕ" else "В ОБРАТНЫЙ ПУТЬ",
                    fontSize = 22.sp,
                    fontWeight = FontWeight.Bold,
                    color = Color.White
                )
            }
        }
    }

    if (showConfirmDialog) {
        AlertDialog(
            onDismissRequest = { showConfirmDialog = false },
            title = { Text("Записать точку возврата?", fontSize = 22.sp, fontWeight = FontWeight.Bold) },
            text = {
                Text(
                    text = if (hasSavedPoint)
                        "Предыдущая сохранённая точка будет заменена на ваше текущее местоположение."
                    else
                        "Запомнить это место как точку, куда нужно вернуться?",
                    fontSize = 18.sp
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        saveCurrentPoint()
                        showConfirmDialog = false
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF1976D2))
                ) {
                    Text("Да, записать", fontSize = 18.sp)
                }
            },
            dismissButton = {
                OutlinedButton(onClick = { showConfirmDialog = false }) {
                    Text("Отмена", fontSize = 18.sp)
                }
            }
        )
    }
}
