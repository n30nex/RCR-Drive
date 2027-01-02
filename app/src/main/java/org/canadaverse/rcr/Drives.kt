package org.canadaverse.rcr

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import android.util.AtomicFile
import java.io.*
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.canadaverse.rcr.Delivery.Status
import org.canadaverse.rcr.Delivery.Receipt

data class DriveRecord(val id:Long, val created:Long, val imported:Boolean, val wifi:Int, val fixed:Int,
    val ble:Int, val skipped:Int, val areas:Int, val shared:Int, val game:Receipt, val team:Receipt) {
    fun receipt(dest:Destination)=if(dest==Destination.GAME) game else team
    val busy get()=game.state()==Status.SENDING || team.state()==Status.SENDING
}
data class Archive(val recent:List<DriveRecord> = emptyList(),val connected:Set<Destination> = emptySet(),
    val learned:Int=0,val teamSize:Int=0,val teamTime:Long=0,val busy:Boolean=false,val message:String?=null,
    val review:Long?=null,val count:Int=0,val ready:Boolean=false,val radioEnabled:Boolean=false,
    val radio:List<RadioReceipt> = emptyList())
data class Evidence(val phone:List<Density.Sample> = emptyList(), val team:Map<Int,Double> = emptyMap())

internal class Dispatch(val key:String,val checksum:String,val nonce:String,val samples:List<Density.Sample>)

internal object Drives {
    private val io=CoroutineScope(SupervisorJob()+Dispatchers.IO)
    private val mutable=MutableStateFlow(Archive())
    val archive=mutable.asStateFlow()
    private val history=MutableStateFlow(Evidence())
    val evidence=history.asStateFlow()
    private lateinit var ctx:android.app.Application
    private lateinit var radio:RadioOutbox
    @Volatile var radioConsent:String?=null
        private set
    @Volatile var autoConsent:Map<Destination,String> = emptyMap()
        private set
    private lateinit var vault:Vault
    private lateinit var root:File
    private lateinit var db:SQLiteDatabase
    private lateinit var cache:AtomicFile
    private var teamTime=0L
    private var refreshing=false
    private var lastCheck=0L
    private var ready=false

    @Synchronized fun init(app:Context){
        if(ready)return
        ctx=app.applicationContext as android.app.Application
        vault=Vault(ctx)
        root=File(ctx.noBackupFilesDir,"drives").apply{mkdirs()}
        cache=AtomicFile(File(root,"team.json"))
        db=SQLiteDatabase.openOrCreateDatabase(File(root,"index.db"),null)
        db.execSQL("""CREATE TABLE IF NOT EXISTS drives(
            id INTEGER PRIMARY KEY AUTOINCREMENT, created INTEGER NOT NULL, external INTEGER NOT NULL,
            wifi INTEGER, fixed INTEGER, ble INTEGER, skipped INTEGER, areas TEXT, shared INTEGER,
            checksum TEXT UNIQUE, nonce TEXT, game TEXT, team TEXT, imported INTEGER DEFAULT -1, captured INTEGER DEFAULT -1)""")
        db.execSQL("CREATE TABLE IF NOT EXISTS parts(checksum TEXT PRIMARY KEY, drive INTEGER NOT NULL)")
        ctx.cacheDir.listFiles()?.filter{it.name.startsWith("reading-") && it.extension=="tmp"}?.forEach{it.delete()}
        root.listFiles()?.filter{it.name.startsWith("prepare-") && it.extension=="tmp"}?.forEach{it.delete()}
        // If the process died after a POST, only the team API can deduplicate the same nonce.
        db.execSQL("UPDATE drives SET game='UNKNOWN' WHERE game='SENDING'")
        db.execSQL("UPDATE drives SET team='QUEUED' WHERE team='SENDING'")
        if(vault.configured(Destination.TEAM))runCatching{
            history.value=Evidence(team=Delivery.readTeam(cache.readFully().toString(Charsets.UTF_8)))
            teamTime=cache.baseFile.lastModified()
        }
        radio=RadioOutbox(db,vault)
        if(radio.enabled())radioConsent=UUID.randomUUID().toString()
        if(radio.queued())RadioWorker.cleanup(ctx)
        publish(true)
        ready=true
    }
    fun open(app:Context)=io.launch {
        try {
            init(app)
            requeue()
            synchronized(this@Drives){if(radio.queued())RadioWorker.schedule(ctx)}
            recover()
            refreshTeam(false)
        }catch(_:Exception){note("Couldn't open local drives. Restart RCR and check free space.")}
    }
    private fun Cursor.int(k:String)=getInt(getColumnIndexOrThrow(k))
    private fun Cursor.str(k:String)=getString(getColumnIndexOrThrow(k))
    private fun Cursor.record()=DriveRecord(getLong(0),getLong(1),int("external")!=0,int("wifi"),int("fixed"),
        int("ble"),int("skipped"),Delivery.fromStorage(str("areas")).size,int("shared"),
        Receipt(Status.valueOf(str("game")),int("imported"),int("captured")),Receipt(Status.valueOf(str("team"))))
    private fun publish(reload:Boolean=false) {
        val rows=mutableListOf<DriveRecord>()
        val samples=mutableListOf<Density.Sample>()
        var count=0
        db.rawQuery("SELECT * FROM drives ORDER BY id DESC",null).use{c->
            while(c.moveToNext()) {
                count++
                rows.add(c.record())
                if(reload && count<=100)samples+=Delivery.fromStorage(c.str("areas"))
            }
        }
        if(reload)history.value=history.value.copy(phone=samples)
        val accounts=Destination.entries.filterTo(mutableSetOf()){vault.configured(it)}
        autoConsent=accounts.associateWith{autoConsent[it]?:UUID.randomUUID().toString()}
        val radioRows=radio.receipts()
        mutable.update{it.copy(recent=rows,connected=accounts,count=count,ready=true,
            radioEnabled=radioConsent!=null,radio=radioRows,
            learned=history.value.phone.distinctBy{a->a.id()}.size,teamSize=history.value.team.size,teamTime=teamTime)}
    }
    private fun note(text:String?)=mutable.update{it.copy(message=text)}
    fun dismiss()=mutable.update{it.copy(review=null,message=null)}
    private fun action(error:String,task:()->Unit) {
        val old=mutable.value
        if(!old.ready || old.busy || !mutable.compareAndSet(old,old.copy(busy=true,message=null)))return
        io.launch{
            try { task() }
            catch(_:Gateway.Unavailable){note("Server unavailable. Check your connection and try again.")}
            catch(_:Exception){note(error)}
            finally {mutable.update{it.copy(busy=false)}}
        }
    }
    fun signIn(dest:Destination,key:String)=action("Couldn't verify the "+dest.title+" key. Nothing changed.") {
        val token=key.trim()
        val received=Gateway.validate(dest,token)
        synchronized(this){
            check(!vault.configured(dest))
            vault.replace(dest,token)
            if(received!=null)storeTeam(received)
            publish()
            note(dest.title+" linked for new RCR drives.")
        }
    }
    fun signOut(dest:Destination)=action("Couldn't disconnect. Check the drive queue.") {
        synchronized(this) {
            val col=dest.column()
            if(dest==Destination.GAME && radio.sending() ||
               db.rawQuery("SELECT id FROM drives WHERE $col='SENDING' LIMIT 1",null).use{it.moveToFirst()}) {
                note("Wait for the current upload to finish.")
                return@synchronized
            }
            // Re-approving is required after an account switch, including phone recordings.
            db.execSQL("UPDATE drives SET $col='REVIEW' WHERE $col IN ('QUEUED','AUTH','REFUSED')")
            if(dest==Destination.GAME)toggleRadio(false)
            autoConsent=autoConsent-dest
            vault.replace(dest,null)
            if(dest==Destination.TEAM) {
                cache.delete()
                teamTime=0L
                lastCheck=0L
                history.value=history.value.copy(team=emptyMap())
            }
            publish()
            note(dest.title+" disconnected.")
        }
    }
    private fun toggleRadio(enabled:Boolean){
        radio.setEnabled(enabled)
        radioConsent=if(enabled)UUID.randomUUID().toString() else null
        if(!enabled)RadioTrip.cancel()
    }
    fun setRadio(enabled:Boolean)=action("Wait until the current upload finishes.") {
        synchronized(this) {
            toggleRadio(enabled)
            publish()
            note(if(enabled)"Radio reports on for new drives." else "Radio uploads off. Unsent reports discarded.")
        }
    }
    fun finishRadio(consent:String,pending:RadioReports)=io.launch {
        try {
            val parts=pending.finish()
            synchronized(this@Drives){
                if(consent!=radioConsent)return@synchronized
                if(parts.isEmpty()){note("No new public positions to send.");return@synchronized}
                radio.add(parts)
                publish()
                RadioWorker.cleanup(ctx)
                RadioWorker.schedule(ctx)
                if(pending.full())note("Radio limit reached. Only the first 4,096 per receiver were kept.")
            }
        } catch(_:Exception){note("Check the radio queue. Could not save all reports.")}
    }
    private fun publishRadio(){
        val rows=radio.receipts()
        mutable.update{it.copy(radio=rows)}
    }
    @Synchronized fun claimRadio():RadioDispatch? {
        if(radioConsent==null)return null
        return radio.claim().also{publishRadio()}
    }
    @Synchronized fun completeRadio(id:Long,result:Receipt){radio.complete(id,result);publishRadio()}
    @Synchronized fun expireRadio(){radio.expire();publishRadio()}

    private fun storeTeam(json:String) {
        val parsed=Delivery.readTeam(json)
        val out=cache.startWrite()
        try {out.write(json.toByteArray()); cache.finishWrite(out)}
        catch(ex:Exception){cache.failWrite(out);throw ex}
        teamTime=System.currentTimeMillis()
        lastCheck=teamTime
        history.value=history.value.copy(team=parsed)
    }
    fun reload()=action("Couldn't update team areas.") {refreshTeam(true,true)}
    fun refreshTeam(force:Boolean=true,manual:Boolean=false) {
        val key=synchronized(this) {
            if(!ready || refreshing || !force && System.currentTimeMillis()-lastCheck in 0L..900000L) return
            val k=runCatching{vault.read(Destination.TEAM)}.getOrNull()?:return
            refreshing=true
            lastCheck=System.currentTimeMillis()
            k
        }
        try {
            val received=Gateway.validate(Destination.TEAM,key)?:return
            synchronized(this){
                if(vault.read(Destination.TEAM)!=key)return
                storeTeam(received)
                publish()
                if(manual)note("Team areas updated.")
            }
        } catch(_:Exception){
            if(manual)note("Update failed. Last saved areas still available.")
        } finally {synchronized(this){refreshing=false}}
    }
    private fun Destination.column()=if(this==Destination.GAME)"game" else "team"
    fun file(id:Long)=File(root,"$id.csv")
    fun hash(file:File):String {
        val sha=MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input->
            val buf=ByteArray(65536)
            while(true) {
                val n=input.read(buf)
                if(n<0)break
                sha.update(buf,0,n)
            }
        }
        return sha.digest().joinToString(""){"%02x".format(it)}
    }
    @Synchronized private fun requeue(){
        for(dest in Destination.entries){
            if(!vault.configured(dest))continue
            db.rawQuery("SELECT id FROM drives WHERE "+dest.column()+"='QUEUED'",null).use{c->
                while(c.moveToNext())SyncWorker.schedule(ctx,c.getLong(0),dest)
            }
        }
    }
    @Synchronized fun claim(id:Long,dest:Destination):Dispatch? {
        val col=dest.column()
        val key=runCatching{vault.read(dest)}.getOrNull()
        val task=db.rawQuery("SELECT checksum,nonce,areas FROM drives WHERE id=? AND $col='QUEUED'",
            arrayOf(id.toString())).use{ c->
            if(!c.moveToFirst())return null
            Dispatch(key.orEmpty(),c.getString(0),c.getString(1),Delivery.fromStorage(c.getString(2)))
        }
        db.execSQL("UPDATE drives SET $col=? WHERE id=?", arrayOf<Any>(if(key==null)"AUTH" else "SENDING",id))
        publish()
        return if(key==null)null else task
    }
    @Synchronized fun complete(id:Long,dest:Destination,result:Receipt) {
        val col=dest.column()
        val cv=ContentValues().apply{
            put(col,result.state().name)
            if(dest==Destination.GAME) {put("imported",result.imported());put("captured",result.captured())}
        }
        db.update("drives",cv,"id=? AND $col='SENDING'",arrayOf(id.toString()))
        publish()
    }
    fun approve(id:Long,targets:Set<Destination>)=action("Couldn't queue this drive.") {
        synchronized(this) {
            val row=archive.value.recent.firstOrNull{it.id==id}?:return@synchronized
            require(targets.isNotEmpty() && targets.all{vault.configured(it) && row.receipt(it).state().canQueue(it)})
            val cv=ContentValues().apply{for(d in targets)put(d.column(),"QUEUED")}
            db.update("drives",cv,"id=?",arrayOf(id.toString()))
            publish()
            dismiss()
            requeue()
        }
    }
    fun remove(id:Long)=action("Couldn't remove this drive.") {
        synchronized(this){
            val row=archive.value.recent.firstOrNull{it.id==id}?:return@synchronized
            check(!row.busy)
            val f=file(id)
            check(!f.exists() || f.delete())
            db.delete("parts","drive=?",arrayOf(id.toString()))
            db.delete("drives","id=?",arrayOf(id.toString()))
            publish(true)
            dismiss()
            note("Removed from this phone.")
        }
    }
    fun export(id:Long,uri:Uri)=action("Couldn't export this drive.") {
        require(uri.scheme=="content")
        file(id).inputStream().use{src->requireNotNull(ctx.contentResolver.openOutputStream(uri,"wt")).use{src.copyTo(it)}}
        note("Drive CSV saved.")
    }
    fun importFiles(uris:List<Uri>)=action("Choose up to 32 WiGLE files from one trip, 40 MB total.") {
        require(uris.size in 1..32)
        val scratch=mutableListOf<File>()
        val inputs=sortedMapOf<String,File>()
        try {
            var size=0L
            for(uri in uris.distinct()) {
                require(uri.scheme=="content")
                val temp=File.createTempFile("reading-",".tmp",ctx.cacheDir)
                scratch+=temp
                requireNotNull(ctx.contentResolver.openInputStream(uri)).use{src->
                    temp.outputStream().use{sink->
                        val buf=ByteArray(65536)
                        while(true){
                            val n=src.read(buf)
                            if(n<0)break
                            size+=n
                            require(size<=DriveCsv.MAX_BYTES)
                            sink.write(buf,0,n)
                        }
                    }
                }
                inputs[hash(temp)]=temp
            }
            accept(inputs.values.toList(),true,emptyMap(),inputs.keys)
        } finally {scratch.forEach{it.delete()}}
    }
    private val active=mutableSetOf<String>()
    @Synchronized fun beginPhone():File {
        check(ready)
        val pending=File.createTempFile("session-",".part",root)
        active.add(pending.name)
        return pending
    }
    fun finishPhone(src:File,consent:Map<Destination,String>)=io.launch {
        try {
            if(src.length()>DriveCsv.HEAD.toByteArray().size)accept(listOf(src),false,consent)
            else {src.delete();note("No fresh Android Wi-Fi results during this drive.")}
        } catch(_:DriveCsv.EmptyDrive){src.delete();note("No eligible Wi-Fi observations. Nothing sent.")}
        catch(_:Exception){note("Recording kept for recovery. Check free space and restart RCR.")}
        finally {synchronized(this@Drives){active.remove(src.name)}}
    }
    private suspend fun recover() {
        val pending=synchronized(this){
            root.listFiles()?.filter{it.name.startsWith("session-") && it.extension=="part" && active.add(it.name)}.orEmpty()
        }
        for(f in pending)finishPhone(f,emptyMap()).join()
    }
    private fun accept(files:List<File>,external:Boolean,consent:Map<Destination,String>,parts:Set<String> = emptySet()) {
        val temp=File.createTempFile("prepare-",".tmp",root)
        try {
            val report=temp.outputStream().buffered().use{out-> DriveCsv.batch(files,out)}
            require(temp.length()<=DriveCsv.MAX_BYTES)
            val checksum=hash(temp)
            synchronized(this){
                val old=db.rawQuery("SELECT id FROM drives WHERE checksum=?",arrayOf(checksum)).use{
                    if(it.moveToFirst())it.getLong(0) else null
                }
                if(old!=null){
                    if(!external)files.single().delete()
                    mutable.update{it.copy(review=old,message="Already on this phone. Nothing sent again.")}
                    return
                }
                for(part in parts){
                    val duplicate=db.rawQuery("SELECT drive FROM parts WHERE checksum=?",arrayOf(part)).use{c->
                        if(c.moveToFirst())c.getLong(0) else null
                    }
                    if(duplicate!=null){
                        mutable.update{it.copy(review=null,message="A file is already in drive #"+duplicate+". Batch not added.")}
                        return
                    }
                }
                val shared=report.areas().count{it.shareable()}
                val cv=ContentValues().apply {
                    put("created",System.currentTimeMillis())
                    put("external",external)
                    put("wifi",report.wifi());put("fixed",report.fixed());put("ble",report.ble())
                    put("skipped",report.skipped());put("areas",Delivery.rows(report.areas(),false).toString())
                    put("shared",shared);put("checksum",checksum);put("nonce",UUID.randomUUID().toString().replace("-",""))
                    for(dest in Destination.entries){
                        val status=when {
                            dest==Destination.TEAM && shared==0-> Status.EMPTY
                            !external && dest in consent && consent[dest]==autoConsent[dest] && vault.configured(dest)->Status.QUEUED
                            else->Status.REVIEW
                        }
                        put(dest.column(),status.name)
                    }
                }
                var saved:File?=null
                val id:Long
                db.beginTransaction()
                try {
                    id=db.insertOrThrow("drives",null,cv)
                    for(part in parts)db.execSQL("INSERT INTO parts VALUES(?,?)",arrayOf<Any>(part,id))
                    val target=file(id)
                    check(!target.exists() && temp.renameTo(target))
                    saved=target
                    db.setTransactionSuccessful()
                } catch(e:Exception){saved?.delete();throw e}
                finally {db.endTransaction()}
                if(!external)files.single().delete()
                publish(true)
                if(external)mutable.update{it.copy(review=id,message="Analyzed on this phone. Nothing sent.")}
                else note("Drive saved. Check both receipts in Drives.")
                requeue()
            }
        } finally {temp.delete()}
    }
}
internal fun Status.canQueue(dest:Destination)=this==Status.REVIEW || this==Status.REFUSED ||
    this==Status.AUTH || this==Status.UNKNOWN && dest==Destination.TEAM
