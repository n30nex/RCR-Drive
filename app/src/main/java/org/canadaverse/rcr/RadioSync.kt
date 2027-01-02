package org.canadaverse.rcr

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.location.Location
import android.os.Build
import android.os.SystemClock
import androidx.work.*
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import org.canadaverse.rcr.Delivery.Status

/** A receiver can be connected for preview. Only a live, consented GPS window can contribute. */
internal object RadioTrip {
    private var permission:String?=null
    private var reports:RadioReports?=null
    private var window:Long?=null
    private var lastFix=0L
    private var air=false
    private var nodes=false
    private fun now()=System.currentTimeMillis()/1000L

    @Synchronized fun start(s:DriveState) {
        cancel()
        if(s.simulation || s.page!=Page.DRIVE || !(s.usingAircraft || s.usingMesh)) return
        permission=Drives.radioConsent?:return
        air=s.usingAircraft
        nodes=s.usingMesh
        reports=RadioReports(now())
    }

    @Synchronized fun cancel(){
        reports=null
        permission=null
        window=null
        lastFix=0L
    }

    @Suppress("DEPRECATION")
    @Synchronized fun position(fix:Location?) {
        if(reports==null)return
        val elapsed=SystemClock.elapsedRealtime()
        if(fix==null || !fix.hasAccuracy() || fix.accuracy !in 0f..35f ||
            (if(Build.VERSION.SDK_INT>=31)fix.isMock else fix.isFromMockProvider) ||
            !fix.latitude.isFinite() || !fix.longitude.isFinite() ||
            elapsed-fix.elapsedRealtimeNanos/1_000_000L !in 0L..8000L) {
            window=null
            return
        }
        if(window==null || elapsed-lastFix !in 0L..8000L)window=now()
        lastFix=fix.elapsedRealtimeNanos/1_000_000L
    }

    @Synchronized fun windowStart():Long? {
        if(permission==null || permission!=Drives.radioConsent ||
           SystemClock.elapsedRealtime()-lastFix !in 0L..8000L)return null
        return window
    }

    @Synchronized fun aircraft(window:Long,report:AircraftReport){
        if(air && windowStart()==window)reports?.aircraft(window,report,now())
    }
    @Synchronized fun mesh(window:Long,network:String,id:String,role:String,lat:Double,lon:Double,heard:Long){
        if(nodes && windowStart()==window)reports?.mesh(window,network,id,role,lat,lon,heard,now())
    }
    @Synchronized fun finish() {
        val pending=reports?:return
        val consent=permission?:return
        cancel()
        Drives.finishRadio(consent,pending)
    }
}

data class RadioReceipt(val state:Status,val planes:Int,val nodes:Int,val imported:Int)
internal class RadioDispatch(val id:Long,val key:String,val part:RadioReports.Part)

/** Access is serialized with account changes by Drives. No location or key enters WorkManager. */
internal class RadioOutbox(private val db:SQLiteDatabase,private val vault:Vault) {
    init {
        db.execSQL("""CREATE TABLE IF NOT EXISTS radio(
            id INTEGER PRIMARY KEY AUTOINCREMENT, created INTEGER NOT NULL, label TEXT NOT NULL UNIQUE,
            planes INTEGER NOT NULL, nodes INTEGER NOT NULL, state TEXT NOT NULL, payload TEXT, imported INTEGER)""")
        db.execSQL("CREATE TABLE IF NOT EXISTS radio_consent(enabled INTEGER PRIMARY KEY)")
        db.execSQL("UPDATE radio SET state='UNKNOWN', payload=NULL WHERE state='SENDING'")
        expire()
        if(!vault.configured(Destination.GAME) || !enabled())setEnabled(false)
    }
    private fun exists(query:String)=db.rawQuery(query,null).use{it.moveToFirst()}
    fun enabled()=exists("SELECT 1 FROM radio_consent WHERE enabled=1")
    fun sending()=exists("SELECT 1 FROM radio WHERE state='SENDING' LIMIT 1")
    fun queued()=exists("SELECT 1 FROM radio WHERE state='QUEUED' LIMIT 1")
    fun setEnabled(value:Boolean) {
        check(!sending())
        if(value) {
            check(vault.configured(Destination.GAME))
            db.execSQL("INSERT OR IGNORE INTO radio_consent VALUES(1)")
        } else {
            db.execSQL("DELETE FROM radio_consent")
            db.execSQL("DELETE FROM radio WHERE state='QUEUED'")
        }
    }
    fun expire(){
        val t=System.currentTimeMillis()
        db.execSQL("UPDATE radio SET state='REFUSED',payload=NULL WHERE state='QUEUED' AND created NOT BETWEEN ? AND ?",
            arrayOf<Any>(t-TimeUnit.DAYS.toMillis(1),t))
        db.execSQL("DELETE FROM radio WHERE payload IS NULL AND created<?",arrayOf<Any>(t-TimeUnit.DAYS.toMillis(30)))
    }
    fun receipts():List<RadioReceipt> {
        val out=mutableListOf<RadioReceipt>()
        db.rawQuery("""SELECT state,sum(planes),sum(nodes),sum(imported)
            FROM radio GROUP BY state ORDER BY max(id) DESC""",null).use{c->
            while(c.moveToNext())out+=RadioReceipt(Status.valueOf(c.getString(0)),c.getInt(1),c.getInt(2),c.getInt(3))
        }
        return out
    }
    fun add(parts:List<RadioReports.Part>) {
        check(enabled())
        expire()
        db.beginTransaction()
        try {
            val count=db.rawQuery("SELECT count(*) FROM radio WHERE payload IS NOT NULL",null).use{it.moveToFirst();it.getInt(0)}
            check(count+parts.size<=256)
            for(part in parts) {
                val label="radio-"+UUID.randomUUID()
                db.execSQL("INSERT INTO radio(created,label,planes,nodes,state,payload) VALUES(?,?,?,?,'QUEUED',?)",
                    arrayOf<Any>(System.currentTimeMillis(),label,part.planes(),part.nodes(),vault.seal(label,part.payload())))
            }
            db.setTransactionSuccessful()
        } finally {db.endTransaction()}
    }
    fun claim():RadioDispatch? {
        expire()
        if(!enabled() || sending())return null
        db.rawQuery("SELECT id,label,planes,nodes,payload FROM radio WHERE state='QUEUED' ORDER BY id LIMIT 1",null).use{c->
            if(!c.moveToFirst())return null
            val id=c.getLong(0)
            val job=runCatching {
                val key=requireNotNull(vault.read(Destination.GAME))
                val payload=vault.unseal(c.getString(1),c.getString(4))
                RadioDispatch(id,key,RadioReports.Part(payload,c.getInt(2),c.getInt(3)))
            }.getOrNull()
            if(job==null)db.execSQL("UPDATE radio SET state='AUTH',payload=NULL WHERE state='QUEUED'")
            else db.execSQL("UPDATE radio SET state='SENDING' WHERE id=?",arrayOf<Any>(id))
            return job
        }
    }
    fun complete(id:Long,receipt:Delivery.Receipt) {
        db.execSQL("""UPDATE radio SET state=?,imported=?,payload=CASE WHEN ?='QUEUED' THEN payload END
            WHERE id=? AND state='SENDING'""",arrayOf<Any>(receipt.state().name,receipt.imported(),receipt.state().name,id))
        if(receipt.state()==Status.AUTH)db.execSQL("UPDATE radio SET state='AUTH',payload=NULL WHERE state='QUEUED'")
    }
}

class RadioWorker(ctx:Context,params:WorkerParameters):CoroutineWorker(ctx,params) {
    override suspend fun doWork():Result=withContext(Dispatchers.IO) {
        Drives.init(applicationContext)
        if(inputData.getBoolean("expire",false)){
            Drives.expireRadio()
            return@withContext Result.success()
        }
        repeat(8) {
            ensureActive()
            val job=Drives.claimRadio()?:return@withContext Result.success()
            var delay=60L
            val result=try {
                val reply=Gateway.radio(job.key,job.part)
                delay=reply.retryAfter
                RadioReports.receipt(job.part,reply.code,reply.body)
            } catch(_:Gateway.Unavailable){Delivery.Receipt(Status.QUEUED)}
              catch(_:Exception){Delivery.Receipt(Status.UNKNOWN)}
            Drives.completeRadio(job.id,result)
            if(result.state()==Status.QUEUED){
                if(delay>60) {
                    schedule(applicationContext,delay)
                    return@withContext Result.success()
                }
                return@withContext Result.retry()
            }
        }
        schedule(applicationContext,5)
        Result.success()
    }
    companion object {
        fun schedule(ctx:Context,delay:Long=0L){
            val manager=WorkManager.getInstance(ctx)
            val work=OneTimeWorkRequestBuilder<RadioWorker>()
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .setInitialDelay(delay,TimeUnit.SECONDS)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL,60,TimeUnit.SECONDS).build()
            manager.enqueueUniqueWork("radio-send",ExistingWorkPolicy.APPEND_OR_REPLACE,work)
        }
        fun cleanup(ctx:Context){
            val expiry=OneTimeWorkRequestBuilder<RadioWorker>().setInputData(workDataOf("expire" to true))
                .setInitialDelay(24*60+1L,TimeUnit.MINUTES).build()
            WorkManager.getInstance(ctx).enqueue(expiry)
        }
    }
}
