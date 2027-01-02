package org.canadaverse.rcr

import android.content.Context
import android.os.SystemClock
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import java.util.concurrent.atomic.AtomicLong

enum class Page { MAP, TEAM, DRIVES, GEAR, PREVIEW, DRIVE, DONE }
enum class Sheet { NONE, SEARCH, SQUARES, DIRECTIONS, INFO, CONFIRM_END, GEAR, LAYERS }
enum class Pick { START, END }
data class Camera(val points: List<Geo.P>, val zoom: Double, val serial: Long)
data class DriveState(
    val page: Page = Page.MAP, val sheet: Sheet = Sheet.NONE,
    val region: Region? = null, val board: Game.Board? = null,
    val density:Density=Density.EMPTY, val showHeat:Boolean=true, val focus:Game.Focus=Game.Focus.NEARBY,
    val usingAircraft:Boolean=false,val usingMesh:Boolean=false,
    val freeAt:Geo.P?=null,val free:Boolean=false, val recorded:Int=0,val aircraft:Int=0,val meshNodes:Int=0,
    val refreshing: Boolean = false, val offline: Boolean = true, val loadError: String? = null,
    val targets: List<Int> = emptyList(), val undo: List<Int> = emptyList(),
    val start: Place = Place("Hespeler",Cambridge.HESPELER,"town"), val fixTime: Long = 0,
    val end: Place? = null, val pick: Pick? = null, val searchFor: Pick? = null,
    val browse:Place? = null, val camera: Camera? = null, val extra: Int = 20,
    val device: Device = Device.BISCUIT, val busy: Boolean = false, val choices: Planner.Options? = null,
    val quickOnly:Boolean=false, val expanded: Boolean = false, val showOwners: Boolean = true, val showChanges: Boolean = true,
    val trip: Planner.Plan? = null, val frame: Guidance.Frame? = null, val simulation: Boolean = false,
    val follow: Boolean = true, val paused: Boolean = false, val mute: Boolean = false, val voice: Boolean = false,
    val guidanceStatus: String? = null, val reroutes: Int = 0, val started: Long = 0, val travelled: Double = 0.0,
    val uniqueMetres:Double=0.0,val elapsed: Long = 0, val totalAtLaunch: Int = 0, val completed: Int = 0
) {
    val preview get() = if (expanded) choices?.more else choices?.direct
    val round get() = end == null
    val isGps get() = start.kind=="gps"
    val searchCenter get() = browse ?: start
    val selected get() = if(page == Page.DRIVE) trip else preview
}

object Session {
    val flow = MutableStateFlow(DriveState())
    val messages = MutableStateFlow<String?>(null)
    val state get() = flow.value
    fun change(f: (DriveState)->DriveState) = flow.update(f)
    fun message(t: String) { messages.value=t }
    private val serial = AtomicLong()
    private val scope = CoroutineScope(SupervisorJob()+Dispatchers.Main.immediate)
    private val worker = Dispatchers.Default.limitedParallelism(1)
    private var work: Job?=null
    private lateinit var data: Data
    private var lastRefresh=0L
    fun init(context: Context) {
        if(::data.isInitialized) return
        Drives.open(context.applicationContext)
        data=Data(context.applicationContext as android.app.Application)
        val saved=context.getSharedPreferences("settings",Context.MODE_PRIVATE)
        change{it.copy(device=Device.entries.firstOrNull { d-> d.name==saved.getString("device","") }?:Device.NONE,
            showHeat=saved.getBoolean("heat",true),
            mute=saved.getBoolean("mute",false), extra=saved.getInt("minutes",20))}
        scope.launch {
            val packed=withContext(Dispatchers.IO) { runCatching { data.offline() }.getOrNull() }
            change { it.copy(board=packed) }
            refresh(automatic=false)
        }
        scope.launch {
            try {
                val region=withContext(Dispatchers.IO){ data.region() }
                change{it.copy(region=region,density=region.density)}
                Drives.evidence.collect { history->
                    val d=withContext(Dispatchers.Default){region.density.withHistory(history.phone,history.team)}
                    change{it.copy(density=d)}
                }
            } catch(e:Exception) {
                change { it.copy(loadError="Road pack unavailable. Check free storage and reopen RCR Drive.") }
            }
        }
    }
    fun changedPrefs(ctx: Context) {
        ctx.getSharedPreferences("settings",Context.MODE_PRIVATE).edit().putString("device",state.device.name)
            .putBoolean("heat",state.showHeat).putBoolean("mute",state.mute).putInt("minutes",state.extra).apply()
    }
    fun refresh(automatic:Boolean=false) {
        if(state.refreshing || state.page==Page.DRIVE || !::data.isInitialized) return
        if(automatic && (state.busy||state.page==Page.PREVIEW))return
        if(automatic && SystemClock.elapsedRealtime()-lastRefresh<290000) return
        lastRefresh=SystemClock.elapsedRealtime()
        change { it.copy(refreshing=true) }
        scope.launch {
            launch(Dispatchers.IO){Drives.refreshTeam(false)}
            val next=withContext(Dispatchers.IO){runCatching { data.sync(state.board) }.getOrNull()}
            change { it.copy(board=next?:it.board,offline=next==null,refreshing=false) }
            if(next==null && !automatic) message(if(state.board==null) "Offline map ready. Refresh for team data." else "Using the last saved grid")
        }
    }
    fun setCamera(points: List<Geo.P>,zoom:Double=12.7) {
        if(points.isNotEmpty()) change{it.copy(camera=Camera(points,zoom,serial.incrementAndGet()))}
    }
    fun framePlan() {
        val s=state
        if(s.targets.isEmpty()){
            setCamera(listOf(s.searchCenter.at),11.95)
            return
        }
        val points=s.targets.flatMap {
            listOf(Geo.P(Geo.south(it),Geo.west(it)),Geo.P(Geo.south(it)+.02,Geo.west(it)+.02))
        }+s.start.at+listOfNotNull(s.end?.at)
        setCamera(points)
    }
    fun page(p:Page) {
        if(state.busy || state.page==Page.DRIVE) return
        change { it.copy(page=p,sheet=Sheet.NONE,pick=null) }
    }
    fun sheet(sheet:Sheet) {change { it.copy(sheet=sheet) }}
    fun search(which:Pick?=null) {change{it.copy(sheet=Sheet.SEARCH,searchFor=which)}}
    fun choose(p:Place) {
        when(state.searchFor) {
            Pick.START -> change { it.copy(start=p,browse=null,fixTime=0,choices=null) }
            Pick.END -> change { it.copy(end=p,choices=null) }
            null -> change {
                if(!it.isGps && it.targets.isEmpty() && it.end==null && it.start.kind!="pin")
                    it.copy(start=p,browse=null,fixTime=0,choices=null)
                else it.copy(browse=p)
            }
        }
        change {it.copy(page=Page.MAP,sheet=Sheet.NONE,pick=null)}
        setCamera(listOf(p.at),if(state.searchFor==null)11.95 else 12.8)
    }
    fun mapTap(p:Geo.P) {
        val s=state
        if(s.busy || s.page!=Page.MAP || s.region==null) return
        if(s.pick!=null) {
            change{it.copy(searchFor=s.pick)}
            choose(Place("Map pin",p,"pin"))
        } else toggle(p.key())
    }
    fun toggle(k:Int) {
        if(state.busy) return
        val set=state.targets
        if(k !in set) {
            if(set.size>=Planner.MAX) return message("Select up to "+Planner.MAX+" squares")
            if(state.region?.roads?.points(k).isNullOrEmpty()) return message("No through road in this square or outside the road pack")
        }
        change{it.copy(targets=if(k in set) set-k else set+k,undo=set,choices=null)}
    }
    fun preset() {
        change{it.copy(targets=Cambridge.EIGHT,browse=null,undo=it.targets,end=null,page=Page.MAP,choices=null,sheet=Sheet.NONE)}
        framePlan()
    }
    fun gps(at:Geo.P) {
        if(state.busy) return
        val recompute=state.page==Page.PREVIEW
        val preferCoverage=state.expanded
        change{it.copy(start=Place("My location",at,"gps"),browse=null,fixTime=SystemClock.elapsedRealtime(),
            page=Page.MAP,choices=null,sheet=Sheet.NONE,pick=null)}
        if(recompute) {
            framePlan()
            calculate(preferCoverage)
        } else if(state.targets.isNotEmpty()) framePlan() else setCamera(listOf(at),13.3)
    }
    fun abort(){
        work?.cancel()
        if(state.busy && state.page!=Page.DRIVE) {
            change{it.copy(page=Page.MAP,busy=false,choices=null,expanded=false)}
            framePlan()
        } else change{it.copy(busy=false)}
    }
    fun takeQuick() {
        if(state.page!=Page.PREVIEW||!state.busy||state.choices==null)return
        work?.cancel()
        change{it.copy(busy=false,expanded=false,quickOnly=true)}
        fitTrip()
    }
    fun calculate(preferCoverage:Boolean=true) {
        val s=state
        val region=s.region?:return
        if(s.busy||s.targets.isEmpty()||s.page!=Page.MAP) return
        change{it.copy(busy=true,choices=null,expanded=false,quickOnly=false,pick=null,sheet=Sheet.NONE)}
        work=scope.launch {
            val job=currentCoroutineContext().job
            try {
                val choices=runInterruptible(worker) {
                    Planner(region.roads,s.board,s.density).plan(s.start.at,s.end?.at?:s.start.at,s.targets,s.extra){ first->
                        scope.launch {
                            if(job.isActive && state.busy && state.page==Page.MAP) {
                                change{it.copy(page=Page.PREVIEW,choices=Planner.Options(first,null),expanded=false)}
                                fitTrip()
                            }
                        }
                    }
                }
                change {it.copy(page=Page.PREVIEW,choices=choices,expanded=preferCoverage && choices.more!=null,busy=false,sheet=Sheet.NONE)}
                fitTrip()
            } catch (e:CancellationException) { throw e }
            catch(e:Exception) {
                change {it.copy(busy=false)}
                message(if(e is Roads.NoRoute) e.message?:"No route" else "Directions unavailable. Review your start and destination.")
            }
        }
    }
    fun fitTrip() {
        val plan=state.selected?:return
        val line=plan.trip.line
        val south=line.minOf { it.lat };val north=line.maxOf { it.lat }
        val west=line.minOf { it.lon };val east=line.maxOf { it.lon }
        setCamera(listOf(Geo.P(south,west),Geo.P(north,east))+state.targets.flatMap{
            listOf(Geo.P(Geo.south(it),Geo.west(it)),Geo.P(Geo.south(it)+.02,Geo.west(it)+.02))
        })
    }
    fun edit() {
        change{it.copy(page=Page.MAP,sheet=Sheet.NONE,choices=null)}
        framePlan()
    }
    fun clearPrivateTrip(){
        abort()
        val s=state
        flow.value=DriveState(region=s.region,board=s.board,offline=s.offline,device=s.device,extra=s.extra,
            mute=s.mute,showOwners=s.showOwners,showChanges=s.showChanges,showHeat=s.showHeat,density=s.density)
        setCamera(listOf(Cambridge.HESPELER),12.4)
    }
    private fun receiversActive()=AircraftReceiver.status.value.phase in
        setOf(AircraftReceiver.Phase.CONNECTING,AircraftReceiver.Phase.RECEIVING)
    fun startRecording() {
        val s=state
        if(s.busy || s.page!=Page.DRIVES || s.region==null || !s.isGps)return
        engine=null;matched=null
        change{it.copy(page=Page.DRIVE,free=true,freeAt=s.start.at,device=Device.PHONE,targets=emptyList(),
            trip=null,choices=null,frame=null,end=null,follow=true,simulation=false,recorded=0,
            usingAircraft=receiversActive(),usingMesh=MeshReceiver.view.value.active,
            sheet=Sheet.NONE,started=SystemClock.elapsedRealtime(),guidanceStatus="Acquiring GPS",travelled=0.0)}
        setCamera(listOf(s.start.at),14.0)
    }
    fun drive(demo:Boolean) {
        val s=state
        val plan=s.preview?:return
        if(!demo && !s.isGps) return
        if(demo){MeshReceiver.stop();AircraftReceiver.stop()}
        matched=Coverage(s.targets)
        engine=Guidance(plan.trip,s.targets,emptyList(),matched)
        lastReroute=0
        priorMetres=0.0
        val f=if(demo) engine!!.rehearsal(0.0) else null
        change { it.copy(page=Page.DRIVE,trip=plan,frame=f,simulation=demo,paused=false,follow=true,
            usingAircraft=!demo && receiversActive(),usingMesh=!demo && MeshReceiver.view.value.active,
            sheet=Sheet.NONE,started=SystemClock.elapsedRealtime(),guidanceStatus=if(demo)null else "Acquiring GPS",
            travelled=0.0,totalAtLaunch=it.targets.size,reroutes=0) }
        setCamera(listOf(plan.trip.line.first()),15.5)
        if(demo) rehearse()
    }
    private var engine:Guidance?=null
    private var matched:Coverage?=null
    private var lastReroute=0L
    private var priorMetres=0.0
    private fun rehearse() {
        work=scope.launch {
            while(state.simulation && state.page==Page.DRIVE) {
                delay(120)
                if(!state.paused) advance(22.0)
            }
        }
    }
    fun advance(distance:Double) {
        val s=state
        if(!s.simulation||s.page!=Page.DRIVE) return
        val f=engine?.rehearsal((s.frame?.along?:0.0)+distance)?:return
        change{it.copy(frame=f,travelled=f.along)}
        if(f.finished || f.remaining<1) finish()
    }
    fun received(fix:Guidance.Fix) {
        val s=state
        if(s.page!=Page.DRIVE||s.simulation||s.busy) return
        if(s.free){
            val delta=s.freeAt?.distance(fix.at)?:0.0
            if(delta>=6 || s.guidanceStatus!=null)
                change{it.copy(freeAt=fix.at,travelled=it.travelled+delta,guidanceStatus=null)}
            return
        }
        val f=engine?.update(fix)?:return
        change{it.copy(frame=f,completed=f.visited.size,travelled=priorMetres+f.along, guidanceStatus=if(f.offRoute)"Off route" else null)}
        if(f.finished) finish()
        else if(f.reroute && (lastReroute==0L||fix.elapsedMs-lastReroute>=16000)) reroute(fix,f)
    }
    private fun reroute(fix:Guidance.Fix,f:Guidance.Frame) {
        val s=state
        val roads=s.region?.roads?:return
        val pending=engine?.pending()?:return
        val goal=s.end?.at?:s.start.at
        lastReroute=fix.elapsedMs
        change{it.copy(busy=true,guidanceStatus="Rerouting")}
        work=scope.launch {
            try {
                val route=runInterruptible(worker) {
                    Planner(roads,s.board,s.density).resume(requireNotNull(s.trip),fix.at,goal,pending,f,
                        if(s.expanded) s.extra else 0)
                }
                engine=Guidance(route.trip,s.targets,f.visited,matched)
                val startFrame=engine?.update(fix)
                val displayRoute=Planner.Plan(route.trip,route.vias,route.coverage,f.visited.toList()+route.order)
                priorMetres=s.travelled
                change {it.copy(busy=false,frame=startFrame,trip=displayRoute,reroutes=it.reroutes+1,guidanceStatus="Route updated")}
            } catch(e:CancellationException){throw e}
              catch(e:Exception){change{it.copy(busy=false,guidanceStatus="No route from here")}}
        }
    }
    fun exitRehearsal() {
        val s=state
        if(!s.simulation || s.choices==null || (s.page!=Page.DRIVE && s.page!=Page.DONE))return
        abort()
        engine=null;matched=null
        change { it.copy(page=Page.PREVIEW,sheet=Sheet.NONE,trip=null,frame=null,simulation=false,
            paused=false,follow=true,guidanceStatus=null,started=0L,travelled=0.0,uniqueMetres=0.0,
            completed=0,totalAtLaunch=0,elapsed=0L,reroutes=0) }
        fitTrip()
    }
    fun finish() {
        if(state.page!=Page.DRIVE) return
        abort()
        val visited=engine?.visited()?.size?:0
        val unique=engine?.uniqueMetres()?:0.0
        engine=null;matched=null
        val s=state
        if(s.simulation) {
            change { it.copy(page=Page.DONE,sheet=Sheet.NONE,trip=null,frame=null,
                elapsed=SystemClock.elapsedRealtime()-s.started,uniqueMetres=unique,completed=visited) }
            return
        }
        RadioTrip.finish()
        val aircraft=if(s.usingAircraft)AircraftReceiver.count.value else 0
        val nodes=if(s.usingMesh)MeshReceiver.count.value else 0
        MeshReceiver.stop()
        AircraftReceiver.stop()
        // Only aggregate totals survive into the real drive's finish screen.
        flow.value=DriveState(page=Page.DONE,region=s.region,board=s.board,offline=s.offline,
            device=s.device,extra=s.extra,mute=s.mute,simulation=s.simulation,density=s.density,
            showHeat=s.showHeat,recorded=s.recorded,free=s.free,aircraft=aircraft,meshNodes=nodes,
            usingAircraft=s.usingAircraft,usingMesh=s.usingMesh,elapsed=SystemClock.elapsedRealtime()-s.started,
            travelled=s.travelled,uniqueMetres=unique,reroutes=s.reroutes,totalAtLaunch=s.totalAtLaunch,completed=visited)
    }
}
