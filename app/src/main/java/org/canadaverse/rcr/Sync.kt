package org.canadaverse.rcr

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.work.*
import java.io.*
import java.net.URL
import java.security.KeyStore
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.*
import org.canadaverse.rcr.Delivery.Status

enum class Destination(val title:String) { GAME("WDGWars"), TEAM("Canadaverse") }
private const val AREA_URL="https://wcr.canadaverse.org/api/rcr/v1/areas"
private const val PLAYER_URL="https://wdgwars.pl/api/me"
private const val RADIO_URL="https://wdgwars.pl/api/upload/"
private const val SUBMIT_URL="https://wdgwars.pl/api/upload-csv"
internal fun digest(bytes:ByteArray)=MessageDigest.getInstance("SHA-256").digest(bytes)
    .joinToString(""){"%02x".format(it)}
internal class Vault(app:Context) {
    private val settings=app.getSharedPreferences("accounts",Context.MODE_PRIVATE)
    private fun secret():SecretKey {
        val ks=KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val name="rcr.drive.accounts.1"
        (ks.getKey(name,null) as? SecretKey)?.let { return it }
        val factory=KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES,"AndroidKeyStore")
        factory.init(KeyGenParameterSpec.Builder(name,KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256).build())
        return factory.generateKey()
    }
    fun configured(dest:Destination)=settings.contains(dest.name)
    @Synchronized fun replace(dest:Destination,text:String?) {
        val editor=settings.edit()
        if(text==null)editor.remove(dest.name)
        else editor.putString(dest.name,seal(dest.name,text))
        check(editor.commit())
    }
    @Synchronized fun read(dest:Destination):String? =
        settings.getString(dest.name,null)?.let { unseal(dest.name,it) }
    @Synchronized fun seal(label:String,text:String):String {
        val c=Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE,secret())
        c.updateAAD(label.toByteArray())
        return Base64.encodeToString(c.iv+c.doFinal(text.toByteArray()),Base64.NO_WRAP)
    }
    @Synchronized fun unseal(label:String,raw:String):String {
        val data=Base64.decode(raw,Base64.NO_WRAP)
        val c=Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE,secret(),GCMParameterSpec(128,data,0,12))
        c.updateAAD(label.toByteArray())
        return c.doFinal(data,12,data.size-12).toString(Charsets.UTF_8)
    }
}

internal object Gateway {
    data class Reply(val code:Int,val body:String,val retryAfter:Long)
    class Unavailable:IOException()
    private fun execute(dest:Destination,key:String,body:ByteArray?=null,gameFile:File?=null): Reply {
        val game=dest==Destination.GAME
        require(if(game)key.matches(Regex("[a-fA-F0-9]{64}")) else key.matches(Regex("rcr_[A-Za-z0-9_-]{43}")))
        require(gameFile==null || game && body==null)
        val url=when {
            !game->AREA_URL
            gameFile!=null->SUBMIT_URL
            body!=null->RADIO_URL
            else->PLAYER_URL
        }
        val conn=URL(url).openConnection() as HttpsURLConnection
        var sending=false
        try {
            conn.instanceFollowRedirects=false
            conn.useCaches=false
            conn.connectTimeout=9000
            conn.readTimeout=65000
            conn.setRequestProperty("User-Agent","RCRDrive/1.0")
            conn.setRequestProperty("Accept","application/json")
            if(game)conn.setRequestProperty("X-API-Key",key)
            else conn.setRequestProperty("Authorization","Bearer "+key)
            if(body!=null || gameFile!=null){
                conn.requestMethod="POST"
                conn.doOutput=true
                val boundary="RCR"+java.util.UUID.randomUUID().toString()
                val head=("--"+boundary+"\r\nContent-Disposition: form-data; name=\"file\"; filename=\"drive.csv\"\r\n"+
                    "Content-Type: text/csv\r\n\r\n").toByteArray()
                val end=("\r\n--"+boundary+"--\r\n").toByteArray()
                conn.setRequestProperty("Content-Type",if(gameFile!=null)"multipart/form-data; boundary="+boundary else "application/json")
                val size=body?.size?.toLong() ?: (requireNotNull(gameFile).length()+head.size+end.size)
                conn.setFixedLengthStreamingMode(size)
                conn.outputStream.buffered().use { out->
                    sending=true
                    if(gameFile!=null) {
                        out.write(head)
                        gameFile.inputStream().use { it.copyTo(out) }
                        out.write(end)
                    } else out.write(requireNotNull(body))
                }
            }
            val status=conn.responseCode
            val retry=conn.getHeaderField("Retry-After")?.toLongOrNull()?.coerceIn(30,86400)?:60L
            val max=if(!game && body==null)3_500_000 else 65536
            val stream=if(status in 200..299)conn.inputStream else conn.errorStream
            val data=stream?.bufferedReader()?.use{ src->
                val result=StringBuilder()
                val buf=CharArray(4096)
                while(true){
                    val count=src.read(buf)
                    if(count<0) break
                    if(result.length+count>max) throw IOException()
                    result.append(buf,0,count)
                }
                result.toString()
            }?:""
            return Reply(status,data,retry)
        } catch(_:IOException){
            if(!sending || !game)throw Unavailable()
            // The server might have received a whole game file. Never guess or auto-replay it.
            return Reply(0,"",0)
        } finally {conn.disconnect()}
    }
    fun validate(dest:Destination,key:String):String? {
        val reply=execute(dest,key)
        require(reply.code==200)
        if(dest==Destination.GAME) {
            require(Delivery.validPlayer(reply.body))
            return null
        }
        Delivery.readTeam(reply.body)
        return reply.body
    }
    fun radio(key:String,part:RadioReports.Part)=execute(Destination.GAME,key,body=RadioReports.sign(key,part))
    fun game(key:String,file:File)=execute(Destination.GAME,key,gameFile=file)
    fun team(key:String,body:ByteArray)=execute(Destination.TEAM,key,body=body)
}

class SyncWorker(ctx:Context,params:WorkerParameters):CoroutineWorker(ctx,params) {
    override suspend fun doWork():Result=withContext(Dispatchers.IO){
        val id=inputData.getLong("row",-1)
        val dest=Destination.entries.getOrNull(inputData.getInt("target",-1))?:return@withContext Result.failure()
        Drives.init(applicationContext)
        val job=Drives.claim(id,dest)?:return@withContext Result.success()
        var retryAfter=0L
        val response=try{
            val reply=if(dest==Destination.GAME) {
                val f=Drives.file(id)
                if(!f.isFile || f.length() !in 1..DriveCsv.MAX_BYTES.toLong() || Drives.hash(f)!=job.checksum)
                    throw IOException("Local file changed")
                Gateway.game(job.key,f)
            } else Gateway.team(job.key,Delivery.contribution(job.nonce,job.samples).toByteArray())
            retryAfter=reply.retryAfter
            Delivery.receipt(dest==Destination.TEAM,reply.code,reply.body,job.samples.count{it.shareable()})
        }catch(_:Gateway.Unavailable){Delivery.Receipt(Status.QUEUED)}
        catch(_:Exception){Delivery.Receipt(Status.UNKNOWN)}
        val attempts=runAttemptCount+inputData.getInt("previous",0)
        val final=if(response.state==Status.QUEUED && attempts>=6) Delivery.Receipt(Status.REFUSED) else response
        Drives.complete(id,dest,final)
        if(dest==Destination.TEAM && final.state==Status.RECEIVED)Drives.refreshTeam()
        if(final.state==Status.QUEUED){
            if(retryAfter>60) {
                schedule(applicationContext,id,dest,retryAfter,true,attempts+1)
                return@withContext Result.success()
            }
            return@withContext Result.retry()
        }
        Result.success()
    }
    companion object {
        fun schedule(ctx:Context,id:Long,dest:Destination,delay:Long=0,append:Boolean=false,previous:Int=0) {
            val work=OneTimeWorkRequestBuilder<SyncWorker>()
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL,60,TimeUnit.SECONDS)
                .setInitialDelay(delay,TimeUnit.SECONDS)
                .setInputData(workDataOf("row" to id,"target" to dest.ordinal,"previous" to previous)).build()
            WorkManager.getInstance(ctx).enqueueUniqueWork("send-"+id+"-"+dest.name,
                if(append) ExistingWorkPolicy.APPEND_OR_REPLACE else ExistingWorkPolicy.KEEP,work)
        }
    }
}
