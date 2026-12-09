package com.example.ui.components

import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.LocalHospital
import androidx.compose.material.icons.rounded.MyLocation
import androidx.compose.material.icons.rounded.PersonPinCircle
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.data.AmbulanceStatus
import com.example.data.AssignedMission
import com.example.data.GeoUtils
import com.example.data.GpsCoordinate
import com.example.ui.theme.AmberInTrip
import com.example.ui.theme.AppleBlue
import com.example.ui.theme.AppleGlassBorder
import com.example.ui.theme.AppleGlassWhite
import com.example.ui.theme.AppleOffWhite
import com.example.ui.theme.CriticalRed
import com.example.ui.theme.EmeraldAvailable
import com.example.ui.theme.InkPrimary
import com.example.ui.theme.OfflineSlate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL
import java.util.Collections
import kotlin.math.PI
import kotlin.math.atan
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sinh
import kotlin.math.tan

private object MapTileCache {
    private val cache = object : LruCache<String, ImageBitmap>(180) {}
    private val inFlight = Collections.synchronizedSet(mutableSetOf<String>())

    fun get(key: String): ImageBitmap? = cache.get(key)

    suspend fun fetchTile(z: Int, x: Int, y: Int): ImageBitmap? {
        val key = "$z/$x/$y"
        cache.get(key)?.let { return it }
        if (!inFlight.add(key)) return null
        return try {
            withContext(Dispatchers.IO) {
                val primaryUrl =
                    "https://server.arcgisonline.com/ArcGIS/rest/services/World_Street_Map/MapServer/tile/$z/$y/$x"
                val fallbackUrl = "https://tile.openstreetmap.org/$z/$x/$y.png"

                val img = downloadBitmap(primaryUrl) ?: downloadBitmap(fallbackUrl)
                if (img != null) {
                    cache.put(key, img)
                }
                img
            }
        } catch (_: Exception) {
            null
        } finally {
            inFlight.remove(key)
        }
    }

    private fun downloadBitmap(urlString: String): ImageBitmap? {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(urlString).openConnection() as HttpURLConnection).apply {
                connectTimeout = 7000
                readTimeout = 7000
                instanceFollowRedirects = true
                setRequestProperty(
                    "User-Agent",
                    "PulseShield1990DriverAndroid/1.0"
                )
            }
            if (conn.responseCode == HttpURLConnection.HTTP_OK) {
                val bmp = conn.inputStream.use { BitmapFactory.decodeStream(it) }
                bmp?.asImageBitmap()
            } else {
                null
            }
        } catch (_: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }
}

private fun latLngToWorldPx(
    lat: Double,
    lng: Double,
    zoom: Float,
    tileBasePx: Double
): Pair<Double, Double> {
    val scale = tileBasePx * 2.0.pow(zoom.toDouble())
    val x = (lng + 180.0) / 360.0 * scale
    val latRad = Math.toRadians(lat.coerceIn(-85.05, 85.05))
    val y = (1.0 - ln(tan(latRad) + 1.0 / cos(latRad)) / PI) / 2.0 * scale
    return x to y
}

private fun worldPxToLatLng(
    x: Double,
    y: Double,
    zoom: Float,
    tileBasePx: Double
): GpsCoordinate {
    val scale = tileBasePx * 2.0.pow(zoom.toDouble())
    val lng = x / scale * 360.0 - 180.0
    val n = PI - 2.0 * PI * y / scale
    val lat = Math.toDegrees(atan(sinh(n)))
    return GpsCoordinate(lat = lat.coerceIn(-85.0, 85.0), lng = lng.coerceIn(-180.0, 180.0))
}

@Composable
fun CartoLightMap(
    unitId: String,
    ambulanceStatus: AmbulanceStatus,
    ambulanceGps: GpsCoordinate?,
    assignedMission: AssignedMission?,
    focusTarget: GpsCoordinate?,
    onFocusConsumed: () -> Unit,
    isSimulatedGpsMode: Boolean,
    onMapTap: (GpsCoordinate) -> Unit,
    controlsBottomPaddingDp: Int,
    modifier: Modifier = Modifier
) {
    val density = LocalDensity.current
    val tileBasePx = remember(density.density) {
        256.0 * density.density.coerceIn(1.5f, 2.5f)
    }
    val currentTileBasePx by rememberUpdatedState(tileBasePx)
    val currentOnMapTap by rememberUpdatedState(onMapTap)
    val currentIsSimMode by rememberUpdatedState(isSimulatedGpsMode)

    var centerLat by remember { mutableDoubleStateOf(ambulanceGps?.lat ?: 7.8731) }
    var centerLng by remember { mutableDoubleStateOf(ambulanceGps?.lng ?: 80.7718) }
    var zoom by remember { mutableFloatStateOf(if (ambulanceGps != null) 15.0f else 8.0f) }
    var tileRevision by remember { mutableIntStateOf(0) }

    LaunchedEffect(focusTarget) {
        if (focusTarget != null) {
            centerLat = focusTarget.lat
            centerLng = focusTarget.lng
            if (zoom < 14.5f) {
                zoom = 15.2f
            }
            onFocusConsumed()
        }
    }

    // Smoothly frame both ambulance and patient when a new mission arrives or its real coords resolve
    LaunchedEffect(assignedMission?.patientId, assignedMission?.hasExplicitCoords, assignedMission?.lat, assignedMission?.lng) {
        if (assignedMission != null) {
            if (ambulanceGps != null) {
                centerLat = (ambulanceGps.lat + assignedMission.lat) / 2.0
                centerLng = (ambulanceGps.lng + assignedMission.lng) / 2.0
                val distKm = GeoUtils.haversineKm(ambulanceGps, assignedMission.gps)
                zoom = when {
                    distKm < 1.5 -> 14.5f
                    distKm < 5.0 -> 13.2f
                    distKm < 15.0 -> 12.0f
                    else -> 10.6f
                }
            } else {
                centerLat = assignedMission.lat
                centerLng = assignedMission.lng
                zoom = 14.2f
            }
        }
    }

    val pulseTransition = rememberInfiniteTransition(label = "patient_pulse")
    val pulseRadius by pulseTransition.animateFloat(
        initialValue = 16f,
        targetValue = 44f,
        animationSpec = infiniteRepeatable(
            animation = tween(1250, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "pulse_radius"
    )
    val pulseAlpha by pulseTransition.animateFloat(
        initialValue = 0.58f,
        targetValue = 0.0f,
        animationSpec = infiniteRepeatable(
            animation = tween(1250, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "pulse_alpha"
    )

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .background(AppleOffWhite)
    ) {
        val widthPx = with(density) { maxWidth.toPx() }
        val heightPx = with(density) { maxHeight.toPx() }
        val currentWidthPx by rememberUpdatedState(widthPx)
        val currentHeightPx by rememberUpdatedState(heightPx)

        val intZoom = zoom.roundToInt().coerceIn(4, 17)
        val tileScale = 2.0.pow((zoom - intZoom).toDouble())
        val tileDrawPx = (tileBasePx * tileScale).toFloat()
        val (centerWorldX, centerWorldY) = latLngToWorldPx(centerLat, centerLng, zoom, tileBasePx)

        val tilesPerAxis = 1 shl intZoom
        val minTileX = floor((centerWorldX - widthPx / 2.0) / tileDrawPx).toInt() - 1
        val maxTileX = floor((centerWorldX + widthPx / 2.0) / tileDrawPx).toInt() + 1
        val minTileY = floor((centerWorldY - heightPx / 2.0) / tileDrawPx).toInt().coerceAtLeast(0)
        val maxTileY = floor((centerWorldY + heightPx / 2.0) / tileDrawPx).toInt()
            .coerceAtMost(tilesPerAxis - 1)

        LaunchedEffect(intZoom, minTileX, maxTileX, minTileY, maxTileY) {
            for (tx in minTileX..maxTileX) {
                val wrappedX = ((tx % tilesPerAxis) + tilesPerAxis) % tilesPerAxis
                for (ty in minTileY..maxTileY) {
                    val key = "$intZoom/$wrappedX/$ty"
                    if (MapTileCache.get(key) == null) {
                        launch {
                            val loaded = MapTileCache.fetchTile(intZoom, wrappedX, ty)
                            if (loaded != null) {
                                tileRevision += 1
                            }
                        }
                    }
                }
            }
        }

        // Interactive Map Gesture Surface (Pan, Pinch-Zoom, and Tap-to-Move in Simulated GPS Mode)
        Canvas(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(Unit) {
                    detectTransformGestures { _, pan, gestureZoom, _ ->
                        val newZoom = (zoom + (gestureZoom - 1f) * 2.2f).coerceIn(4.0f, 17.0f)
                        val (cx, cy) = latLngToWorldPx(centerLat, centerLng, zoom, currentTileBasePx)
                        val nextCoord = worldPxToLatLng(cx - pan.x, cy - pan.y, zoom, currentTileBasePx)
                        centerLat = nextCoord.lat
                        centerLng = nextCoord.lng
                        zoom = newZoom
                    }
                }
                .pointerInput(Unit) {
                    detectTapGestures { tapOffset ->
                        if (currentIsSimMode) {
                            val (cx, cy) = latLngToWorldPx(centerLat, centerLng, zoom, currentTileBasePx)
                            val worldTapX = cx + (tapOffset.x - currentWidthPx / 2.0)
                            val worldTapY = cy + (tapOffset.y - currentHeightPx / 2.0)
                            val coord = worldPxToLatLng(worldTapX, worldTapY, zoom, currentTileBasePx)
                            currentOnMapTap(coord)
                        }
                    }
                }
                .testTag("driver_map_canvas")
        ) {
            val rev = tileRevision
            if (rev >= 0) {
                val gridStep = 64.dp.toPx()
                var gx = (-(centerWorldX % gridStep)).toFloat()
                while (gx < size.width) {
                    drawLine(
                        color = Color(0xFFE4E6EB),
                        start = Offset(gx, 0f),
                        end = Offset(gx, size.height),
                        strokeWidth = 1f
                    )
                    gx += gridStep
                }
                var gy = (-(centerWorldY % gridStep)).toFloat()
                while (gy < size.height) {
                    drawLine(
                        color = Color(0xFFE4E6EB),
                        start = Offset(0f, gy),
                        end = Offset(size.width, gy),
                        strokeWidth = 1f
                    )
                    gy += gridStep
                }

                // Cached Street Map Tiles
                val drawSizeInt = (tileDrawPx + 1.5f).roundToInt()
                for (tx in minTileX..maxTileX) {
                    val wrappedX = ((tx % tilesPerAxis) + tilesPerAxis) % tilesPerAxis
                    val screenX = (tx * tileDrawPx - centerWorldX + widthPx / 2.0).roundToInt()
                    for (ty in minTileY..maxTileY) {
                        val tile = MapTileCache.get("$intZoom/$wrappedX/$ty") ?: continue
                        val screenY = (ty * tileDrawPx - centerWorldY + heightPx / 2.0).roundToInt()
                        drawImage(
                            image = tile,
                            dstOffset = IntOffset(screenX, screenY),
                            dstSize = IntSize(drawSizeInt, drawSizeInt)
                        )
                    }
                }

                // Connecting Route Polyline & Patient Radar Halo during Active Mission
                if (assignedMission != null) {
                    val (tx, ty) = latLngToWorldPx(assignedMission.lat, assignedMission.lng, zoom, tileBasePx)
                    val p2 = Offset(
                        (tx - centerWorldX + widthPx / 2.0).toFloat(),
                        (ty - centerWorldY + heightPx / 2.0).toFloat()
                    )
                    if (ambulanceGps != null) {
                        val (fx, fy) = latLngToWorldPx(ambulanceGps.lat, ambulanceGps.lng, zoom, tileBasePx)
                        val p1 = Offset(
                            (fx - centerWorldX + widthPx / 2.0).toFloat(),
                            (fy - centerWorldY + heightPx / 2.0).toFloat()
                        )
                        drawLine(
                            color = AppleBlue.copy(alpha = 0.24f),
                            start = p1,
                            end = p2,
                            strokeWidth = 14f,
                            cap = StrokeCap.Round
                        )
                        drawLine(
                            color = AppleBlue,
                            start = p1,
                            end = p2,
                            strokeWidth = 6f,
                            cap = StrokeCap.Round,
                            pathEffect = PathEffect.dashPathEffect(floatArrayOf(20f, 12f), 0f)
                        )
                    }

                    // Pulsing Red halo around patient location
                    if (p2.x in -100f..(size.width + 100f) && p2.y in -100f..(size.height + 100f)) {
                        drawCircle(
                            color = CriticalRed.copy(alpha = pulseAlpha),
                            radius = pulseRadius.dp.toPx(),
                            center = p2
                        )
                    }
                }
            }
        }

        // Driver's Own Live Ambulance Pill Marker (rendered once real GPS or explicit Sim GPS is available)
        if (ambulanceGps != null) {
            val (ax, ay) = latLngToWorldPx(ambulanceGps.lat, ambulanceGps.lng, zoom, tileBasePx)
            val sx = (ax - centerWorldX + widthPx / 2.0).toFloat()
            val sy = (ay - centerWorldY + heightPx / 2.0).toFloat()
            if (sx in -140f..(widthPx + 140f) && sy in -140f..(heightPx + 140f)) {
                val pinColor = when (ambulanceStatus) {
                    AmbulanceStatus.FREE -> EmeraldAvailable
                    AmbulanceStatus.IN_TRIP -> AmberInTrip
                    AmbulanceStatus.OFFLINE -> OfflineSlate
                }
                Box(
                    modifier = Modifier.offset {
                        IntOffset(
                            x = (sx - 52.dp.toPx()).roundToInt(),
                            y = (sy - 20.dp.toPx()).roundToInt()
                        )
                    }
                ) {
                    Surface(
                        shape = RoundedCornerShape(50),
                        color = pinColor,
                        border = BorderStroke(2.5.dp, Color.White),
                        shadowElevation = 10.dp,
                        modifier = Modifier.testTag("map_pin_my_ambulance")
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.LocalHospital,
                                contentDescription = "Ambulance $unitId",
                                tint = Color.White,
                                modifier = Modifier.size(15.dp)
                            )
                            Text(
                                text = unitId,
                                style = MaterialTheme.typography.labelMedium.copy(
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 12.sp
                                ),
                                color = Color.White
                            )
                        }
                    }
                }
            }
        }

        // Active Mission Pulsing Red Patient Pin with "PATIENT" Pill
        if (assignedMission != null) {
            val (px, py) = latLngToWorldPx(assignedMission.lat, assignedMission.lng, zoom, tileBasePx)
            val sx = (px - centerWorldX + widthPx / 2.0).toFloat()
            val sy = (py - centerWorldY + heightPx / 2.0).toFloat()
            if (sx in -140f..(widthPx + 140f) && sy in -140f..(heightPx + 140f)) {
                Box(
                    modifier = Modifier.offset {
                        IntOffset(
                            x = (sx - 48.dp.toPx()).roundToInt(),
                            y = (sy - 22.dp.toPx()).roundToInt()
                        )
                    }
                ) {
                    Surface(
                        shape = RoundedCornerShape(50),
                        color = CriticalRed,
                        border = BorderStroke(2.5.dp, Color.White),
                        shadowElevation = 12.dp,
                        modifier = Modifier.testTag("map_pin_patient")
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.PersonPinCircle,
                                contentDescription = assignedMission.patientName,
                                tint = Color.White,
                                modifier = Modifier.size(16.dp)
                            )
                            Text(
                                text = stringResource(R.string.label_patient_pin),
                                style = MaterialTheme.typography.labelMedium.copy(
                                    fontWeight = FontWeight.ExtraBold,
                                    fontSize = 11.sp
                                ),
                                color = Color.White
                            )
                        }
                    }
                }
            }
        }

        // Right-edge Floating Glass Zoom & Recenter Controls
        Column(
            verticalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(end = 14.dp, bottom = controlsBottomPaddingDp.dp)
        ) {
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = AppleGlassWhite,
                border = BorderStroke(1.dp, AppleGlassBorder),
                modifier = Modifier.shadow(8.dp, RoundedCornerShape(18.dp))
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    IconButton(
                        onClick = { zoom = (zoom + 0.8f).coerceAtMost(17.0f) },
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("map_zoom_in")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Add,
                            contentDescription = "Zoom in",
                            tint = InkPrimary
                        )
                    }
                    IconButton(
                        onClick = { zoom = (zoom - 0.8f).coerceAtLeast(4.0f) },
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("map_zoom_out")
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Remove,
                            contentDescription = "Zoom out",
                            tint = InkPrimary
                        )
                    }
                }
            }

            Surface(
                shape = CircleShape,
                color = AppleGlassWhite,
                border = BorderStroke(1.dp, AppleGlassBorder),
                modifier = Modifier.shadow(8.dp, CircleShape)
            ) {
                IconButton(
                    onClick = {
                        if (ambulanceGps != null) {
                            centerLat = ambulanceGps.lat
                            centerLng = ambulanceGps.lng
                            zoom = 15.2f
                        }
                    },
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("map_recenter")
                ) {
                    Icon(
                        imageVector = Icons.Rounded.MyLocation,
                        contentDescription = "Recenter on my location",
                        tint = AppleBlue
                    )
                }
            }
        }
    }
}
