package com.bluetoothradarx

import android.Manifest
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import kotlin.math.roundToInt
import kotlin.math.abs
import kotlin.math.pow

private val Night = Color(0xFF07111F)
private val Panel = Color(0xFF101F32)
private val Cyan = Color(0xFF55DDF5)
private val Mint = Color(0xFF62E6C2)
private val Muted = Color(0xFF91A6BA)
private val White = Color(0xFFEAF7FF)

data class NearbyDevice(val address: String, val name: String, val rssi: Int)

class MainActivity : ComponentActivity(), SensorEventListener {
    private val devices = mutableStateListOf<NearbyDevice>()
    private val selectedAddress = mutableStateOf<String?>(null)
    private val scanning = mutableStateOf(false)
    private val heading = mutableFloatStateOf(0f)
    private val phoneFlat = mutableStateOf(false)
    private val compassAvailable = mutableStateOf(false)
    private val sweepActive = mutableStateOf(false)
    private val estimatedBearing = mutableStateOf<Float?>(null)
    private val status = mutableStateOf("Готов к сканированию")
    private val rssiHistory = mutableStateListOf<Int>()
    private val sectorSamples = mutableMapOf<Int, MutableList<Int>>()
    private var sensorManager: SensorManager? = null
    private var scannerCallback: ScanCallback? = null
    private val handler = Handler(Looper.getMainLooper())
    private var lastScanAt = 0L

    private val selectedDevice: NearbyDevice?
        get() = devices.firstOrNull { it.address == selectedAddress.value }

    private fun hasScanPermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED &&
                ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
        } else {
            ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        }
    }

    private fun requiredPermissions(): Array<String> = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
    } else {
        arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
    }

    private val permissionLauncher = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        if (result.values.all { it }) startScan() else status.value = "Нужны разрешения Bluetooth / Nearby devices"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        sensorManager = getSystemService(Context.SENSOR_SERVICE) as SensorManager
        val rotation = sensorManager?.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
        sensorManager?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)?.let { sensorManager?.registerListener(this, it, SensorManager.SENSOR_DELAY_UI) }
        compassAvailable.value = rotation != null
        if (rotation != null) sensorManager?.registerListener(this, rotation, SensorManager.SENSOR_DELAY_UI)

        setContent {
            val permissionRequest: () -> Unit = {
                if (hasScanPermission()) startScan() else permissionLauncher.launch(requiredPermissions())
            }
            RadarApp(
                devices = devices,
                selectedAddress = selectedAddress.value,
                selected = selectedDevice,
                scanning = scanning.value,
                heading = heading.floatValue,
                phoneFlat = phoneFlat.value,
                compassAvailable = compassAvailable.value,
                sweepActive = sweepActive.value,
                bearing = estimatedBearing.value,
                status = status.value,
                history = rssiHistory.toList(),
                onScan = permissionRequest,
                onStop = { stopScan() },
                onSelect = { address -> selectedAddress.value = address; rssiHistory.clear(); estimatedBearing.value = null },
                onStartSweep = { beginSweep() },
                onFinishSweep = { finishSweep() }
            )
        }
    }

    private fun startScan() {
        if (!hasScanPermission()) {
            permissionLauncher.launch(requiredPermissions())
            return
        }
        val manager = getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
        val adapter = manager.adapter
        if (adapter == null || !adapter.isEnabled) {
            status.value = "Включи Bluetooth в настройках телефона"
            return
        }
        val scanner = adapter.bluetoothLeScanner
        if (scanner == null) {
            status.value = "BLE-сканер недоступен"
            return
        }
        stopScan()
        devices.clear()
        status.value = "Ищем BLE-устройства поблизости…"
        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                val address = result.device.address ?: return
                val name = result.scanRecord?.deviceName?.takeIf { it.isNotBlank() } ?: "Без имени"
                val rssi = result.rssi
                runOnUiThread {
                    val index = devices.indexOfFirst { it.address == address }
                    val item = NearbyDevice(address, name, rssi)
                    if (index >= 0) devices[index] = item else devices.add(item)
                    if (selectedAddress.value == address) {
                        rssiHistory.add(rssi)
                        while (rssiHistory.size > 24) rssiHistory.removeAt(0)
                        if (sweepActive.value) {
                            val sector = ((heading.floatValue / 30f).roundToInt() % 12 + 12) % 12
                            sectorSamples.getOrPut(sector) { mutableListOf() }.add(rssi)
                        }
                    }
                    if (devices.isNotEmpty()) status.value = "Найдено устройств: ${devices.size}"
                }
            }

            override fun onScanFailed(errorCode: Int) {
                runOnUiThread {
                    scanning.value = false
                    status.value = "Ошибка сканирования: $errorCode"
                }
            }
        }
        scannerCallback = callback
        try {
            scanner.startScan(null, ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), callback)
            scanning.value = true
            lastScanAt = System.currentTimeMillis()
            handler.postDelayed({ stopScan() }, 25_000L)
        } catch (_: SecurityException) {
            scanning.value = false
            status.value = "Нет разрешения на сканирование Bluetooth"
        } catch (e: Exception) {
            scanning.value = false
            status.value = "Не удалось запустить сканирование"
        }
    }

    private fun stopScan() {
        handler.removeCallbacksAndMessages(null)
        val manager = getSystemService(Context.BLUETOOTH_SERVICE) as BluetoothManager
        try {
            if (hasScanPermission()) scannerCallback?.let { manager.adapter?.bluetoothLeScanner?.stopScan(it) }
        } catch (_: Exception) { }
        scannerCallback = null
        scanning.value = false
    }

    private fun beginSweep() {
        if (selectedAddress.value == null) {
            status.value = "Сначала выбери устройство"
            return
        }
        if (!compassAvailable.value) {
            status.value = "На устройстве не найден датчик ориентации"
            return
        }
        sectorSamples.clear()
        estimatedBearing.value = null
        sweepActive.value = true
        status.value = "Медленно повернись на полный круг"
        if (!scanning.value) startScan()
    }

    private fun finishSweep() {
        sweepActive.value = false
        val averages = sectorSamples.mapValues { (_, values) -> values.average() }.filterValues { it.isFinite() }
        val best = averages.maxByOrNull { it.value }
        if (best == null || best.value.isNaN()) {
            status.value = "Недостаточно данных. Повтори калибровку рядом с устройством."
            return
        }
        estimatedBearing.value = (best.key * 30f + 15f) % 360f
        status.value = "Оценка направления готова · приблизительно"
    }

    override fun onSensorChanged(event: SensorEvent) {
        if (event.sensor.type == Sensor.TYPE_ACCELEROMETER) {
            val x = event.values[0]; val y = event.values[1]; val z = event.values[2]
            phoneFlat.value = abs(z) > abs(y) && abs(z) > abs(x)
        }
        if (event.sensor.type == Sensor.TYPE_ROTATION_VECTOR) {
            val matrix = FloatArray(9)
            val orientation = FloatArray(3)
            SensorManager.getRotationMatrixFromVector(matrix, event.values)
            SensorManager.getOrientation(matrix, orientation)
            heading.floatValue = ((Math.toDegrees(orientation[0].toDouble()).toFloat() + 360f) % 360f)
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    override fun onResume() {
        super.onResume()
        sensorManager?.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)?.let {
            sensorManager?.registerListener(this, it, SensorManager.SENSOR_DELAY_UI)
        }
        sensorManager?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)?.let {
            sensorManager?.registerListener(this, it, SensorManager.SENSOR_DELAY_UI)
        }
    }

    override fun onPause() {
        sensorManager?.unregisterListener(this)
        super.onPause()
    }

    override fun onDestroy() {
        stopScan()
        super.onDestroy()
    }
}

@Composable
private fun RadarApp(
    devices: List<NearbyDevice>,
    selectedAddress: String?,
    selected: NearbyDevice?,
    scanning: Boolean,
    heading: Float,
    phoneFlat: Boolean,
    compassAvailable: Boolean,
    sweepActive: Boolean,
    bearing: Float?,
    status: String,
    history: List<Int>,
    onScan: () -> Unit,
    onStop: () -> Unit,
    onSelect: (String) -> Unit,
    onStartSweep: () -> Unit,
    onFinishSweep: () -> Unit
) {
    val relative = if (bearing != null) ((bearing - heading + 540f) % 360f) - 180f else 0f
    val current = selected?.rssi ?: -100
    // Generic path-loss estimate only; actual range varies by device, walls and antenna.
    val estimatedMeters = if (selected != null) (10.0.pow((-59.0 - current.toDouble()) / 20.0)).coerceIn(0.1, 30.0) else null
    val transition = rememberInfiniteTransition(label = "radar-pulse")
    val pulse by transition.animateFloat(initialValue = 0.18f, targetValue = 0.62f, animationSpec = infiniteRepeatable(animation = tween(1500), repeatMode = RepeatMode.Reverse), label = "pulse")
    val trend = if (history.size >= 5) history.takeLast(3).average() - history.take(history.size - 3).takeLast(3).average() else 0.0
    val trendText = when {
        trend > 3 -> "Сигнал усиливается"
        trend < -3 -> "Сигнал ослабевает"
        else -> "Сигнал стабилен"
    }
    val modeText = when {
        bearing != null && compassAvailable -> "КОМПАС + RSSI"
        else -> "ПОИСК ПО СИГНАЛУ"
    }

    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = Cyan, secondary = Mint, background = Night, surface = Panel,
            onBackground = White, onSurface = White
        )
    ) {
        Surface(Modifier.fillMaxSize(), color = Night) {
            Column(
                Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color(0xFF10253A), Night, Color(0xFF050B14))))
                    .statusBarsPadding().navigationBarsPadding().padding(horizontal = 18.dp)
            ) {
                Row(Modifier.fillMaxWidth().padding(top = 12.dp, bottom = 18.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(42.dp).clip(RoundedCornerShape(14.dp)).background(Color(0xFF16384A)), contentAlignment = Alignment.Center) {
                        Text("⌁", color = Cyan, fontSize = 30.sp, fontWeight = FontWeight.Bold)
                    }
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text("BLUETOOTH", color = Muted, fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 2.sp)
                        Text("RADAR X", color = White, fontSize = 21.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = 1.5.sp)
                    }
                    Box(Modifier.clip(CircleShape).background(if (scanning) Color(0xFF123D3B) else Color(0xFF263447)).padding(horizontal = 11.dp, vertical = 7.dp)) {
                        Text(if (scanning) "● LIVE" else "● READY", color = if (scanning) Mint else Muted, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                    }
                }

                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("DEVICE FINDER", color = Cyan, fontSize = 10.sp, letterSpacing = 2.sp, fontWeight = FontWeight.Bold)
                        Text(selected?.name ?: "Найди своё устройство", color = White, fontSize = 23.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(status, color = Muted, fontSize = 12.sp, maxLines = 2)
                    }
                    Column(horizontalAlignment = Alignment.End) {
                        Text(if (selected != null) "$current" else "—", color = Cyan, fontSize = 28.sp, fontWeight = FontWeight.Bold)
                        Text("dBm · RSSI", color = Muted, fontSize = 10.sp)
                        Text(estimatedMeters?.let { "~${String.format(java.util.Locale.US, \"%.1f\", it)} м" } ?: "— м", color = Mint, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }
                }

                Spacer(Modifier.height(12.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    StatPill("УСТРОЙСТВА", devices.size.toString(), Modifier.weight(1f))
                    StatPill("КОМПАС", if (compassAvailable) "ГОТОВ" else "НЕТ", Modifier.weight(1f))
                    StatPill("РЕЖИМ", if (bearing != null) "НАПРАВ." else "RSSI", Modifier.weight(1f))
                }

                Spacer(Modifier.height(12.dp))
                Box(Modifier.fillMaxWidth().weight(1f).clip(RoundedCornerShape(28.dp)).background(Brush.verticalGradient(listOf(Color(0xFF10283A), Color(0xFF091725)))).border(1.dp, Color(0xFF23475A), RoundedCornerShape(28.dp)), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth().padding(12.dp)) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text(modeText, color = Cyan, fontSize = 10.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.2.sp)
                            Text(if (sweepActive) "● CALIBRATING" else if (phoneFlat) "HORIZONTAL" else "VERTICAL", color = if (phoneFlat) Mint else Muted, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                        }
                        Spacer(Modifier.height(4.dp))
                        Canvas(Modifier.fillMaxWidth().weight(1f)) {
                            val diameter = minOf(size.width, size.height) * 0.92f
                            val c = Offset(size.width / 2f, size.height / 2f)
                            val radius = diameter / 2f
                            val radarColor = if (phoneFlat) Mint else Color(0xFF9AA7B5)
                            if (phoneFlat) {
                                drawCircle(radarColor.copy(alpha = 0.13f), radius = radius * 0.98f, center = c)
                                for (i in 1..4) drawCircle(radarColor.copy(alpha = 0.42f), radius = radius * i / 4f, center = c, style = Stroke(width = if (i == 4) 2.dp.toPx() else 1.dp.toPx()))
                            } else {
                                for (i in 1..4) drawCircle(radarColor.copy(alpha = 0.65f), radius = radius * i / 4f, center = c, style = Stroke(width = 1.5.dp.toPx(), pathEffect = androidx.compose.ui.graphics.PathEffect.dashPathEffect(floatArrayOf(3.dp.toPx(), 7.dp.toPx()))))
                                drawCircle(radarColor.copy(alpha = pulse), radius = radius * (0.48f + pulse * 0.12f), center = c, style = Stroke(width = 2.dp.toPx(), pathEffect = androidx.compose.ui.graphics.PathEffect.dashPathEffect(floatArrayOf(3.dp.toPx(), 7.dp.toPx()))))
                            }
                            for (angle in 0 until 360 step 30) {
                                val rad = Math.toRadians(angle.toDouble())
                                val inner = radius * 0.83f
                                val outer = radius * 0.98f
                                drawLine(Cyan.copy(alpha = 0.35f), Offset(c.x + kotlin.math.sin(rad).toFloat() * inner, c.y - kotlin.math.cos(rad).toFloat() * inner), Offset(c.x + kotlin.math.sin(rad).toFloat() * outer, c.y - kotlin.math.cos(rad).toFloat() * outer), 1.dp.toPx())
                            }
                            drawLine(Cyan.copy(alpha = 0.15f), Offset(c.x - radius, c.y), Offset(c.x + radius, c.y), 1.dp.toPx())
                            drawLine(Cyan.copy(alpha = 0.15f), Offset(c.x, c.y - radius), Offset(c.x, c.y + radius), 1.dp.toPx())
                            drawCircle(Mint.copy(alpha = 0.10f), radius = radius * 0.19f, center = c)
                            drawCircle(Mint, radius = 4.dp.toPx(), center = c)
                            if (bearing != null) {
                                rotate(if (phoneFlat) relative else 0f, pivot = c) {
                                    val path = Path().apply {
                                        moveTo(c.x, c.y - radius * 0.72f)
                                        lineTo(c.x - 13.dp.toPx(), c.y - radius * 0.39f)
                                        lineTo(c.x, c.y - radius * 0.48f)
                                        lineTo(c.x + 13.dp.toPx(), c.y - radius * 0.39f)
                                        close()
                                    }
                                    drawPath(path, if (phoneFlat) Color(0xFF07111F) else Mint)
                                    drawLine(if (phoneFlat) Color(0xFF07111F) else Mint, Offset(c.x, c.y - radius * 0.45f), c, 2.dp.toPx())
                                }
                            } else {
                                drawCircle(radarColor.copy(alpha = pulse), radius = radius * 0.48f, center = c, style = Stroke(width = 2.dp.toPx(), pathEffect = if (phoneFlat) null else androidx.compose.ui.graphics.PathEffect.dashPathEffect(floatArrayOf(3.dp.toPx(), 7.dp.toPx()))))
                                drawCircle(radarColor.copy(alpha = 0.85f), radius = 6.dp.toPx(), center = Offset(c.x, c.y - radius * 0.48f))
                            }
                        }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text("W", color = Muted, fontSize = 10.sp)
                            Text("N  ·  ${heading.roundToInt()}°", color = White, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                            Text("E", color = Muted, fontSize = 10.sp)
                        }
                        Spacer(Modifier.height(8.dp))
                        Text(if (bearing != null) { if (phoneFlat) "Стрелка показывает примерное направление" else "Вертикальный режим · направление вверх условное" } else "Выбери устройство и запусти поиск", color = Muted, fontSize = 11.sp)
                    }
                }

                Spacer(Modifier.height(12.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(onClick = onScan, modifier = Modifier.weight(1f), colors = ButtonDefaults.buttonColors(containerColor = Cyan, contentColor = Night), shape = RoundedCornerShape(16.dp)) {
                        Text("⌕  Сканировать", fontWeight = FontWeight.Bold)
                    }
                    OutlinedButton(onClick = onStop, shape = RoundedCornerShape(16.dp), colors = ButtonDefaults.outlinedButtonColors(contentColor = White)) {
                        Text("Стоп")
                    }
                }
                Spacer(Modifier.height(8.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = onStartSweep, enabled = selected != null && compassAvailable, modifier = Modifier.weight(1f), shape = RoundedCornerShape(14.dp)) {
                        Text("🧭 Калибровка 360°", fontSize = 12.sp)
                    }
                    Button(onClick = onFinishSweep, enabled = sweepActive, modifier = Modifier.weight(1f), shape = RoundedCornerShape(14.dp), colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF164A48), contentColor = Mint)) {
                        Text("Готово", fontSize = 12.sp)
                    }
                }
                if (selected != null) {
                    Spacer(Modifier.height(8.dp))
                    Text(trendText, color = if (trend > 3) Mint else Muted, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }
                Spacer(Modifier.height(8.dp))
                Text("ПОБЛИЗОСТИ  ·  ${devices.size}", color = Muted, fontSize = 10.sp, letterSpacing = 1.5.sp, fontWeight = FontWeight.Bold)
                LazyColumn(Modifier.heightIn(max = 164.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(devices.sortedByDescending { it.rssi }, key = { it.address }) { device ->
                        DeviceRow(device, selectedAddress == device.address) { onSelect(device.address) }
                    }
                }
                Spacer(Modifier.height(8.dp))
                Text("BLE показывает только примерную близость. Метры и направление ориентировочные; вертикальное положение цели обычный Bluetooth не определяет.", color = Muted.copy(alpha = 0.75f), fontSize = 9.sp, lineHeight = 12.sp, modifier = Modifier.padding(bottom = 8.dp))
            }
        }
    }
}

@Composable
private fun StatPill(label: String, value: String, modifier: Modifier = Modifier) {
    Column(modifier.clip(RoundedCornerShape(13.dp)).background(Color(0xFF14263A)).padding(horizontal = 10.dp, vertical = 9.dp)) {
        Text(label, color = Muted, fontSize = 8.sp, letterSpacing = 1.sp, fontWeight = FontWeight.Bold)
        Text(value, color = White, fontSize = 12.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
private fun DeviceRow(device: NearbyDevice, selected: Boolean, onClick: () -> Unit) {
    val signal = when {
        device.rssi >= -60 -> Mint
        device.rssi >= -78 -> Cyan
        else -> Color(0xFFFFC477)
    }
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(13.dp))
            .background(if (selected) Color(0xFF15364A) else Color(0xFF101F30))
            .border(1.dp, if (selected) Cyan.copy(alpha = 0.55f) else Color(0xFF1C3044), RoundedCornerShape(13.dp))
            .clickable(onClick = onClick).padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(Modifier.size(34.dp).clip(CircleShape).background(Color(0xFF1A3448)), contentAlignment = Alignment.Center) {
            Text("ᛒ", color = Cyan, fontSize = 20.sp)
        }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(device.name, color = White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(device.address, color = Muted, fontSize = 9.sp, maxLines = 1)
        }
        Column(horizontalAlignment = Alignment.End) {
            Text("${device.rssi} dBm", color = signal, fontSize = 12.sp, fontWeight = FontWeight.Bold)
            Text(when { device.rssi >= -60 -> "СИЛЬНЫЙ"; device.rssi >= -78 -> "СРЕДНИЙ"; else -> "СЛАБЫЙ" }, color = Muted, fontSize = 8.sp)
        }
    }
}
