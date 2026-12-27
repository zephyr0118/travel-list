package com.example.tripexecutor.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.example.tripexecutor.provider.GeoPoint
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.*
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.*

/** Preserve road shields, zoom rules, textures and attribution. This changes the
 * palette only for the documented Positron layer IDs, leaving dark mode intact. */
private fun Style.travelPalette(dark: Boolean) {
    val name = Expression.coalesce(Expression.get("name:zh"), Expression.get("name:zh-Hans"),
        Expression.get("name"), Expression.get("name:latin"))
    for (layer in layers) {
        val id = layer.id
        if (layer is SymbolLayer && !id.contains("shield") &&
            (layer.textField.value != null || layer.textField.expression != null)) {
            layer.setProperties(PropertyFactory.textField(name))
        }
        if (dark) continue
        when (layer) {
            is BackgroundLayer -> layer.setProperties(PropertyFactory.backgroundColor("#f6f6f6"))
            is FillLayer -> {
                val color = when (id) {
                    "park", "landcover_wood" -> "#c7efc2"
                    "water" -> "#c0ecff"
                    "landuse_residential" -> "#f6f6f6"
                    "building" -> "#eeeeee"
                    else -> continue
                }
                layer.setProperties(PropertyFactory.fillColor(color))
            }
            is LineLayer -> {
                val color = when {
                    id == "waterway" -> "#c0ecff"
                    id == "highway_minor" || id == "highway_path" -> "#ffffff"
                    id.startsWith("highway_") && id.endsWith("_casing") -> "#deebfa"
                    id.startsWith("highway_") && id.endsWith("_inner") -> "#ffffff"
                    else -> continue
                }
                layer.setProperties(PropertyFactory.lineColor(color))
            }
        }
    }
}

private class NativeState(var camera: CameraPosition? = null, var alive: Boolean = true)

/** A fully parsed map style still has no streets when its tile requests fail.
 * Avoid repeatedly materialising a full dense viewport of native features. */
private fun MapLibreMap.hasVisibleStreetData(view: MapView): Boolean {
    val width = view.width.toFloat()
    val height = view.height.toFloat()
    if (width <= 0 || height <= 0) return false
    val box = android.graphics.RectF()
    for ((x, y) in listOf(.5f to .5f, .24f to .31f, .76f to .69f)) {
        box.set((x - .11f) * width, (y - .11f) * height, (x + .11f) * width, (y + .11f) * height)
        if (queryRenderedFeatures(box).isNotEmpty()) return true
    }
    return false
}

/** Native zoom 0 spans 512 logical pixels, the Compose overlay uses 256.
 * Only create the native view after the online-street opt in. */
@Composable internal fun StreetLayer(
    center: GeoPoint, zoom: Float, dark: Boolean, aligned: Boolean, onAvailability: (Boolean) -> Unit,
) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var ready by remember { mutableStateOf(false) }
    var map by remember { mutableStateOf<MapLibreMap?>(null) }
    val native = remember(context, dark) { NativeState() }
    val report by rememberUpdatedState(onAvailability)
    LaunchedEffect(ready) { report(ready) }
    val view = remember(context, dark) {
        try {
            MapLibre.getInstance(context.applicationContext)
            // The overlay provides the source links. One gesture handler for
            // both renderers avoids a native double tap stealing a marker tap.
            val options = MapLibreMapOptions.createFromAttributes(context).textureMode(true)
                .compassEnabled(false).rotateGesturesEnabled(false).tiltGesturesEnabled(false)
                .scrollGesturesEnabled(false).zoomGesturesEnabled(false)
                .logoEnabled(false).attributionEnabled(false)
            MapView(context, options).also { v ->
                v.onCreate(null)
                v.addOnDidFailLoadingMapListener { if (native.alive) ready = false }
                v.addOnDidFinishRenderingMapListener { complete ->
                    if (native.alive && complete && !ready && v.width > 0 && v.height > 0 && map != null) {
                        // A loaded style can still have zero tiles on a slow network.
                        ready = runCatching { map?.hasVisibleStreetData(v) == true }.getOrDefault(false)
                    }
                }
                v.getMapAsync { m ->
                    if (!native.alive) return@getMapAsync
                    map = m
                    m.setStyle("https://tiles.openfreemap.org/styles/" + if (dark) "dark" else "positron") {
                        if (native.alive) runCatching { it.travelPalette(dark) }
                    }
                }
            }
        } catch (_: RuntimeException) { null }
        catch (_: UnsatisfiedLinkError) { null }
    } ?: return
    DisposableEffect(lifecycle, view) {
        native.alive = true
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> view.onStart()
                Lifecycle.Event.ON_RESUME -> view.onResume()
                Lifecycle.Event.ON_PAUSE -> view.onPause()
                Lifecycle.Event.ON_STOP -> view.onStop()
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose {
            native.alive = false
            report(false)
            lifecycle.removeObserver(observer)
            if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) view.onPause()
            if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) view.onStop()
            view.onDestroy()
        }
    }
    LaunchedEffect(map, center, zoom) {
        val m = map ?: return@LaunchedEffect
        // A disconnected map can finish rendering an empty neighbouring area
        // without emitting an explicit error. Restore the offline layer there.
        kotlinx.coroutines.delay(740)
        if (native.alive) ready = runCatching { m.hasVisibleStreetData(view) }.getOrDefault(false)
    }
    val opacity by animateFloatAsState(if (ready) 1f else 0f, tween(125), label = "街道图")
    // A cached low-zoom backdrop and the requested street camera can
    // differ while disconnected. Never draw tiles under misaligned markers.
    AndroidView(factory = { view }, modifier = Modifier.fillMaxSize().graphicsLayer {
        alpha = if (aligned) opacity else 0f
    }) {
        map?.let { m ->
            val camera = CameraPosition.Builder().target(LatLng(center.latitude, center.longitude))
                .zoom(zoom.toDouble() - 1).build()
            if (native.camera != camera) {
                // The native renderer reprojects its own cache during movement.
                // Keep it visible until a real loading failure, avoiding flashes.
                native.camera = camera
                m.cameraPosition = camera
            }
        }
    }
}
