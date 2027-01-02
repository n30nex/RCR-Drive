package org.canadaverse.rcr

import android.Manifest
import android.annotation.SuppressLint
import android.app.*
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.location.*
import android.media.AudioAttributes
import android.os.*
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import kotlinx.coroutines.*
import java.util.Locale

fun Context.precise()=checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)==PackageManager.PERMISSION_GRANTED
fun Location.asFix() = Guidance.Fix(Geo.P(latitude,longitude),elapsedRealtimeNanos/1000000,
    if(hasAccuracy()) accuracy.toDouble() else 500.0, speed.toDouble(), if(hasBearing())bearing.toDouble() else -1.0)

private const val NOTIFICATION=47
private const val CHANNEL="navigation"
private const val STOP="org.canadaverse.rcr.END"

suspend fun testOfflineVoice(ctx: Context): Boolean {
    val done=CompletableDeferred<Boolean>()
    val voice=Voice(ctx,done)
    return try { withTimeoutOrNull(12500) { done.await() } ?: false }
    finally { voice.close() }
}

class Voice(ctx: Context, private val test:CompletableDeferred<Boolean>?=null) {
    private var tts:TextToSpeech?=null
    private var last=""
    private var near=false
    private var lastSpoken=0L
    init {
        tts=runCatching {
            TextToSpeech(ctx.applicationContext){result->
                Handler(Looper.getMainLooper()).post {
                    val engine=tts?:return@post
                    val ready=result==TextToSpeech.SUCCESS && runCatching { configure(engine) }.getOrDefault(false)
                    if(test==null) {
                        Session.change { it.copy(voice=ready) }
                    } else if(!ready) {
                        test.complete(false)
                    } else {
                        engine.setOnUtteranceProgressListener(object:UtteranceProgressListener(){
                            override fun onStart(id:String?)=Unit
                            override fun onDone(id:String?){ test.complete(true) }
                            @Deprecated("Legacy callback")
                            override fun onError(id:String?){test.complete(false)}
                            override fun onError(id:String?,code:Int){test.complete(false)}
                        })
                        if(engine.speak("In two hundred metres, turn left.",TextToSpeech.QUEUE_FLUSH,
                                null,"rcr-voice-test")!=TextToSpeech.SUCCESS) test.complete(false)
                    }
                }
            }
        }.getOrNull()
        if(tts==null)test?.complete(false)
    }
    private fun configure(engine:TextToSpeech):Boolean {
        val en=engine.voices?.filter { it.locale.language=="en" && !it.isNetworkConnectionRequired &&
            "notInstalled" !in it.features.orEmpty() }?.maxByOrNull {
            (if(it.locale.country=="CA") 2000 else if(it.locale.country=="US") 1000 else 0)+it.quality
        }?:return false
        if(engine.setVoice(en)!=TextToSpeech.SUCCESS || engine.voice?.isNetworkConnectionRequired!=false) return false
        engine.setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
        return true
    }
    fun update(s:DriveState) {
        if(s.mute||s.paused||s.guidanceStatus!=null||s.page!=Page.DRIVE){tts?.stop();return}
        val f=s.frame?:return
        if(!s.voice||f.offRoute)return
        val key="${s.reroutes}/${f.turn.at}"
        val time=SystemClock.elapsedRealtime()
        if(s.simulation && time-lastSpoken<2000)return
        val distance=f.toTurn
        val announce=when{
            last!=key && distance in 90.0..360.0 -> {
                near=false
                "In ${Math.round(distance/50)*50} metres, ${f.turn.words}"
            }
            (last!=key||!near) && distance<=65.0 -> { near=true; f.turn.words }
            else->return
        }
        last=key;lastSpoken=time
        if(tts?.speak(announce,TextToSpeech.QUEUE_FLUSH,null,"rcr-prompt")!=TextToSpeech.SUCCESS)
            Session.change { it.copy(voice=false) }
    }
    fun close(){
        tts?.stop();tts?.shutdown();tts=null
        if(test==null)Session.change{it.copy(voice=false)}
    }
}

class GuidanceService:Service(),LocationListener {
    private val main=CoroutineScope(SupervisorJob()+Dispatchers.Main.immediate)
    private val locations by lazy { getSystemService(LocationManager::class.java) }
    private var voice:Voice?=null
    private var lastGood=0L
    private var running=false
    private var recorder:PhoneRecorder?=null

    override fun onBind(intent:Intent?)=null
    @SuppressLint("MissingPermission")
    override fun onStartCommand(intent: Intent?,flags:Int,startId:Int):Int {
        if(intent?.action==STOP||!precise()||Session.state.page!=Page.DRIVE||Session.state.simulation){
            if(!Session.state.simulation)Session.finish()
            stopSelf();return START_NOT_STICKY
        }
        if(running)return START_NOT_STICKY
        try {
            val manager=getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(NotificationChannel(CHANNEL,"Drive in progress",NotificationManager.IMPORTANCE_LOW))
            val open=PendingIntent.getActivity(this,0,Intent(this,MainActivity::class.java),PendingIntent.FLAG_IMMUTABLE)
            val quit=PendingIntent.getService(this,1,Intent(this,GuidanceService::class.java).setAction(STOP),PendingIntent.FLAG_IMMUTABLE)
            val recording=Session.state.device==Device.PHONE
            val notification=Notification.Builder(this,CHANNEL).setSmallIcon(R.drawable.ic_navigation)
                .setContentTitle("RCR Drive").setContentText(if(recording)"Recording phone Wi-Fi observations" else "Navigation active").setContentIntent(open)
                .setVisibility(Notification.VISIBILITY_PRIVATE).setOngoing(true).setOnlyAlertOnce(true)
                .addAction(Notification.Action.Builder(null,"End drive",quit).build()).build()
            if(Build.VERSION.SDK_INT>=29) {
                var types=ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
                if(Session.state.usingMesh && meshAllowed(this))
                    types=types or ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
                startForeground(NOTIFICATION,notification,types)
            }
            else startForeground(NOTIFICATION,notification)
            locations.requestLocationUpdates(LocationManager.GPS_PROVIDER,1000L,0f,this,Looper.getMainLooper())
            RadioTrip.start(Session.state)
            if(!Session.state.free)voice=Voice(this)
            if(recording)recorder=PhoneRecorder(applicationContext).apply{start()}
            running=true
            main.launch{
                Session.flow.collect{ s->
                    if(s.page!=Page.DRIVE || s.simulation) {stopSelf();return@collect}
                    voice?.update(s)
                }
            }
            main.launch{
                while(isActive) {
                    delay(2000)
                    if(SystemClock.elapsedRealtime()-lastGood>10000 && !Session.state.busy)
                        Session.change{it.copy(guidanceStatus="Waiting for a GPS fix")}
                }
            }
        } catch(e:Exception) {
            Session.message("Could not start location guidance. Check location permissions.")
            Session.finish();stopSelf()
        }
        return START_NOT_STICKY
    }
    override fun onLocationChanged(loc:Location){
        RadioTrip.position(loc)
        recorder?.position(loc)
        val fix=loc.asFix()
        val now=SystemClock.elapsedRealtime()
        if(fix.accuracy>45 || now-fix.elapsedMs !in 0..8000L)return
        lastGood=now
        Session.received(fix)
    }
    override fun onProviderDisabled(provider:String) {RadioTrip.position(null);Session.change{it.copy(guidanceStatus="GPS disabled")}}
    override fun onProviderEnabled(provider:String)=Unit
    @Deprecated("Used by Android 9")
    override fun onStatusChanged(provider:String?,status:Int,extras:Bundle?)=Unit
    override fun onTaskRemoved(rootIntent:Intent?) {
        Session.finish()
        Session.clearPrivateTrip()
        stopSelf()
    }
    override fun onDestroy(){
        main.cancel()
        if(running) runCatching {locations.removeUpdates(this)}
        if(!Session.state.simulation)Session.finish()
        recorder?.close();recorder=null
        voice?.close();voice=null
        stopForeground(STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }
}
