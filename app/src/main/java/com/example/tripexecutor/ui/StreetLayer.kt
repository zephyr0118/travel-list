package com.example.tripexecutor.ui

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

/** The Compose overlay and the native renderer share one Web Mercator camera.
 * Native zoom 0 spans 512 logical pixels. The overlay uses 256. */
@Composable internal fun StreetLayer(center:GeoPoint,zoom:Float,dark:Boolean=false){
    val context=LocalContext.current
    val lifecycle=LocalLifecycleOwner.current.lifecycle
    var ready by remember{mutableStateOf(false)}
    var lastCamera by remember{mutableStateOf<CameraPosition?>(null)}
    var map by remember{mutableStateOf<MapLibreMap?>(null)}
    val view=remember(context){
        MapLibre.getInstance(context.applicationContext)
        val options=MapLibreMapOptions.createFromAttributes(context).textureMode(true)
            .compassEnabled(false).rotateGesturesEnabled(false).tiltGesturesEnabled(false)
            .scrollGesturesEnabled(false).zoomGesturesEnabled(false)
        MapView(context,options).also { v->
            v.onCreate(null)
            v.addOnDidFailLoadingMapListener {ready=false}
            v.addOnDidFinishRenderingMapListener {complete->
                if(complete && !ready && v.width>0 && v.height>0 && map!=null){
                    // A loaded style can still have zero tiles on a slow network.
                    // Keep OSM visible until the renderer has actual vector features.
                    val area=android.graphics.RectF(0f,0f,v.width.toFloat(),v.height.toFloat())
                    ready=runCatching{map?.queryRenderedFeatures(area)?.isNotEmpty()==true}.getOrDefault(false)
                }
            }
            v.getMapAsync{m->
                map=m
                m.setStyle("https://tiles.openfreemap.org/styles/"+if(dark)"dark" else "positron"){
                    it.layers.filterIsInstance<org.maplibre.android.style.layers.SymbolLayer>().forEach{layer->
                        if(layer.textField.value!=null || layer.textField.expression!=null) {
                            val e=org.maplibre.android.style.expressions.Expression.coalesce(
                                org.maplibre.android.style.expressions.Expression.get("name:zh"),
                                org.maplibre.android.style.expressions.Expression.get("name"),
                                org.maplibre.android.style.expressions.Expression.get("name:latin"))
                            layer.setProperties(org.maplibre.android.style.layers.PropertyFactory.textField(e))
                        }
                    }
                }
            }
        }
    }
    DisposableEffect(lifecycle,view){
        val observer=LifecycleEventObserver{_,event->
            when(event){
                Lifecycle.Event.ON_START->view.onStart()
                Lifecycle.Event.ON_RESUME->view.onResume()
                Lifecycle.Event.ON_PAUSE->view.onPause()
                Lifecycle.Event.ON_STOP->view.onStop()
                else->Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose{
            lifecycle.removeObserver(observer)
            if(lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))view.onPause()
            if(lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED))view.onStop()
            view.onDestroy()
        }
    }
    AndroidView(factory={view},modifier=Modifier.fillMaxSize().graphicsLayer{alpha=if(ready)1f else 0f}){
        map?.let{m->
            val camera=CameraPosition.Builder().target(LatLng(center.latitude,center.longitude)).zoom(zoom.toDouble()-1).build()
            if(lastCamera!=camera){
                ready=false
                lastCamera=camera
                m.cameraPosition=camera
            }
        }
    }
}
