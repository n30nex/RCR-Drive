package org.canadaverse.rcr

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.location.*
import android.os.*
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.SystemBarStyle
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.*
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.*
import org.maplibre.android.MapLibre

class MainActivity:ComponentActivity() {
    private val locations by lazy { getSystemService(LocationManager::class.java) }
    private var waiting:LocationListener?=null
    private var timeout:Job?=null
    private var recording=false
    private var requestDrive=false
    private var locating by mutableStateOf(false)
    private val permissions=registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if(precise()) locate(requestDrive) else Session.message("Precise location is off. Map planning and rehearsal are available.")
    }
    private val notifyPermission=registerForActivityResult(ActivityResultContracts.RequestPermission()) { startGuidance() }

    override fun onCreate(savedInstanceState:Bundle?) {
        super.onCreate(savedInstanceState)
        val dark=SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        enableEdgeToEdge(statusBarStyle=dark,navigationBarStyle=dark)
        if(Build.VERSION.SDK_INT>=33) setRecentsScreenshotEnabled(false)
        MapLibre.getInstance(applicationContext)
        Session.init(applicationContext)
        setContent{ DriveApp(locating,::locate) }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                while(isActive) {
                    delay(60_000)
                    Session.refresh(automatic=true)
                }
            }
        }
    }
    @SuppressLint("MissingPermission")
    private fun locate(drive:Boolean) {
        if(locating||Session.state.busy||Session.state.page==Page.DRIVE)return
        requestDrive=drive
        recording=drive && Session.state.page==Page.DRIVES
        if(!precise()) {
            permissions.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION,Manifest.permission.ACCESS_COARSE_LOCATION));return
        }
        if(!locations.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
            Session.message("Turn on phone location for GPS guidance.");return
        }
        locating=true
        val listener=object:LocationListener {
            override fun onLocationChanged(location:Location) {
                val f=location.asFix()
                if(waiting!==this || f.accuracy>45 || SystemClock.elapsedRealtime()-f.elapsedMs !in 0..8000L)return
                cancelFix()
                val s=Session.state
                if(s.busy || (if(recording)s.page!=Page.DRIVES else s.page!=Page.MAP && s.page!=Page.PREVIEW))return
                if(f.at.lat !in 42.79..43.82 || f.at.lon !in -81.0..-79.55){
                    Session.message("Outside this road pack. Choose a town to preview.");return
                }
                if(recording)Session.change{it.copy(start=Place("My location",f.at,"gps"),fixTime=f.elapsedMs)}
                if(recording || drive && s.isGps && s.preview!=null && s.start.at.distance(f.at)<=25) {
                    if(Build.VERSION.SDK_INT>=33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)!=android.content.pm.PackageManager.PERMISSION_GRANTED)
                        notifyPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                    else startGuidance()
                }else{
                    Session.gps(f.at)
                }
            }
            override fun onProviderDisabled(provider:String){cancelFix();Session.message("GPS disabled")}
            override fun onProviderEnabled(provider:String)=Unit
            @Deprecated("Used by Android 9")
            override fun onStatusChanged(provider:String?,status:Int,extras:Bundle?)=Unit
        }
        waiting=listener
        try {
            locations.requestLocationUpdates(LocationManager.GPS_PROVIDER,800L,0f,listener,Looper.getMainLooper())
            timeout=lifecycleScope.launch {
                delay(25000)
                if(waiting===listener){ cancelFix();Session.message("No precise fix yet. Check GPS and try again.") }
            }
        } catch(_:SecurityException){cancelFix();Session.message("Location permission required.")}
    }
    private fun startGuidance() {
        if(!precise() || !Session.state.isGps)return
        if(Session.state.device==Device.PHONE && !Drives.archive.value.ready){
            Session.message("Wait for local storage to open.")
            return
        }
        if(recording) Session.startRecording()
        else if(Session.state.page==Page.PREVIEW && Session.state.preview!=null)Session.drive(false)
        if(Session.state.page!=Page.DRIVE)return
        try { startForegroundService(Intent(this,GuidanceService::class.java)) }
        catch(_:Exception) {Session.finish(); Session.message("Could not start GPS guidance.")}
    }
    private fun cancelFix(){
        waiting?.let { runCatching { locations.removeUpdates(it) } }
        timeout?.cancel();timeout=null;waiting=null;locating=false
    }
    override fun onResume(){
        super.onResume()
        Session.refresh(true)
    }
    override fun onStop(){
        cancelFix()
        if(!isChangingConfigurations && (Session.state.page!=Page.DRIVE || Session.state.simulation) &&
            !AircraftReceiver.awaitingDriver){
            MeshReceiver.stop()
            AircraftReceiver.stop()
        }
        if(Session.state.page==Page.DRIVE && Session.state.simulation)Session.change{it.copy(paused=true)}
        super.onStop()
    }
    override fun onDestroy(){
        if(isFinishing && Session.state.page!=Page.DRIVE)Session.clearPrivateTrip()
        super.onDestroy()
    }
}
