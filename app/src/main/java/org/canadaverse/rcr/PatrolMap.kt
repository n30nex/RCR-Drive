package org.canadaverse.rcr

import android.content.Context
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import org.maplibre.android.maps.*
import org.maplibre.android.camera.*
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.android.gestures.MoveGestureDetector
import org.maplibre.geojson.*
import java.io.File

private fun Geo.P.ll()=LatLng(lat,lon)
private fun Geo.P.xy()=Point.fromLngLat(lon,lat)
private fun Geo.P.feature()=Feature.fromGeometry(xy())
private fun Feature.text(k:String,v:String)=apply { addStringProperty(k,v) }
private fun Style.send(id:String, features:List<Feature>) {
    getSourceAs<GeoJsonSource>(id)?.setGeoJson(FeatureCollection.fromFeatures(features))
}
private fun polygon(id:Int): Feature {
    val y=Geo.south(id);val x=Geo.west(id)
    fun at(dx:Double,dy:Double)=Point.fromLngLat(x+dx,y+dy)
    return Feature.fromGeometry(Polygon.fromLngLats(listOf(listOf(at(0.0,0.0),at(.02,0.0),at(.02,.02),at(0.0,.02),at(0.0,0.0)))))
}
private fun teamColor(name:String?)=when(name){
    Game.RCR->"#cafa25"
    null->"#7e8a9b"
    else->"#be72ff"
}
private const val SKY="#44deff"
private const val LIME="#cafa25"
class PatrolMap(context: Context,region: Region) {
    private val dp=context.resources.displayMetrics.density
    val view=MapView(context,MapLibreMapOptions.createFromAttributes(context).textureMode(true))
    private var map:MapLibreMap?=null
    private var style:Style?=null
    private var current=Session.state
    private var lastCam=-1L
    private var lastPosition:Geo.P?=null
    private var lastDrawTime=0L
    private var lastPan=0L
    private var lastGrid:LatLngBounds?=null
    private var routeLine:List<Point> = emptyList()
    private var lengths=DoubleArray(0)
    private var prevProgress=-1
    private var disposed=false
    private val tripPage get()=current.page==Page.DRIVE
    private val plan get()=current.page==Page.MAP

    init {
        view.onCreate(null)
        val json=context.assets.open("style.json").bufferedReader().use{it.readText()}
            .replace("__MAP__",File(region.folder,"roads.pmtiles").absolutePath)
        view.addOnDidFailLoadingMapListener { if(!disposed) Session.message("Map unavailable. Reopen the app to try again.") }
        view.getMapAsync { m->
            if(disposed)return@getMapAsync
            map=m
            m.uiSettings.apply {
                isRotateGesturesEnabled=false;isTiltGesturesEnabled=false
                isCompassEnabled=false;isAttributionEnabled=false;isLogoEnabled=false
            }
            m.setMinZoomPreference(8.2);m.setMaxZoomPreference(18.0)
            m.setLatLngBoundsForCameraTarget(LatLngBounds.from(43.82,-79.55,42.79,-81.0))
            m.addOnMapClickListener { p-> Session.mapTap(Geo.P(p.latitude,p.longitude)); true }
            m.addOnCameraIdleListener { if(!disposed) drawGrid(false) }
            m.addOnMoveListener(object:MapLibreMap.OnMoveListener{
                override fun onMoveBegin(d:MoveGestureDetector) { if(tripPage) Session.change{it.copy(follow=false)} }
                override fun onMove(d:MoveGestureDetector) = Unit
                override fun onMoveEnd(d:MoveGestureDetector) = Unit
            })
            val styleBuilder=Style.Builder().fromJson(json)
            context.getDrawable(R.drawable.ic_navigation2)?.let{styleBuilder.withImage("pointer",it)}
            context.getDrawable(R.drawable.ic_chevronright)?.mutate()?.let{
                it.setTint(android.graphics.Color.rgb(7,42,54))
                styleBuilder.withImage("direction",it)
            }
            m.setStyle(styleBuilder) { loaded->
                if(!disposed) {
                    style=loaded
                    view.post { if(!disposed) redraw(true) }
                }
            }
        }
    }

    fun update(s:DriveState){
        val old=current
        current=s
        if(style==null || disposed)return
        if(old.page!=s.page || old.selected!==s.selected || old.showOwners!=s.showOwners ||
            old.showChanges!=s.showChanges || old.targets!=s.targets || old.board!==s.board ||
            old.start!=s.start || old.end!=s.end || old.frame?.visited!=s.frame?.visited) {
            redraw(false)
        } else {
            if(old.camera!=s.camera) camera()
            if(old.frame!=s.frame || old.follow!=s.follow) updateLocation()
        }
    }
    private fun redraw(initial:Boolean){
        if(initial || lastCam!=(current.camera?.serial?:0L)) camera(initial)
        val style=style?:return
        val grid=ArrayList<Feature>();val markers=ArrayList<Feature>()
        val order=current.selected?.order?:current.targets
        order.forEachIndexed { i,key->
            val done=current.frame?.visited?.contains(key)==true
            val border=if(done)SKY else LIME
            val fill=if(done)SKY else teamColor(current.board?.owners?.get(key)?.name)
            grid.add(polygon(key).text("color",fill).text("border",border).apply { addNumberProperty("fill",if(tripPage).08 else .28) })
            val pos=Geo.center(key)
            val at=Geo.P(pos.lat+.0035,pos.lon)
            markers.add(at.feature().text("color",border).text("n",(i+1).toString()))
        }
        style.send("cells",grid);style.send("badges",markers)
        val trip=current.selected?.trip
        routeLine=trip?.line?.map{it.xy()}?:emptyList()
        lengths=DoubleArray(routeLine.size)
        if(trip!=null) for(i in 1 until lengths.size)lengths[i]=lengths[i-1]+trip.line[i-1].distance(trip.line[i])
        prevProgress=-1
        lastPosition=null
        style.send("track",if(routeLine.isEmpty()) emptyList() else listOf(Feature.fromGeometry(LineString.fromLngLats(routeLine))))
        style.send("driven",emptyList())
        style.send("pin",listOfNotNull(current.end?.at?.feature()))
        drawGrid(true)
        updateLocation()
    }

    private fun drawGrid(force:Boolean){
        val m=map?:return
        val s=style?:return
        val b=m.projection.visibleRegion.latLngBounds
        if(!force && b==lastGrid)return
        lastGrid=b
        val tiles=ArrayList<Feature>();val labels=ArrayList<Feature>()
        val board=current.board
        if(!current.showOwners || tripPage || board==null) {
            s.send("grid",tiles);s.send("marks",labels);return
        }
        val pad=if(m.cameraPosition.zoom<10).2 else .055
        val y0=kotlin.math.floor((b.latitudeSouth-pad)*50).toInt().coerceAtLeast(2139)
        val y1=kotlin.math.ceil((b.latitudeNorth+pad)*50).toInt().coerceAtMost(2191)
        val x0=kotlin.math.floor((b.longitudeWest-pad)*50).toInt().coerceAtLeast(-4050)
        val x1=kotlin.math.ceil((b.longitudeEast+pad)*50).toInt().coerceAtMost(-3978)
        for(y in y0..y1) for(x in x0..x1) {
            val k=Geo.keyFromIndices(y,x)
            if(k in current.targets)continue
            val team=board.owners[k]?.name
            if(team==null && (m.cameraPosition.zoom<10.1 || current.region?.roads?.points(k).isNullOrEmpty())) continue
            val color=teamColor(team)
            tiles.add(polygon(k).text("color",color).apply{addNumberProperty("fill",if(team==null)0.0 else if(plan).145 else .06)})
            if(plan && team!=null && m.cameraPosition.zoom>=11) {
                val label=if(team==Game.RCR)"RCR" else team.take(14)
                val prefix=when{
                    !current.showChanges->""
                    k in board.gains->"+ "
                    k in board.losses->"- "
                    else->""
                }
                labels.add(Geo.center(k).feature().text("color",color).text("owner",prefix+label))
            }
        }
        s.send("grid",tiles);s.send("marks",labels)
    }
    private fun camera(initial:Boolean=false){
        val m=map?:return
        val c=current.camera
        val points=c?.points?:listOf(current.start.at)
        lastCam=c?.serial?:0
        val goal=if(points.size==1||points.all{it.distance(points[0])<30})
            CameraUpdateFactory.newLatLngZoom(points[0].ll(),c?.zoom?:12.25)
        else CameraUpdateFactory.newLatLngBounds(LatLngBounds.Builder().includes(points.map{it.ll()}).build(),
            (18*dp).toInt(),((if(plan)68 else 26)*dp).toInt(),
            (67*dp).toInt(),((if(plan)42 else 28)*dp).toInt())
        if(initial || tripPage)m.moveCamera(goal) else m.easeCamera(goal,300)
    }
    fun zoom(inward:Boolean){map?.easeCamera(if(inward)CameraUpdateFactory.zoomIn() else CameraUpdateFactory.zoomOut(),220)}
    private fun updateLocation(){
        val s=style?:return
        val m=map?:return
        val f=current.frame
        val here=if(tripPage) f?.position?:current.trip?.trip?.line?.first()?:current.start.at else current.start.at
        if(lastPosition!=here) {
            val loc=here.feature()
            if(tripPage && f!=null && !f.offRoute && routeLine.isNotEmpty()) {
                val ahead=lengths.binarySearch(f.along+18).let { if(it<0) -it-1 else it }.coerceAtMost(routeLine.lastIndex)
                val p=current.trip?.trip?.line?.getOrNull(ahead)
                if(p!=null && here.distance(p)>2)loc.addNumberProperty("heading",here.bearing(p))
            }
            s.send("here",listOf(loc))
            lastPosition=here
        }
        val now=android.os.SystemClock.elapsedRealtime()
        if(tripPage && current.follow && now-lastPan>300) {
            m.easeCamera(CameraUpdateFactory.newLatLng(here.ll()),if(current.simulation)340 else 500)
            lastPan=now
        }
        if(tripPage && f!=null && lengths.isNotEmpty() && now-lastDrawTime>600) {
            val idx=lengths.binarySearch(f.along).let{if(it<0) -it-1 else it}.coerceIn(1,routeLine.size)
            if(idx>1&&prevProgress!=idx) s.send("driven",listOf(Feature.fromGeometry(LineString.fromLngLats(routeLine.subList(0,idx)))))
            prevProgress=idx
            lastDrawTime=now
        }
    }
    fun refit(){
        if(disposed || tripPage || current.camera==null) return
        // A preview changes the available map height after the state transition.
        if(current.camera!!.points.size>1)camera(true)
    }
    fun dispose() { disposed=true; view.onDestroy() }
}

@Composable
fun NativeMap(map:PatrolMap, s:DriveState, modifier:Modifier){
    val lifecycle=LocalLifecycleOwner.current.lifecycle
    DisposableEffect(map,lifecycle){
        val observer=LifecycleEventObserver { _,event-> when(event) {
            Lifecycle.Event.ON_START->map.view.onStart()
            Lifecycle.Event.ON_RESUME->map.view.onResume()
            Lifecycle.Event.ON_PAUSE->map.view.onPause()
            Lifecycle.Event.ON_STOP->map.view.onStop()
            else->Unit
        } }
        lifecycle.addObserver(observer)
        onDispose{
            lifecycle.removeObserver(observer)
            if(lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))map.view.onPause()
            if(lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED))map.view.onStop()
            map.dispose()
        }
    }
    AndroidView(factory={map.view},modifier=modifier.onSizeChanged{
        map.view.post { map.refit() }
    },update={map.update(s)})
}
