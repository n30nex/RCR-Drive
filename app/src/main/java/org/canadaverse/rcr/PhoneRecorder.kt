package org.canadaverse.rcr

import android.annotation.SuppressLint
import android.content.*
import android.location.Location
import android.net.wifi.WifiManager
import android.os.*
import java.io.*
import java.time.*
import java.util.Locale

/** Android supplies completed Wi-Fi observations. Never initiates scans, connects, or reads traffic. */
internal class PhoneRecorder(private val app:Context) {
    private val handler=Handler(Looper.getMainLooper())
    private val thread=HandlerThread("phone-drive").apply { start() }
    private val writer=Handler(thread.looper)
    private val manager=app.getSystemService(WifiManager::class.java)
    private val allowed=Drives.autoConsent
    private var file:File?=null
    private var sink:BufferedWriter?=null
    private val started=SystemClock.elapsedRealtime()
    private var newest=started
    private var size=0
    private var count=0
    @Volatile private var closed=false
    @Volatile private var last:Location?=null
    private var registered=false
    private var failed=false

    private val events=object:BroadcastReceiver(){
        override fun onReceive(context:Context,intent:Intent) {
            if(intent.action!=WifiManager.SCAN_RESULTS_AVAILABLE_ACTION ||
                !intent.getBooleanExtra(WifiManager.EXTRA_RESULTS_UPDATED,false) ||
                closed || Session.state.page!=Page.DRIVE || Session.state.simulation)return
            val fix=last?:return
            writer.post {
                if(!failed)try {read(fix)}
                catch(_:Exception){stopWriting("Wi-Fi recording interrupted. Navigation is still on.")}
            }
        }
    }

    @Suppress("DEPRECATION")
    fun start() {
        writer.post {
            try {
                val pending=Drives.beginPhone()
                file=pending
                sink=pending.bufferedWriter().apply {write(DriveCsv.HEAD);flush()}
            } catch(_:Exception){ stopWriting("No storage available for this recording.") }
        }
        try {
            val filter=IntentFilter(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION)
            if(Build.VERSION.SDK_INT>=33)app.registerReceiver(events,filter,Context.RECEIVER_NOT_EXPORTED)
            else app.registerReceiver(events,filter)
            registered=true
            if(!manager.isWifiEnabled)Session.message("Wi-Fi is off. Android may not report any observations.")
        } catch(_:Exception){Session.message("Can't receive Android Wi-Fi results.")}
    }
    @Suppress("DEPRECATION")
    fun position(fix:Location) {
        if(!fix.hasAccuracy() || fix.accuracy !in 0f..35f ||
            (if(Build.VERSION.SDK_INT>=31)fix.isMock else fix.isFromMockProvider)) {
            last=null
            return
        }
        last=Location(fix)
    }
    private fun stopWriting(text:String) {
        failed=true
        handler.post {Session.message(text)}
    }
    @SuppressLint("MissingPermission")
    @Suppress("DEPRECATION")
    private fun read(fix:Location) {
        val out=sink?:return
        val now=SystemClock.elapsedRealtime()
        val time=fix.elapsedRealtimeNanos/1000000
        if(!app.precise() || now-time !in 0..3500L || fix.time<=0 || !fix.latitude.isFinite() ||
            !fix.longitude.isFinite() || !fix.altitude.isFinite())return
        val before=newest
        for(r in manager.scanResults){
            val ms=r.timestamp/1000
            if(ms<=before || ms<started || now-ms !in 0..5000L || kotlin.math.abs(ms-time)>3000)continue
            val address=r.BSSID?:continue
            if(!DriveCsv.validAddress(address) || r.level !in -126..-1)continue
            val privacy=if(DriveCsv.optOut(r.SSID.orEmpty()))"_optout" else ""
            val channel=when(r.frequency){
                2484->14
                in 2412..2472->(r.frequency-2407)/5
                in 4910..4980->(r.frequency-4000)/5
                in 5000..5895->(r.frequency-5000)/5
                5935->2
                in 5955..7115->(r.frequency-5950)/5
                else->continue
            }
            val date=DriveCsv.TIME.format(LocalDateTime.ofInstant(Instant.ofEpochMilli(fix.time+ms-time),ZoneOffset.UTC))
            val alt=if(fix.hasAltitude())String.format(Locale.ROOT,"%.1f",fix.altitude) else ""
            val row=String.format(Locale.ROOT,"%s,%s,,%s,%d,%d,%d,%.6f,%.6f,%s,%.1f,,,WIFI\r\n",
                address.uppercase(Locale.ROOT),privacy,date,channel,r.frequency,r.level,fix.latitude,fix.longitude,alt,fix.accuracy)
            if(size+row.length>DriveCsv.MAX_BYTES-4096 || count>=295000){
                out.flush()
                stopWriting("Recording limit reached. Finish this drive before recording more.")
                return
            }
            out.write(row)
            size+=row.length
            count++
            newest=maxOf(newest,ms)
        }
        out.flush()
        val current=count
        handler.post { if(!closed)Session.change{it.copy(recorded=current)} }
    }
    fun close(){
        if(closed)return
        closed=true
        if(registered)runCatching{app.unregisterReceiver(events)}
        last=null
        writer.post {
            val complete=runCatching{sink?.close()}.isSuccess
            file?.let{Drives.finishPhone(it,if(complete && !failed)allowed else emptyMap())}
            thread.quitSafely()
        }
    }
}
