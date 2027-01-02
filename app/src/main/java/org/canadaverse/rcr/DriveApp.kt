package org.canadaverse.rcr

import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay

@Composable fun DriveApp(locating:Boolean,locate:(Boolean)->Unit) {
    val s by Session.flow.collectAsStateWithLifecycle()
    val message by Session.messages.collectAsStateWithLifecycle()
    val ctx=LocalContext.current
    MaterialTheme(colorScheme=darkColorScheme(primary=Lime,secondary=Purple,tertiary=Cyan,background=Ink,
        surface=Panel,onPrimary=Ink,onSurface=White,onSurfaceVariant=Muted,outline=Edge)){
        val driving=s.page==Page.DRIVE
        val main=s.page in listOf(Page.MAP,Page.DRIVES,Page.TEAM,Page.GEAR)
        LaunchedEffect(driving) {
            val window=(ctx as? MainActivity)?.window
            if(driving)window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            else window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        if(driving && s.simulation) {
            val voice=remember{Voice(ctx)}
            DisposableEffect(voice){onDispose{voice.close()}}
            LaunchedEffect(s.frame?.turn,s.frame?.toTurn,s.mute,s.paused){voice.update(s)}
        }
        BackHandler(enabled=s.sheet!=Sheet.NONE || s.page!=Page.MAP || s.pick!=null || s.busy || s.targets.isNotEmpty()){
            when{
                s.sheet!=Sheet.NONE -> Session.sheet(Sheet.NONE)
                driving -> Session.sheet(Sheet.CONFIRM_END)
                s.busy -> Session.abort()
                s.pick!=null -> Session.change{it.copy(pick=null)}
                s.page==Page.PREVIEW -> Session.edit()
                s.page==Page.DONE -> if(s.simulation)Session.exitRehearsal() else Session.clearPrivateTrip()
                s.page!=Page.MAP -> Session.page(Page.MAP)
                else -> Session.change{it.copy(undo=it.targets,targets=emptyList())}
            }
        }
        BoxWithConstraints(Modifier.fillMaxSize().background(Ink).safeDrawingPadding()) {
            val wide=maxWidth>maxHeight && maxWidth>=560.dp
            val side=(maxWidth*(if(driving).42f else .46f)).coerceIn(292.dp,360.dp)
            val short=maxHeight<710.dp
            Column(Modifier.fillMaxSize()) {
                if(!driving && s.page!=Page.DONE && !wide) Header(s)
                Box(Modifier.weight(1f).fillMaxWidth()){
                    when(s.page){
                        Page.TEAM->TeamPage(s)
                        Page.DRIVES->DrivesPage(s,locating,locate)
                        Page.GEAR->GearPage(s)
                        Page.DONE->TripEnd(s)
                        else->Field(s,wide,short,side,locating,locate)
                    }
                }
                if(main && s.pick==null && !s.busy) Footer(s,short || wide)
            }
            if(s.sheet!=Sheet.NONE) Dialogs(s,locate,wide)
            if(message!=null) {
                LaunchedEffect(message){delay(3800);Session.messages.value=null}
                Snackbar(Modifier.align(Alignment.TopCenter).padding(10.dp),containerColor=Tile,contentColor=White,
                    dismissAction={Tool(R.drawable.ic_x,"Dismiss"){Session.messages.value=null}}) {
                    Txt(message?:"",14,lines=4)
                }
            }
        }
    }
}
@Composable private fun Header(s:DriveState) {
    Row(Modifier.fillMaxWidth().height(59.dp).padding(start=12.dp,end=8.dp),verticalAlignment=Alignment.CenterVertically) {
        Crest(42)
        Spacer(Modifier.width(9.dp))
        Row(Modifier.weight(1f)){Txt("RCR ",22,White,display=true);Txt("DRIVE",22,Lime,display=true)}
        val b=s.board
        var now by remember { mutableLongStateOf(System.currentTimeMillis()/1000) }
        LaunchedEffect(b?.checked){while(true){now=System.currentTimeMillis()/1000;delay(30000)}}
        val stale=b==null||now-b.through>1800
        Row(Modifier.height(46.dp).clickable { Session.refresh() },verticalAlignment=Alignment.CenterVertically) {
            when{
                s.refreshing->CircularProgressIndicator(Modifier.size(13.dp),color=Lime,strokeWidth=2.dp)
                else->I(if(s.offline)R.drawable.ic_wifioff else R.drawable.ic_activity,"Refresh grid",if(stale||s.offline)Warning else Lime,16)
            }
            Spacer(Modifier.width(5.dp))
            Txt(if(b==null) (if(s.refreshing)"Grid" else "Offline") else age(b.through),12,if(stale)Warning else Muted)
        }
        Spacer(Modifier.width(4.dp))
        Tool(if(s.device==Device.PHONE)R.drawable.ic_wifi else R.drawable.ic_radio,"Collector",if(s.device==Device.NONE)Muted else Lime,Tile,40){Session.sheet(Sheet.GEAR)}
    }
}
@Composable private fun Footer(s:DriveState,compact:Boolean) {
    Rule()
    Row(Modifier.fillMaxWidth().background(Ink).height(if(compact)49.dp else 62.dp)){
        listOf(Triple(Page.MAP,"Map",R.drawable.ic_map),Triple(Page.DRIVES,"Drives",R.drawable.ic_history),Triple(Page.TEAM,"Team",R.drawable.ic_crown),Triple(Page.GEAR,"Gear",R.drawable.ic_radio)).forEach{(page,title,drawable)->
            val fg=if(s.page==page)Cyan else Muted
            Column(Modifier.weight(1f).fillMaxHeight().clickable { Session.page(page) },horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.Center){
                I(drawable,null,fg,if(compact)18 else 21)
                V(if(compact)1 else 3);Txt(title,12,fg,true)
            }
        }
    }
}
@Composable private fun Field(s:DriveState,wide:Boolean,short:Boolean,side:Dp,locating:Boolean,locate:(Boolean)->Unit) {
    val region=s.region
    if(region==null){
        Column(Modifier.fillMaxSize().padding(30.dp),horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.Center) {
            Crest(96);V()
            Txt(s.loadError?:"Opening Ontario roads",18,lines=3)
            if(s.loadError==null){V();LinearProgressIndicator(Modifier.fillMaxWidth(),color=Lime)}
        }
        return
    }
    val context=LocalContext.current
    var attempt by remember { mutableIntStateOf(0) }
    val map=remember(region,wide,attempt){PatrolMap(context,region)}
    val retry={attempt+=1}
    val controls:@Composable ()->Unit={
        when{
            s.busy&&s.page!=Page.DRIVE->Column(Modifier.fillMaxWidth().padding(16.dp)){
                val quick=s.choices?.direct
                Txt(if(quick==null)"Ordering ${s.targets.size} squares" else "Comparing hot zones",19,White,true)
                V(8)
                if(quick!=null){
                    Txt("Quick  ·  ${duration(quick.trip.seconds)}  ·  ${km(quick.trip.meters)}",14,Cyan,true,lines=2)
                    V(9)
                }
                LinearProgressIndicator(Modifier.fillMaxWidth(),color=Lime)
                V()
                Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                    Action("Cancel",R.drawable.ic_x,Modifier.weight(1f)){Session.abort()}
                    if(quick!=null)Action("Use Quick",R.drawable.ic_navigation,Modifier.weight(1.2f),true){Session.takeQuick()}
                }
            }
            s.page==Page.PREVIEW->Preview(s,locating,locate)
            s.page==Page.DRIVE->{
                if(wide) {
                    NextTurn(s,Modifier)
                    Rule()
                }
                Driving(s)
                if(wide && !s.simulation && s.frame!=null && s.guidanceStatus==null) FollowingTurn(s)
            }
            s.pick!=null->Row(Modifier.fillMaxWidth().padding(12.dp),verticalAlignment=Alignment.CenterVertically){
                Txt(if(s.pick==Pick.START)"Pin the start" else "Pin the finish",18,White,true,Modifier.weight(1f))
                Action("Cancel",R.drawable.ic_x){Session.change{it.copy(pick=null)}}
            }
            else->PlannerControls(s,short)
        }
    }
    val scroll=rememberScrollState()
    LaunchedEffect(s.page,s.busy,s.pick) { scroll.scrollTo(0) }
    val panel=Modifier.background(Panel).verticalScroll(scroll)
    if(wide){
        Row(Modifier.fillMaxSize()){
            MapArea(s,map,Modifier.weight(1f).fillMaxHeight(),locating,locate,true,retry,sidePanel=true)
            Column(Modifier.fillMaxHeight().width(side).then(panel)){controls()}
        }
    }else{
        Column(Modifier.fillMaxSize()){
            MapArea(s,map,Modifier.fillMaxWidth().weight(1f),locating,locate,short,retry)
            Rule()
            val cap=if(short && s.page==Page.PREVIEW)300.dp else if(short)265.dp else 345.dp
            Column(Modifier.fillMaxWidth().heightIn(max=cap).then(panel)){controls()}
        }
    }
}
@Composable private fun MapArea(s:DriveState,map:PatrolMap,modifier:Modifier,locating:Boolean,locate:(Boolean)->Unit,compact:Boolean,retry:()->Unit,sidePanel:Boolean=false) {
    val drive=s.page==Page.DRIVE
    val actionColor=Ink.copy(alpha=.95f)
    BoxWithConstraints(modifier.clip(androidx.compose.ui.graphics.RectangleShape)){
        val room=maxHeight>305.dp
        val tall=maxHeight>350.dp
        NativeMap(map,s,Modifier.fillMaxSize())
        if(!map.loaded || map.failed) {
            var slow by remember(map){mutableStateOf(false)}
            LaunchedEffect(map){delay(10000);slow=true}
            Row(Modifier.align(Alignment.Center).clip(Curve).background(actionColor)
                .padding(horizontal=12.dp,vertical=9.dp),verticalAlignment=Alignment.CenterVertically,
                horizontalArrangement=Arrangement.spacedBy(9.dp)){
                if(!map.failed)CircularProgressIndicator(Modifier.size(16.dp),color=Cyan,strokeWidth=2.dp)
                Txt(if(map.failed)"Map unavailable" else "Opening map",14,White,true)
                if(map.failed || slow) Tool(R.drawable.ic_refreshcw,"Reload map",Cyan,Tile,40,retry)
            }
        }
        if(s.page==Page.MAP && s.pick==null && !s.busy){
            Row(Modifier.align(Alignment.TopStart).padding(12.dp).clip(Curve).background(actionColor)
                .border(1.dp,Edge,Curve).clickable{Session.search()}.heightIn(min=44.dp).padding(horizontal=12.dp),
                verticalAlignment=Alignment.CenterVertically){
                I(R.drawable.ic_search,null,Lime,17);Spacer(Modifier.width(8.dp))
                Txt("Find a town",14,White,true)
            }
        }
        if(drive && !sidePanel) NextTurn(s,Modifier.align(Alignment.TopCenter))
        Column(Modifier.align(Alignment.BottomEnd).padding(end=10.dp,bottom=20.dp).clip(Curve)
            .background(actionColor).border(1.dp,Edge,Curve),horizontalAlignment=Alignment.CenterHorizontally){
            if(!drive && room && (tall || s.targets.isEmpty() || s.page==Page.PREVIEW)) {
                Tool(R.drawable.ic_layers,"Map layers",if(s.showOwners)Lime else Muted){Session.sheet(Sheet.LAYERS)}
                Tool(R.drawable.ic_plus,"Zoom in"){map.zoom(true)}
                Tool(R.drawable.ic_minus,"Zoom out"){map.zoom(false)}
            }
            if(!drive && s.targets.isNotEmpty()){
                Tool(R.drawable.ic_crosshair,"Fit route"){ if(s.page==Page.PREVIEW) Session.fitTrip() else Session.framePlan() }
            }
            if(s.page!=Page.PREVIEW && (!s.busy || drive)) {
                if(locating) Box(Modifier.size(44.dp),contentAlignment=Alignment.Center){CircularProgressIndicator(Modifier.size(19.dp),color=Cyan,strokeWidth=2.dp)}
                else Tool(R.drawable.ic_locatefixed,if(drive)"Follow" else "Use GPS start",Cyan){
                    if(drive) {
                        Session.change{it.copy(follow=true)}
                        s.frame?.let{ Session.setCamera(listOf(it.position),15.5) }
                    }else locate(false)
                }
            }
        }
        if(!drive && room && s.showHeat && s.page==Page.MAP && s.targets.isEmpty()) {
            Row(Modifier.align(Alignment.BottomStart).padding(start=10.dp,bottom=24.dp).clip(Curve).background(actionColor)
                .padding(horizontal=9.dp,vertical=6.dp),horizontalArrangement=Arrangement.spacedBy(12.dp)){
                IconText(R.drawable.ic_flame,"Estimate",Hot,12);IconText(R.drawable.ic_flame,"Drive data",Measured,12)
            }
        }
        Txt("© OpenStreetMap contributors",10,White,false,Modifier.align(Alignment.BottomStart)
            .background(Ink.copy(.84f)).clickable{Session.sheet(Sheet.INFO)}.padding(horizontal=6.dp,vertical=2.dp))
    }
}
