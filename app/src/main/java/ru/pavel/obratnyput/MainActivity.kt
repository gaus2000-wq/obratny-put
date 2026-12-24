package ru.pavel.obratnyput

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.GeomagneticField
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.*
import android.view.WindowManager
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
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
    val prefs = remember { context.getSharedPreferences("backtrack_prefs", Context.MODE_PRIVATE) }

    var isDarkTheme by remember { mutableStateOf(prefs.getBoolean("dark_theme", false)) }

    var savedLat by remember { mutableStateOf(prefs.getString("lat", null)?.toDoubleOrNull()) }
    var savedLon by remember { mutableStateOf(prefs.getString("lon", null)?.toDoubleOrNull()) }
    val hasSavedPoint = savedLat != null && savedLon != null

    var currentLocation by remember { mutableStateOf<Location?>(null) }
    var statusText by remember { mutableStateOf(context.getString(R.string.status_searching)) }

    var isReturning by remember { mutableStateOf(false) }
    var showConfirmDialog by remember { mutableStateOf(false) }
    var phoneAzimuth by remember { mutableFloatStateOf(0f) }

    // Не даём экрану гаснуть, пока включён режим возврата по стрелке
    DisposableEffect(isReturning) {
        val window = (context as? Activity)?.window
        if (isReturning) {
            window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        onDispose {
            window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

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

    DisposableEffect(hasLocationPermission) {
        val locationManager = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        val listener = object : LocationListener {
            override fun onLocationChanged(location: Location) {
                currentLocation = location
                statusText = context.getString(R.string.status_locked, location.accuracy.roundToInt())
            }
            override fun onProviderDisabled(provider: String) {
                if (provider == LocationManager.GPS_PROVIDER) {
                    statusText = context.getString(R.string.status_gps_disabled)
                }
            }
            override fun onProviderEnabled(provider: String) {
                if (provider == LocationManager.GPS_PROVIDER) {
                    statusText = context.getString(R.string.status_searching)
                }
            }
        }
        if (hasLocationPermission) {
            try {
                if (!locationManager.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
                    statusText = context.getString(R.string.status_gps_disabled)
                }
                // Подписываемся на GPS всегда, даже если он выключен при старте — подхватится сам при включении
                locationManager.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1500L, 1f, listener)
            } catch (_: SecurityException) { }
        } else {
            statusText = context.getString(R.string.status_no_permission)
        }
        onDispose { locationManager.removeUpdates(listener) }
    }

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

    fun saveCurrentPoint() {
        val loc = currentLocation ?: return
        savedLat = loc.latitude
        savedLon = loc.longitude
        prefs.edit()
            .putString("lat", loc.latitude.toString())
            .putString("lon", loc.longitude.toString())
            .apply()
        isReturning = false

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

    var distanceMeters by remember { mutableFloatStateOf(0f) }
    var arrowAngle by remember { mutableFloatStateOf(0f) }

    if (hasSavedPoint && currentLocation != null) {
        val loc = currentLocation!!
        val targetLoc = Location("").apply {
            latitude = savedLat!!
            longitude = savedLon!!
        }
        distanceMeters = loc.distanceTo(targetLoc)
        val bearingToTarget = (loc.bearingTo(targetLoc) + 360f) % 360f

        // Учитываем магнитное склонение для текущих координат и даты
        val geoField = GeomagneticField(
            loc.latitude.toFloat(),
            loc.longitude.toFloat(),
            loc.altitude.toFloat(),
            System.currentTimeMillis()
        )
        val trueAzimuth = (phoneAzimuth + geoField.declination + 360f) % 360f
        arrowAngle = (bearingToTarget - trueAzimuth + 360f) % 360f
    }
	
    val bgColor = if (isDarkTheme) Color(0xFF121212) else Color(0xFFF7F7F7)
    val textColor = if (isDarkTheme) Color(0xFFFFFFFF) else Color(0xFF111111)
    val arrowColor = if (isDarkTheme) Color(0xFFFFD600) else Color(0xFFD32F2F)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(bgColor)
            .padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.SpaceBetween
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = stringResource(R.string.app_name),
                fontSize = 22.sp,
                fontWeight = FontWeight.Bold,
                color = textColor,
                maxLines = 1,
                modifier = Modifier.weight(1f)
            )
            OutlinedButton(
                onClick = {
                    isDarkTheme = !isDarkTheme
                    prefs.edit().putBoolean("dark_theme", isDarkTheme).apply()
                },
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
            ) {
                Text(
                    text = if (isDarkTheme) stringResource(R.string.mode_day) else stringResource(R.string.mode_night),
                    fontSize = 15.sp,
                    maxLines = 1,
                    softWrap = false,
                    color = textColor
                )
            }
        }
		Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
            modifier = Modifier.weight(1f)
        ) {
            Text(
                text = statusText,
                fontSize = 15.sp,
                color = textColor.copy(alpha = 0.75f),
                textAlign = TextAlign.Center
            )
            Spacer(modifier = Modifier.height(16.dp))
            if (isReturning && hasSavedPoint && currentLocation != null) {
                Canvas(modifier = Modifier.size(180.dp)) {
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
                Spacer(modifier = Modifier.height(16.dp))
                val isArrived = distanceMeters < 10f
                val distanceLabel = when {
                    isArrived -> stringResource(R.string.arrived_message)
                    distanceMeters < 1000f -> stringResource(R.string.distance_meters, distanceMeters.roundToInt())
                    else -> stringResource(R.string.distance_km, distanceMeters / 1000f)
                }
                Text(
                    text = distanceLabel,
                    fontSize = if (isArrived) 32.sp else 44.sp,
                    lineHeight = if (isArrived) 38.sp else 48.sp,
                    fontWeight = FontWeight.ExtraBold,
                    color = textColor,
                    textAlign = TextAlign.Center
                )
 } else if (hasSavedPoint && currentLocation != null) {
                val walkedAwayText = if (distanceMeters < 1000f) {
                    stringResource(R.string.walked_away_meters, distanceMeters.roundToInt())
                } else {
                    stringResource(R.string.walked_away_km, distanceMeters / 1000f)
                }
                Text(
                    text = walkedAwayText,
                    fontSize = 24.sp,
                    fontWeight = FontWeight.Bold,
                    color = textColor,
                    textAlign = TextAlign.Center,
                    lineHeight = 32.sp
                )
                Spacer(modifier = Modifier.height(12.dp))
                Text(
                    text = stringResource(R.string.hint_saved),
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Normal,
                    color = textColor.copy(alpha = 0.75f),
                    textAlign = TextAlign.Center,
                    lineHeight = 24.sp
                )
            } else {
                Text(
                    text = if (hasSavedPoint) stringResource(R.string.hint_saved) else stringResource(R.string.hint_empty),
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Medium,
                    color = textColor,
                    textAlign = TextAlign.Center,
                    lineHeight = 28.sp
                )
            }
        }

        Column(modifier = Modifier.fillMaxWidth()) {
            if (!isReturning) {
                Button(
                    onClick = { if (currentLocation != null) showConfirmDialog = true },
                    enabled = currentLocation != null,
                    shape = RoundedCornerShape(16.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF1976D2)),
                    modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 72.dp)
                ) {
                    Text(
                        text = stringResource(R.string.btn_start_point),
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color.White,
                        textAlign = TextAlign.Center
                    )
                }
                Spacer(modifier = Modifier.height(12.dp))
            }

            Button(
                onClick = { isReturning = !isReturning },
                enabled = hasSavedPoint,
                shape = RoundedCornerShape(16.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (isReturning) Color(0xFFE65100) else Color(0xFF2E7D32)
                ),
                modifier = Modifier.fillMaxWidth().defaultMinSize(minHeight = 72.dp)
            ) {
                Text(
                    text = if (isReturning) stringResource(R.string.btn_stop_navigation) else stringResource(R.string.btn_way_back),
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold,
                    color = Color.White,
                    textAlign = TextAlign.Center
                )
            }
            Spacer(modifier = Modifier.height(10.dp))
            Text(
                text = stringResource(R.string.developer_credit),
                fontSize = 13.sp,
                color = Color.Gray,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth()
            )
        }

        if (showConfirmDialog) {
            AlertDialog(
                onDismissRequest = { showConfirmDialog = false },
                title = { Text(stringResource(R.string.dialog_title), fontSize = 22.sp, fontWeight = FontWeight.Bold) },
                text = { Text(stringResource(R.string.dialog_text), fontSize = 18.sp) },
                confirmButton = {
                    Button(
                        onClick = { saveCurrentPoint(); showConfirmDialog = false },
                        colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF1976D2))
                    ) { Text(stringResource(R.string.dialog_confirm), fontSize = 18.sp) }
                },
                dismissButton = {
                    OutlinedButton(onClick = { showConfirmDialog = false }) { Text(stringResource(R.string.dialog_cancel), fontSize = 18.sp) }
                }
            )
        }
    }
}
