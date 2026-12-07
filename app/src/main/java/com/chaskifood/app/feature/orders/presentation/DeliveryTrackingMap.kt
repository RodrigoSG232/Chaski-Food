package com.chaskifood.app.feature.orders.presentation

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.MotionEvent
import androidx.annotation.DrawableRes
import androidx.core.content.ContextCompat
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import com.chaskifood.app.R
import com.chaskifood.app.core.map.CHASKI_MAP_STYLE_URL
import com.chaskifood.app.core.map.rememberLifecycleMapView
import com.chaskifood.app.feature.orders.domain.BuyerMapPoint
import com.chaskifood.app.feature.orders.domain.BuyerTrackingPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.layers.FillLayer
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.Point
import org.maplibre.geojson.Polygon
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

private const val POINTS = "chaski-tracking-points"
private const val ACCURACY = "chaski-tracking-accuracy"

/** Kind of each marker; the color mapping mirrors the approved Pencil legend (HU23 / 01). */
internal enum class TrackingMarker(val color: String, @DrawableRes val icon: Int) {
    STORE("#171717", R.drawable.tracking_store),
    DESTINATION("#BC202A", R.drawable.tracking_destination),
    RIDER("#1565C0", R.drawable.tracking_rider),
    RIDER_STALE("#606975", R.drawable.tracking_rider),
}

/**
 * HU23 (D-A2): read-only delivery map. Store and destination come from the order snapshots, the rider only from a valid
 * Rider sample. No device location permission, no route and no invented movement. The camera frames the points once and
 * after an explicit [recenterRequest]; a user gesture stops automatic framing (V1–V4).
 */
@Composable
internal fun DeliveryTrackingMap(store: BuyerMapPoint?, destination: BuyerMapPoint?, rider: BuyerTrackingPosition?,
    riderStale: Boolean, recenterRequest: Int, modifier: Modifier, onFailure: (Boolean) -> Unit) {
    val failure by rememberUpdatedState(onFailure)
    var map by remember { mutableStateOf<MapLibreMap?>(null) }
    var style by remember { mutableStateOf<Style?>(null) }
    var userMoved by remember { mutableStateOf(false) }
    var gestureActive by remember { mutableStateOf(false) }
    val mapView: MapView = rememberLifecycleMapView()
    DisposableEffect(mapView) {
        var disposed = false
        val listener = MapView.OnDidFailLoadingMapListener { if (!disposed) failure(true) }
        mapView.addOnDidFailLoadingMapListener(listener)
        mapView.getMapAsync { native ->
            if (disposed) return@getMapAsync
            native.uiSettings.isAttributionEnabled = true
            native.uiSettings.isLogoEnabled = false
            native.uiSettings.isRotateGesturesEnabled = false
            native.uiSettings.isTiltGesturesEnabled = false
            native.addOnCameraMoveStartedListener { reason ->
                if (reason == MapLibreMap.OnCameraMoveStartedListener.REASON_API_GESTURE) userMoved = true
            }
            native.setStyle(Style.Builder().fromUri(CHASKI_MAP_STYLE_URL)) { loaded ->
                if (disposed) return@setStyle
                loaded.addSource(GeoJsonSource(ACCURACY))
                loaded.addSource(GeoJsonSource(POINTS))
                loaded.addLayer(FillLayer(ACCURACY, ACCURACY).withProperties(
                    PropertyFactory.fillColor(Expression.get("color")), PropertyFactory.fillOpacity(0.18f),
                    PropertyFactory.fillOutlineColor(Expression.get("color"))))
                TrackingMarker.entries.forEach { kind ->
                    val icon = requireNotNull(ContextCompat.getDrawable(mapView.context, kind.icon)).mutate()
                    icon.setTint(android.graphics.Color.parseColor(kind.color))
                    val size = (36 * mapView.resources.displayMetrics.density).toInt()
                    val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
                    val canvas = Canvas(bitmap)
                    val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
                    paint.color = android.graphics.Color.WHITE
                    canvas.drawCircle(size / 2f, size / 2f, size / 2f, paint)
                    val inset = size / 7
                    icon.setBounds(inset, inset, size - inset, size - inset)
                    icon.draw(canvas)
                    loaded.addImage(kind.name, bitmap)
                }
                loaded.addLayer(SymbolLayer(POINTS, POINTS).withProperties(
                    PropertyFactory.iconImage(Expression.get("kind")),
                    PropertyFactory.iconAllowOverlap(true), PropertyFactory.iconIgnorePlacement(true)))
                map = native; style = loaded; failure(false)
            }
        }
        onDispose { disposed = true; mapView.removeOnDidFailLoadingMapListener(listener) }
    }
    LaunchedEffect(style, store, destination, rider, riderStale) {
        val loaded = style ?: return@LaunchedEffect
        val riderKind = if (riderStale) TrackingMarker.RIDER_STALE else TrackingMarker.RIDER
        val points = listOfNotNull(store?.let { feature(it.longitude, it.latitude, TrackingMarker.STORE) },
            destination?.let { feature(it.longitude, it.latitude, TrackingMarker.DESTINATION) },
            rider?.let { feature(it.longitude, it.latitude, riderKind) })
        loaded.getSourceAs<GeoJsonSource>(POINTS)?.setGeoJson(FeatureCollection.fromFeatures(points))
        // The halo is a geographic circle (meters), not a fixed pixel radius; zero accuracy draws no halo.
        val halo = rider?.takeIf { it.accuracyMeters > 0.0 }?.let {
            Feature.fromGeometry(Polygon.fromLngLats(listOf(accuracyRing(it.latitude, it.longitude, it.accuracyMeters)
                .map { (lat, lng) -> Point.fromLngLat(lng, lat) }))).apply { addStringProperty("color", riderKind.color) }
        }
        loaded.getSourceAs<GeoJsonSource>(ACCURACY)?.setGeoJson(FeatureCollection.fromFeatures(listOfNotNull(halo)))
        if (!userMoved && !gestureActive) map?.let { frame(it, store, destination, rider) }
    }
    LaunchedEffect(recenterRequest) {
        if (recenterRequest == 0) return@LaunchedEffect
        map?.let { frame(it, store, destination, rider) }
    }
    AndroidView(factory = {
        mapView.apply {
            setOnTouchListener { view, event ->
                gestureActive = event.actionMasked != MotionEvent.ACTION_UP && event.actionMasked != MotionEvent.ACTION_CANCEL
                view.parent?.requestDisallowInterceptTouchEvent(gestureActive)
                false
            }
        }
    }, modifier = modifier)
}

private fun feature(longitude: Double, latitude: Double, kind: TrackingMarker) =
    Feature.fromGeometry(Point.fromLngLat(longitude, latitude)).apply {
        addStringProperty("kind", kind.name); addStringProperty("color", kind.color)
    }

/** Frames every available point; a single point is centered at street level. */
private fun frame(map: MapLibreMap, store: BuyerMapPoint?, destination: BuyerMapPoint?, rider: BuyerTrackingPosition?) {
    val points = listOfNotNull(store?.let { LatLng(it.latitude, it.longitude) },
        destination?.let { LatLng(it.latitude, it.longitude) }, rider?.let { LatLng(it.latitude, it.longitude) })
    when {
        points.isEmpty() -> Unit
        points.size == 1 -> map.moveCamera(CameraUpdateFactory.newLatLngZoom(points.single(), 15.0))
        else -> map.moveCamera(CameraUpdateFactory.newLatLngBounds(LatLngBounds.Builder().includes(points).build(), 96))
    }
}

private const val EARTH_RADIUS_METERS = 6_371_008.8

/**
 * Closed ring (lat, lng) at [meters] from the center on a sphere: the accuracy halo is geographic, so it grows and
 * shrinks with the map zoom instead of being a fixed pixel radius. Pure and unit-tested.
 */
internal fun accuracyRing(latitude: Double, longitude: Double, meters: Double, steps: Int = 48): List<Pair<Double, Double>> {
    require(meters > 0 && steps >= 8)
    val lat1 = Math.toRadians(latitude); val lng1 = Math.toRadians(longitude); val d = meters / EARTH_RADIUS_METERS
    val ring = (0 until steps).map { i ->
        val bearing = 2 * Math.PI * i / steps
        val lat2 = asin(sin(lat1) * cos(d) + cos(lat1) * sin(d) * cos(bearing))
        val lng2 = lng1 + atan2(sin(bearing) * sin(d) * cos(lat1), cos(d) - sin(lat1) * sin(lat2))
        Math.toDegrees(lat2) to Math.toDegrees(lng2)
    }
    return ring + ring.first()
}
