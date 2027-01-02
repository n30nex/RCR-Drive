package org.canadaverse.rcr

import android.util.AtomicFile
import com.google.gson.JsonParser
import java.io.File
import java.net.URL
import java.util.zip.ZipInputStream
import javax.net.ssl.HttpsURLConnection

data class Place(val name: String, val at: Geo.P, val kind: String)
data class Region(val folder: File, val places: List<Place>, val date: String, val roads: Roads, val density: Density) {
    fun town(at: Geo.P): String {
        val p = places.minByOrNull { it.at.distance(at) } ?: return "Ontario"
        return if (p.at.distance(at) < 16000) p.name else "Ontario"
    }
}

enum class Device(val title: String, val app: String?, val packageId: String?, val note: String) {
    PHONE("This phone", null, null, "Record fresh Android Wi-Fi observations during a GPS drive."),
    BISCUIT("Biscuit Pro", "Biscuit Manager", "com.hancockventuresllc.biscuitmanager", "Biscuit Manager controls recording and uploads."),
    GO("Wardrive Go", "Wardrive Go", "com.rocketgod.wardrive", "Wardrive Go controls recording and uploads."),
    ADV("Cardputer ADV + C5", null, null, "Start and stop on the ADV. The master combines its paired nodes."),
    NONE("Navigation only", null, null, "No collector selected.")
}

class Data(private val ctx: android.app.Application) {
    private fun asset(path: String) = ctx.assets.open(path).bufferedReader().use { it.readText() }
    private val cache = AtomicFile(File(ctx.noBackupFilesDir, "public-grid-v1"))
    fun region(): Region {
        val meta = JsonParser.parseString(asset("map/region.json")).asJsonObject
        val date = meta["date"].asString.take(10)
        val root = File(ctx.noBackupFilesDir,"grand-v1-$date")
        val ready = File(root,"ready")
        if (!ready.exists()) {
            val graph = File(root,"graph")
            graph.mkdirs()
            for (file in listOf("targets.bin","roads.pmtiles")) {
                ctx.assets.open("map/$file").use { input ->
                    File(root,file).outputStream().use { out -> input.copyTo(out) }
                }
            }
            ZipInputStream(ctx.assets.open("map/graph.zip").buffered()).use { src ->
                while (true) {
                    val entry = src.nextEntry ?: break
                    require(!entry.isDirectory && entry.name.matches(Regex("[a-z_]+")))
                    File(graph,entry.name).outputStream().buffered().use { src.copyTo(it) }
                    src.closeEntry()
                }
            }
        }
        val roads = Roads(root)
        ready.createNewFile()
        val places = JsonParser.parseString(asset("map/places.json")).asJsonArray.map {
            val parts = it.asJsonArray
            Place(parts[0].asString,Geo.P(parts[1].asDouble,parts[2].asDouble),parts[3].asString)
        }
        return Region(root,places,date,roads,Density.map(asset("map/districts.json"),date))
    }

    fun offline(): Game.Board? {
        // A public checkout has no seed. The last good device cache is independent of it.
        val cached = runCatching {
            val chunks = cache.readFully().toString(Charsets.UTF_8).split('\u0000',limit=2)
            Game.read(chunks[0],chunks.getOrNull(1))
        }.getOrNull()
        val packed = runCatching { Game.read(asset("team.json"),asset("history.json")) }.getOrNull()
        if (cached == null) return packed
        return if (packed != null && packed.checked > cached.checked) packed else cached
    }

    private fun public(name: String): String {
        // Both requests are identical for all players; never send viewport, device ID or location.
        val connection = URL("https://wcr.canadaverse.org/live/$name.json").openConnection() as HttpsURLConnection
        return try {
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            connection.readTimeout = 12000
            connection.connectTimeout = 8000
            connection.setRequestProperty("User-Agent","RCRDrive/1.0")
            require(connection.responseCode == 200)
            connection.inputStream.bufferedReader().use { src ->
                val out = StringBuilder()
                val buf = CharArray(8192)
                while(true) {
                    val n = src.read(buf)
                    if(n < 0) break
                    require(out.length + n <= 4_000_000)
                    out.append(buf,0,n)
                }
                out.toString()
            }
        } finally {
            connection.disconnect()
        }
    }

    fun sync(old: Game.Board?): Game.Board {
        val snapshot = public("territory")
        val hist = runCatching { public("history") }.getOrNull()
        val next = Game.read(snapshot, hist)
        require(next.checked >= (old?.checked ?: 0) && next.checked <= System.currentTimeMillis()/1000 + 600)
        if (old != null && (old.through > next.through ||
            old.checked == next.checked && old.historyStart != 0L && next.historyStart == 0L)) return old
        val out = cache.startWrite()
        try {
            out.write(snapshot.toByteArray())
            if (next.historyStart != 0L && hist != null) {
                out.write(0)
                out.write(hist.toByteArray())
            }
            cache.finishWrite(out)
        } catch(e: Exception) {
            cache.failWrite(out)
            throw e
        }
        return next
    }
}
