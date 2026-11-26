package com.example.gnssmonitor

import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.location.GnssStatus
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.util.Locale
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

class MainActivity : Activity(), LocationListener, SensorEventListener {

    private class Const(val type: Int, val name: String)
    private class Row(val text: TextView, val bar: ProgressBar)

    private val constellations = listOf(
        Const(GnssStatus.CONSTELLATION_GPS, "GPS"),
        Const(GnssStatus.CONSTELLATION_GLONASS, "GLONASS"),
        Const(GnssStatus.CONSTELLATION_GALILEO, "Galileo"),
        Const(GnssStatus.CONSTELLATION_BEIDOU, "BeiDou"),
        Const(GnssStatus.CONSTELLATION_QZSS, "QZSS"),
        Const(GnssStatus.CONSTELLATION_IRNSS, "NavIC (IRNSS)"),
        Const(GnssStatus.CONSTELLATION_SBAS, "SBAS")
    )
    private val rows = HashMap<Int, Row>()

    private lateinit var lm: LocationManager
    private lateinit var sm: SensorManager
    private var rotation: Sensor? = null

    private lateinit var tvStatus: TextView
    private lateinit var tvTotal: TextView
    private lateinit var tvQuality: TextView
    private lateinit var barQuality: ProgressBar
    private lateinit var tvCoords: TextView
    private lateinit var tvAlt: TextView
    private lateinit var tvHeading: TextView
    private lateinit var tvCourse: TextView
    private lateinit var tvSpeed: TextView
    private lateinit var tvSpeedMs: TextView
    private lateinit var compass: CompassView

    private var lastLoc: Location? = null
    private var lastFixMs = 0L
    // Магнітне схилення, градуси (схід +). За замовчуванням 8° - Харківський регіон.
    private var declination = DEFAULT_DECLINATION
    private var sinF = 0.0
    private var cosF = 0.0
    private var firstSample = true
    private var shownHeading = -1
    private var sensorAccuracy = SensorManager.SENSOR_STATUS_ACCURACY_HIGH
    private var started = false

    private val handler = Handler(Looper.getMainLooper())
    private val tick = object : Runnable {
        override fun run() {
            refreshStatus()
            handler.postDelayed(this, 1000)
        }
    }

    private val gnssCallback = object : GnssStatus.Callback() {
        override fun onSatelliteStatusChanged(status: GnssStatus) {
            updateSatellites(status)
        }
    }

    // ---------------------------------------------------------------- життєвий цикл

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        lm = getSystemService(Context.LOCATION_SERVICE) as LocationManager
        sm = getSystemService(Context.SENSOR_SERVICE) as SensorManager
        rotation = sm.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
        declination = getSharedPreferences("settings", MODE_PRIVATE)
            .getFloat("declination", DEFAULT_DECLINATION)
        setContentView(buildUi())
    }

    override fun onResume() {
        super.onResume()
        if (hasPermission()) {
            start()
        } else {
            tvStatus.text = "Потрібен дозвіл на геолокацію"
            tvStatus.setTextColor(RED)
            requestPermissions(
                arrayOf(
                    Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION
                ), 1
            )
        }
    }

    override fun onPause() {
        super.onPause()
        stop()
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (hasPermission()) start()
    }

    private fun hasPermission() =
        checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED

    private fun start() {
        if (started) return
        try {
            lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000L, 0f, this)
            lm.registerGnssStatusCallback(mainExecutor, gnssCallback)
        } catch (e: SecurityException) {
            tvStatus.text = "Немає доступу до геолокації"
            tvStatus.setTextColor(RED)
            return
        }
        val rv = rotation
        if (rv != null) {
            sm.registerListener(this, rv, SensorManager.SENSOR_DELAY_GAME)
        } else {
            tvHeading.text = "Датчик компаса відсутній"
        }
        handler.post(tick)
        started = true
    }

    private fun stop() {
        if (!started) return
        lm.removeUpdates(this)
        lm.unregisterGnssStatusCallback(gnssCallback)
        sm.unregisterListener(this)
        handler.removeCallbacks(tick)
        started = false
    }

    // ---------------------------------------------------------------- геолокація

    override fun onLocationChanged(location: Location) {
        lastLoc = location
        lastFixMs = SystemClock.elapsedRealtime()

        tvCoords.text = fmt("%.6f°\n%.6f°", location.latitude, location.longitude)

        val alt = if (location.hasAltitude()) fmt("%.0f м", location.altitude) else "—"
        val acc = if (location.hasAccuracy()) fmt("±%.1f м", location.accuracy) else "—"
        tvAlt.text = "Висота: $alt   ·   Точність: $acc"

        val speedMs = if (location.hasSpeed()) location.speed.toDouble() else 0.0
        tvSpeed.text = fmt("%.1f км/год", speedMs * 3.6)
        tvSpeedMs.text = fmt("%.2f м/с", speedMs)

        val moving = location.hasSpeed() && location.hasBearing() && location.speed >= 1.0f
        if (moving) {
            compass.course = location.bearing
            tvCourse.text = "Курс руху (GNSS): ${location.bearing.toInt()}° ${dirName(location.bearing)}"
        } else {
            compass.course = null
            tvCourse.text = "Курс руху (GNSS): — (немає руху)"
        }
        refreshStatus()
    }

    @Deprecated("Deprecated in Java")
    override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}

    override fun onProviderEnabled(provider: String) {}

    override fun onProviderDisabled(provider: String) {}

    private fun refreshStatus() {
        val gpsOn = lm.isProviderEnabled(LocationManager.GPS_PROVIDER)
        val age = SystemClock.elapsedRealtime() - lastFixMs
        when {
            !gpsOn -> {
                tvStatus.text = "GPS вимкнено в налаштуваннях"
                tvStatus.setTextColor(RED)
            }
            lastLoc == null || age > 3000 -> {
                tvStatus.text = "Очікування фіксу…"
                tvStatus.setTextColor(AMBER)
            }
            else -> {
                tvStatus.text = "Фікс отримано"
                tvStatus.setTextColor(GREEN)
            }
        }
    }

    private fun updateSatellites(status: GnssStatus) {
        val visible = HashMap<Int, Int>()
        val used = HashMap<Int, Int>()
        val cn0Sum = HashMap<Int, Float>()
        val cn0Cnt = HashMap<Int, Int>()
        var usedTotal = 0
        var allSum = 0f
        var allCnt = 0
        var usedSum = 0f
        var usedCnt = 0

        for (i in 0 until status.satelliteCount) {
            val t = status.getConstellationType(i)
            val inFix = status.usedInFix(i)
            val cn0 = status.getCn0DbHz(i)
            visible[t] = (visible[t] ?: 0) + 1
            if (inFix) {
                used[t] = (used[t] ?: 0) + 1
                usedTotal++
            }
            if (cn0 > 0f) {
                cn0Sum[t] = (cn0Sum[t] ?: 0f) + cn0
                cn0Cnt[t] = (cn0Cnt[t] ?: 0) + 1
                allSum += cn0
                allCnt++
                if (inFix) {
                    usedSum += cn0
                    usedCnt++
                }
            }
        }

        tvTotal.text = "Усього видно: ${status.satelliteCount}   ·   у фіксі: $usedTotal"

        for (c in constellations) {
            val row = rows[c.type] ?: continue
            val v = visible[c.type] ?: 0
            val u = used[c.type] ?: 0
            val n = cn0Cnt[c.type] ?: 0
            val avg = if (n > 0) (cn0Sum[c.type] ?: 0f) / n else 0f
            val signal = if (n > 0) fmt("%.0f дБ·Гц", avg) else "—"
            row.text.text = "${c.name}:  видно $v  ·  у фіксі $u  ·  сигнал $signal"
            row.text.setTextColor(if (v > 0) WHITE else GRAY)
            row.bar.progress = avg.toInt()
            row.bar.progressTintList = ColorStateList.valueOf(qualityColor(avg))
        }

        val q = when {
            usedCnt > 0 -> usedSum / usedCnt
            allCnt > 0 -> allSum / allCnt
            else -> null
        }
        if (q == null) {
            tvQuality.text = "Якість сигналу: немає даних"
            tvQuality.setTextColor(GRAY)
            barQuality.progress = 0
        } else {
            tvQuality.text = "Якість сигналу: ${qualityName(q)} (${fmt("%.1f", q)} дБ·Гц)"
            tvQuality.setTextColor(qualityColor(q))
            barQuality.progress = q.toInt()
            barQuality.progressTintList = ColorStateList.valueOf(qualityColor(q))
        }
    }

    private fun qualityName(cn0: Float) = when {
        cn0 < 20f -> "дуже слабкий"
        cn0 < 27f -> "слабкий"
        cn0 < 35f -> "добрий"
        else -> "відмінний"
    }

    private fun qualityColor(cn0: Float) = when {
        cn0 <= 0f -> GRAY
        cn0 < 20f -> RED
        cn0 < 27f -> AMBER
        else -> GREEN
    }

    // ---------------------------------------------------------------- компас

    override fun onSensorChanged(event: SensorEvent) {
        if (event.sensor.type != Sensor.TYPE_ROTATION_VECTOR) return

        val r = FloatArray(9)
        SensorManager.getRotationMatrixFromVector(r, event.values)
        val o = FloatArray(3)
        if (abs(r[8]) > 0.7f) {
            // телефон лежить горизонтально: напрямок - верх телефона
            SensorManager.getOrientation(r, o)
        } else {
            // телефон тримають вертикально: напрямок - задня камера
            val rm = FloatArray(9)
            SensorManager.remapCoordinateSystem(
                r, SensorManager.AXIS_X, SensorManager.AXIS_Z, rm
            )
            SensorManager.getOrientation(rm, o)
        }

        val az = Math.toDegrees(o[0].toDouble()) + declination
        val rad = Math.toRadians(az)
        if (firstSample) {
            sinF = sin(rad)
            cosF = cos(rad)
            firstSample = false
        } else {
            sinF += 0.15 * (sin(rad) - sinF)
            cosF += 0.15 * (cos(rad) - cosF)
        }
        val h = ((Math.toDegrees(atan2(sinF, cosF)) + 360.0) % 360.0).toFloat()
        compass.heading = h

        val hi = h.toInt()
        if (hi != shownHeading) {
            shownHeading = hi
            updateHeadingText(h)
        }
    }

    private fun updateHeadingText(h: Float) {
        val ref = "істинний пн., схилення ${fmt("%+.1f", declination)}°"
        val warn = if (sensorAccuracy < SensorManager.SENSOR_STATUS_ACCURACY_MEDIUM)
            "\n⚠ Низька точність: покрутіть телефон «вісімкою»" else ""
        tvHeading.text = "Компас: ${h.toInt()}° ${dirName(h)} ($ref)$warn"
    }

    override fun onAccuracyChanged(sensor: Sensor, accuracy: Int) {
        sensorAccuracy = accuracy
        if (shownHeading >= 0) updateHeadingText(shownHeading.toFloat())
    }

    private fun dirName(deg: Float): String {
        val names = arrayOf("Пн", "ПнСх", "Сх", "ПдСх", "Пд", "ПдЗх", "Зх", "ПнЗх")
        return names[(((deg + 22.5f) / 45f).toInt()) % 8]
    }

    // ---------------------------------------------------------------- буфер обміну

    private fun copyCoords() {
        val l = lastLoc
        if (l == null) {
            Toast.makeText(this, "Координат ще немає", Toast.LENGTH_SHORT).show()
            return
        }
        val text = fmt("%.6f, %.6f", l.latitude, l.longitude)
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("coordinates", text))
        Toast.makeText(this, "Скопійовано: $text", Toast.LENGTH_SHORT).show()
    }

    // ---------------------------------------------------------------- інтерфейс

    private fun buildUi(): ScrollView {
        val scroll = ScrollView(this)
        scroll.setBackgroundColor(BG)
        scroll.setOnApplyWindowInsetsListener { v, insets ->
            val s = insets.getInsets(WindowInsets.Type.systemBars())
            v.setPadding(s.left, s.top, s.right, s.bottom)
            insets
        }

        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.setPadding(dp(16), dp(16), dp(16), dp(16))
        scroll.addView(
            root,
            ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )

        // Стан
        tvStatus = tv("Очікування фіксу…", 20f, AMBER, bold = true)
        val statusLp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
        statusLp.bottomMargin = dp(12)
        root.addView(tvStatus, statusLp)

        // Супутники
        val sats = card(root, "Супутникові угруповання")
        tvTotal = tv("Усього видно: 0   ·   у фіксі: 0", 15f, WHITE)
        sats.addView(tvTotal)
        for (c in constellations) {
            val t = tv("${c.name}:  видно 0  ·  у фіксі 0  ·  сигнал —", 14f, GRAY)
            t.setPadding(0, dp(10), 0, dp(2))
            val bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal)
            bar.max = 50
            bar.progress = 0
            sats.addView(t)
            sats.addView(
                bar,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(8)
                )
            )
            rows[c.type] = Row(t, bar)
        }
        tvQuality = tv("Якість сигналу: немає даних", 17f, GRAY, bold = true)
        tvQuality.setPadding(0, dp(18), 0, dp(4))
        sats.addView(tvQuality)
        barQuality = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal)
        barQuality.max = 50
        sats.addView(
            barQuality,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(12))
        )

        // Координати
        val coords = card(root, "Поточні координати")
        tvCoords = tv("—\n—", 24f, WHITE, bold = true, mono = true)
        tvAlt = tv("Висота: —   ·   Точність: —", 14f, GRAY)
        tvAlt.setPadding(0, dp(6), 0, dp(10))
        val copyBtn = Button(this)
        copyBtn.text = "Копіювати координати"
        copyBtn.setOnClickListener { copyCoords() }
        coords.addView(tvCoords)
        coords.addView(tvAlt)
        coords.addView(copyBtn)

        // Компас
        val comp = card(root, "Компас і курс")
        compass = CompassView(this)
        val compLp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
        compLp.gravity = Gravity.CENTER_HORIZONTAL
        compLp.topMargin = dp(8)
        comp.addView(compass, compLp)
        tvHeading = tv("Компас: —", 15f, 0xFFFF4D4D.toInt())
        tvHeading.setPadding(0, dp(10), 0, dp(2))
        tvCourse = tv("Курс руху (GNSS): — (немає руху)", 15f, 0xFF29B6F6.toInt())
        comp.addView(tvHeading)
        comp.addView(tvCourse)

        // Ручна поправка на магнітне схилення
        val declLabel = tv("Магнітне схилення, ° (схід «+», захід «−»)", 13f, GRAY)
        declLabel.setPadding(0, dp(14), 0, dp(2))
        val declInput = EditText(this)
        declInput.setTextColor(WHITE)
        declInput.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
        declInput.inputType = InputType.TYPE_CLASS_NUMBER or
            InputType.TYPE_NUMBER_FLAG_SIGNED or InputType.TYPE_NUMBER_FLAG_DECIMAL
        declInput.setText(fmt("%.1f", declination))
        declInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, a: Int) {}
            override fun onTextChanged(s: CharSequence?, st: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) {
                val v = s?.toString()?.replace(',', '.')?.toFloatOrNull() ?: return
                if (v < -90f || v > 90f) return
                declination = v
                getSharedPreferences("settings", MODE_PRIVATE)
                    .edit().putFloat("declination", v).apply()
                if (shownHeading >= 0) updateHeadingText(shownHeading.toFloat())
            }
        })
        comp.addView(declLabel)
        comp.addView(declInput)

        // Швидкість
        val spd = card(root, "Швидкість")
        tvSpeed = tv("0.0 км/год", 44f, WHITE, bold = true)
        tvSpeedMs = tv("0.00 м/с", 15f, GRAY)
        spd.addView(tvSpeed)
        spd.addView(tvSpeedMs)

        return scroll
    }

    private fun card(root: LinearLayout, title: String): LinearLayout {
        val c = LinearLayout(this)
        c.orientation = LinearLayout.VERTICAL
        c.setPadding(dp(16), dp(14), dp(16), dp(16))
        val bg = GradientDrawable()
        bg.setColor(CARD)
        bg.cornerRadius = dp(16).toFloat()
        c.background = bg
        val header = tv(title.uppercase(), 12f, GRAY, bold = true)
        header.setPadding(0, 0, 0, dp(8))
        c.addView(header)
        val lp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
        lp.bottomMargin = dp(12)
        root.addView(c, lp)
        return c
    }

    private fun tv(
        text: String,
        sp: Float,
        color: Int,
        bold: Boolean = false,
        mono: Boolean = false
    ): TextView {
        val t = TextView(this)
        t.text = text
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
        t.setTextColor(color)
        t.setTypeface(
            if (mono) Typeface.MONOSPACE else Typeface.DEFAULT,
            if (bold) Typeface.BOLD else Typeface.NORMAL
        )
        return t
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun fmt(format: String, vararg args: Any): String =
        String.format(Locale.US, format, *args)

    companion object {
        private const val DEFAULT_DECLINATION = 8f
        private val BG = 0xFF101418.toInt()
        private val CARD = 0xFF1B2128.toInt()
        private val WHITE = 0xFFFFFFFF.toInt()
        private val GRAY = 0xFF8A97A3.toInt()
        private val RED = 0xFFFF5252.toInt()
        private val AMBER = 0xFFFFB300.toInt()
        private val GREEN = 0xFF4CAF50.toInt()
    }
}
