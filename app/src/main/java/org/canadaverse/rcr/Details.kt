package org.canadaverse.rcr

import android.content.Context
import android.content.Intent
import androidx.core.net.toUri
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import java.text.NumberFormat
import java.util.Locale
import kotlinx.coroutines.launch

private fun Context.openLink(url:String){
    runCatching { startActivity(Intent(Intent.ACTION_VIEW,url.toUri())) }.onFailure{Session.message("No browser available")}
}
private fun Context.openApp(device:Device){
    val app=packageManager.getLaunchIntentForPackage(device.packageId?:return)
    if(app==null)Session.message("${device.app} not installed")
    else runCatching{startActivity(app)}.onFailure{ Session.message("Unable to open ${device.app}") }
}
@Composable fun GearPage(s:DriveState){
    val ctx=LocalContext.current
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp)) {
        Txt("Gear",26,White,true);V()
        Eyebrow("Wi-Fi collector");V(6)
        Devices(s)
        V(18);Rule()
        Item(R.drawable.ic_cloudupload,"Drives & uploads","Import one trip or link your accounts",Cyan){Session.page(Page.DRIVES)}
        Rule()
        V(20);Eyebrow("Optional receivers")
        MeshPanel()
        Rule()
        AircraftPanel()
        V(8)
        Txt("USB-C OTG hub · RTL-SDR driver · 1090 MHz",13,Muted,lines=2)
        Item(R.drawable.ic_externallink,"RTL-SDR driver","Android · Google Play",Cyan){
            ctx.openLink("https://play.google.com/store/apps/details?id=marto.rtl_tcp_andro")
        }
        Txt("Counts stay local. To send public radio positions to WDGWars, enable Radio reports in Drives.",13,Muted,lines=4)
        V(18);Rule();V(14)
        Eyebrow("Navigation")
        Item(R.drawable.ic_volume2,"Offline voice",if(s.mute)"Muted" else "Phone speech engine",Lime,if(s.mute)"Off" else "On"){
            Session.change{it.copy(mute=!it.mute)};Session.changedPrefs(ctx)
        }
        Rule()
        CheckVoice()
        Rule()
        Item(R.drawable.ic_map,"Ontario road pack","Grand River area · "+(s.region?.date?:"Loading"),Cyan){Session.sheet(Sheet.INFO)}
    }
}
@Composable private fun CheckVoice() {
    val context=LocalContext.current
    val scope=rememberCoroutineScope()
    var waiting by remember {mutableStateOf(false)}
    var success by remember {mutableStateOf<Boolean?>(null)}
    val desc=when {
        waiting->"Checking the local speech engine"
        success==false->"Install an offline English voice in Android settings"
        success==true->"English prompt played"
        else->"Offline English · navigation volume"
    }
    Item(R.drawable.ic_headphones,if(waiting)"Testing voice" else "Test voice",desc,if(success==false)Warning else Cyan) {
        if(!waiting){
            waiting=true
            scope.launch {
                try {success=testOfflineVoice(context)}
                finally { waiting=false }
            }
        }
    }
    if(success==false && !waiting){
        Action("Speech settings",R.drawable.ic_settings2,Modifier.fillMaxWidth()){
            runCatching { context.startActivity(Intent("com.android.settings.TTS_SETTINGS")) }
                .onFailure { runCatching { context.startActivity(Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS)) } }
        }
        V()
    }
}
@Composable private fun Devices(s:DriveState) {
    val ctx=LocalContext.current
    Device.entries.forEach { d->
        val selected=s.device==d
        Row(Modifier.fillMaxWidth().clip(Curve).background(if(selected)Tile else Ink)
            .clickable { Session.change{it.copy(device=d)};Session.changedPrefs(ctx) }.padding(12.dp),
            verticalAlignment=Alignment.CenterVertically) {
            Box(Modifier.size(44.dp),contentAlignment=Alignment.Center){
                I(when(d){Device.PHONE->R.drawable.ic_wifi;Device.BISCUIT->R.drawable.ic_radio;Device.ADV->R.drawable.ic_radiotower;Device.GO->R.drawable.ic_signal;else->R.drawable.ic_compass},null,if(selected)Lime else Muted,26)
            }
            Spacer(Modifier.width(10.dp));Column(Modifier.weight(1f)){
                Txt(d.title,16,White,true,lines=2)
                d.app?.let{if(it!=d.title)Txt(it,13,Muted)}
            }
            I(if(selected)R.drawable.ic_circlecheck else R.drawable.ic_circledot,if(selected)"Selected" else null,if(selected)Lime else Muted)
        }
        V(5)
    }
    Txt(s.device.note,14,Muted,lines=3);V()
    if(s.device.app!=null)Action("Open ${s.device.app}",R.drawable.ic_externallink,Modifier.fillMaxWidth(),true){ctx.openApp(s.device)}
}
@Composable fun TeamPage(s:DriveState) {
    val ctx=LocalContext.current
    val b=s.board
    if(b==null){
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(18.dp)){
            Txt("Royal City Recon",25,White,true,lines=2)
            V(12)
            if(s.refreshing){
                Txt("Loading team standings",16,Muted)
                V()
                LinearProgressIndicator(modifier=Modifier.fillMaxWidth(),color=Lime,trackColor=Tile)
            } else {
                Txt("Team grid unavailable",18,White,true)
                V()
                Txt("Connect once to load ownership and recent changes. Route planning works offline.",15,Muted,lines=5)
                V(18)
                Action("Refresh grid",R.drawable.ic_refreshcw,Modifier.fillMaxWidth(),true){Session.refresh()}
            }
            V()
            Action("Back to map",R.drawable.ic_map,Modifier.fillMaxWidth()){Session.page(Page.MAP)}
        }
        return
    }
    val leaders=remember(b){b.owners.values.groupingBy{it.name}.eachCount().toList().sortedByDescending{it.second}}
    val mine=leaders.find{it.first==Game.RCR}?.second?:0
    val changes=remember(b,s.region) {
        (b.losses+b.gains).filter{ s.region?.roads?.points(it)?.isNotEmpty()==true }
            .sortedWith(compareByDescending<Int>{it in b.losses}.thenByDescending{b.history[it]?.lastChange?:0L}.thenBy{it}).take(12)
    }
    val recent=remember(b,s.region){ b.history.entries.sortedByDescending{it.value.lastChange}
        .filter{ it.key !in changes&&s.region?.roads?.points(it.key)?.isNotEmpty()==true }.take(6).map{it.key}}
    val nf=NumberFormat.getIntegerInstance(Locale.CANADA)
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal=18.dp,vertical=18.dp)){
        Row(verticalAlignment=Alignment.CenterVertically){
            Column(Modifier.weight(1f)){
                Txt("Royal City Recon",25,White,true,lines=2)
                Txt("Ontario · ${if(s.offline)"Saved grid" else "WDGWars"} · ${age(b.through)}",13,Muted)
            }
            Tool(R.drawable.ic_refreshcw,"Update",Lime,Tile){Session.refresh()}
        }
        V(18)
        Row(Modifier.fillMaxWidth()){
            Stat(nf.format(mine),"Squares",Lime);Stat(b.members.toString(),"Members");Stat("#${b.rank}","Global rank")
        }
        V();Rule();V()
        val rival=leaders.firstOrNull{it.first!=Game.RCR}
        if(rival!=null) {
            val gap=mine-rival.second
            val line=when {
                gap>0 -> "RCR leads ${rival.first} by ${nf.format(gap)} squares"
                gap<0 -> "RCR trails ${rival.first} by ${nf.format(-gap)} squares"
                else -> "RCR is tied with ${rival.first}"
            }
            Txt(line,15,White,true,lines=3)
            V(12)
        }
        Eyebrow("Ontario standings")
        leaders.take(4).forEachIndexed { i,p->
            val color=if(p.first==Game.RCR)Lime else Purple
            V(12)
            Row{Txt("${i+1}.  ${p.first}",15,White,true,Modifier.weight(1f));Txt(nf.format(p.second),15,color,true)}
            V(5)
            Box(Modifier.fillMaxWidth().height(5.dp).clip(Curve).background(Tile)){
                Box(Modifier.fillMaxWidth(p.second.toFloat()/leaders.first().second).fillMaxHeight().background(color))
            }
        }
        V(22)
        Eyebrow(if(b.dayValid)"Last 24 h · +${b.gains.size} / -${b.losses.size} Ontario" else "24 h data unavailable")
        V(4)
        V(8)
        Eyebrow("Road pack · recent changes")
        val list=(changes+recent).take(8)
        if(list.isEmpty())Txt("No recent changes in the road pack.",14,Muted,lines=2)
        for(key in list){
            val title=s.region?.town(Geo.center(key))?:"Ontario"
            val state=when(key){in b.losses->"Lost";in b.gains->"Gained";else->"Changed"}
            val dt=b.history[key]?.lastChange?.let{age(it)}?:"24 h"
            Item(R.drawable.ic_flag,title,"$state · $dt · ${b.owners[key]?.name?:"Unlisted"}",squareColor(s,key),Geo.code(key)){
                Session.page(Page.MAP)
                Session.setCamera(listOf(Geo.center(key)),13.7)
            }
            Rule()
        }
        V(18)
        Action("Team dashboard",R.drawable.ic_externallink,Modifier.fillMaxWidth()){ctx.openLink("https://wcr.canadaverse.org/")}
    }
}
@OptIn(ExperimentalMaterial3Api::class)
@Composable fun Dialogs(s:DriveState,locate:(Boolean)->Unit,wide:Boolean) {
    val ctx=LocalContext.current
    fun close()=Session.sheet(Sheet.NONE)
    if(s.sheet==Sheet.CONFIRM_END){
        AlertDialog(onDismissRequest={close()},title={Txt("End this "+if(s.simulation)"rehearsal?" else "drive?",21,White,true,lines=2)},
            text={Txt(when{
                s.simulation->"Return to your route preview."
                s.device==Device.PHONE->"Save this drive and send it to your linked accounts."
                else->"Guidance will stop. External collectors run separately."
            },14,Muted,lines=4)},
            confirmButton={TextButton(onClick={if(s.simulation)Session.exitRehearsal() else Session.finish()}){Txt(if(s.simulation)"Back to route" else "End",16,if(s.simulation)Lime else Danger,true)}},
            dismissButton={TextButton(onClick={close()}){Txt("Continue",16,Lime,true)}})
        return
    }
    val sheet=rememberModalBottomSheetState(skipPartiallyExpanded=true)
    ModalBottomSheet(onDismissRequest={close()},sheetState=sheet,containerColor=Panel,shape=RoundedCornerShape(topStart=8.dp,topEnd=8.dp),dragHandle=null){
        Column(Modifier.fillMaxWidth().fillMaxHeight(if(wide).98f else .83f).padding(horizontal=16.dp,vertical=8.dp)){
            Row(verticalAlignment=Alignment.CenterVertically){
                Txt(when(s.sheet){
                    Sheet.SEARCH->when(s.searchFor){Pick.START->"Start";Pick.END->"Finish";else->"Find a town"}
                    Sheet.GEAR->"Collector"
                    Sheet.SQUARES->"Drive options"
                    Sheet.INFO->"Maps & data"
                    Sheet.LAYERS->"Map layers"
                    else->"Route details"
                },22,White,true,Modifier.weight(1f))
                Tool(R.drawable.ic_x,"Close"){close()}
            }
            V(6)
            when(s.sheet){
                Sheet.SEARCH->Search(s,locate)
                Sheet.SQUARES->Squares(s,wide)
                Sheet.GEAR->Column(Modifier.verticalScroll(rememberScrollState())){Devices(s);CheckVoice()}
                Sheet.DIRECTIONS->Directions(s)
                Sheet.LAYERS->Layers(s)
                Sheet.INFO->Column(Modifier.verticalScroll(rememberScrollState())){
                    Item(R.drawable.ic_map,"Grand River road pack",s.region?.date?:"Loading",Cyan)
                    Txt("Cambridge, KW, Guelph, Hamilton and nearby towns. Routing uses an offline map without live traffic or closures. Follow road signs.",15,Muted,lines=6);V()
                    Txt("Planned routes stay in memory. Phone recordings include GPS positions. WDGWars gets your approved CSV; Canadaverse gets area totals only. The public grid has owners, not levels or scores.",15,Muted,lines=7)
                    V();Rule()
                    Item(R.drawable.ic_externallink,"OpenStreetMap contributors","Open Database License · Geofabrik Ontario",Lime){ctx.openLink("https://www.openstreetmap.org/copyright")}
                    Item(R.drawable.ic_externallink,"MapLibre Native","Map display · BSD",Lime){ctx.openLink("https://maplibre.org/")}
                    Item(R.drawable.ic_externallink,"GraphHopper","Car routing · Apache 2.0",Lime){ctx.openLink("https://github.com/graphhopper/graphhopper")}
                    Item(R.drawable.ic_externallink,"Royal City Recon","WDGWars territory updates",Lime){ctx.openLink("https://wcr.canadaverse.org/")}
                    Txt("Space Grotesk, Anton & Noto Sans · OFL. Icons by Lucide · ISC.",13,Muted,lines=4)
                }
                else->Unit
            }
        }
    }
}
@Composable private fun Layers(s:DriveState) {
    val ctx=LocalContext.current
    @Composable fun toggle(title:String,icon:Int,on:Boolean,tint:androidx.compose.ui.graphics.Color,update:(DriveState)->DriveState){
        Row(Modifier.fillMaxWidth().clickable{Session.change(update);Session.changedPrefs(ctx)}.heightIn(min=56.dp),
            verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)){
            I(icon,null,tint)
            Txt(title,16,White,true,Modifier.weight(1f),lines=2)
            Switch(checked=on,onCheckedChange={Session.change(update);Session.changedPrefs(ctx)})
        }
    }
    Column(Modifier.verticalScroll(rememberScrollState())) {
        toggle("Team colours",R.drawable.ic_crown,s.showOwners,Lime){it.copy(showOwners=!it.showOwners)}
        toggle("24-hour changes",R.drawable.ic_history,s.showChanges,Cyan){it.copy(showChanges=!it.showChanges)}
        toggle("Hot zones",R.drawable.ic_flame,s.showHeat,Hot){it.copy(showHeat=!it.showHeat)}
        V();Rule();V()
        IconText(R.drawable.ic_flame,"Estimated",Hot,15)
        V(4)
        Txt("Apartment blocks, shops and plazas near public roads.",14,Muted,lines=3)
        V()
        IconText(R.drawable.ic_flame,"Measured",Measured,15);V(4)
        Txt("Areas where your drives or the team found more fixed Wi-Fi per observation window.",14,Muted,lines=4)
        V();Rule();V()
        Txt("Fixed Wi-Fi counts toward territory. Bluetooth counts toward totals, not square ownership.",14,Muted,lines=4)
        V()
        Txt("Hiding a layer does not change your route.",13,Muted,lines=3)
        V()
        Action("Back to map",R.drawable.ic_map,Modifier.fillMaxWidth(),true){Session.sheet(Sheet.NONE)}
    }
}
@Composable private fun Search(s:DriveState,locate:(Boolean)->Unit){
    var query by remember{mutableStateOf("")}
    val places=remember(s.region,query){s.region?.places.orEmpty().filter { it.name.contains(query.trim(),true) }
        .sortedWith(compareBy<Place>{if(it.name.startsWith(query,true))0 else 1}.thenBy{when(it.kind){"city"->0;"town"->1;else->2}}.thenBy{it.name})}
    OutlinedTextField(query,{query=it.take(64)},modifier=Modifier.fillMaxWidth(),shape=Curve,singleLine=true,
        leadingIcon={I(R.drawable.ic_search,null,Muted)},placeholder={Txt("Town or neighbourhood",15,Muted)})
    LazyColumn(Modifier.fillMaxWidth()){
        if(query.isBlank()) {
            if(s.searchFor==Pick.START)item{Item(R.drawable.ic_locatefixed,"My location","Use precise GPS",Cyan){Session.sheet(Sheet.NONE);locate(false)}}
            if(s.searchFor!=null)item{Item(R.drawable.ic_mappin,"Choose on map","",Lime){Session.change{it.copy(pick=s.searchFor,sheet=Sheet.NONE)}}}
        }
        if(places.isEmpty())item{V();Txt("No match in the road pack.",15,Muted)}
        items(places){ p->Item(R.drawable.ic_map,p.name,p.kind.replaceFirstChar{it.uppercase()},Muted){Session.choose(p)} }
    }
}
@Composable private fun Budget(s:DriveState) {
    val ctx=LocalContext.current
    Eyebrow("Extra time for more streets");V(6)
    val budgets=listOf(10,20,40)
    Segments(budgets.map{"+$it min" to 0},budgets.indexOf(s.extra)) { n->
        Session.change{it.copy(extra=budgets[n])};Session.changedPrefs(ctx)
    }
    V()
}
@Composable private fun ColumnScope.Squares(s:DriveState,wide:Boolean) {
    if(!wide) Budget(s)
    var filter by remember { mutableIntStateOf(if(s.targets.isEmpty())s.focus.ordinal+1 else 0) }
    val focus=Game.Focus.values()[(filter-1).coerceAtLeast(0)]
    val origin=s.targets.lastOrNull()?.let{Geo.center(it)}?:s.searchCenter.at
    val near=remember(origin,s.board,s.region,s.targets,filter,s.density){
        val cells=s.region?.roads?.cells().orEmpty()
        if(filter==1) s.density.suggest(origin,cells,s.targets)
        else if(filter==0) emptyList() else s.board?.nearby(origin,cells,s.targets,focus).orEmpty()
    }
    val scroll=rememberLazyListState()
    Segments(listOf("Picked ${s.targets.size}" to 0,"Nearby" to 0,"Take" to 0,"Hold" to 0),filter){filter=it}
    LaunchedEffect(filter){scroll.scrollToItem(0)}
    V(6)
    if(filter==0) {
        Txt(if(s.targets.isEmpty())"No squares selected" else "Selected squares",13,Muted)
    } else {
        val nearby=if(s.targets.isEmpty())s.searchCenter.name else "last selection"
        val hint=when(focus){
            Game.Focus.TAKE->"Rivals near $nearby · recent losses first in each 5 km band"
            Game.Focus.HOLD->"RCR near $nearby · recent gains first in each 5 km band"
            else->"Near $nearby · hot zones first in each 5 km band"
        }
        Txt(hint,12,Muted,lines=3)
    }
    LazyColumn(Modifier.weight(1f),state=scroll){
        if(wide)item{V(6);Budget(s)}
        if(filter==1 && s.targets.isEmpty())item{Item(R.drawable.ic_star,"Cambridge 8","Example round trip",Hot){Session.preset()}}
        if(filter==0) {
            items(s.targets,key={ "chosen-$it" }){ k->SquareRow(s,k,true) }
        } else {
            if(near.isEmpty())item{V(14);Txt(if(s.board==null && filter!=1)"Waiting for team data" else "No matches within 30 km.",14,Muted)}
            items(near,key={ "near-$it" }){k->SquareRow(s,k,false,origin.distance(Geo.center(k)))}
        }
    }
    V(6)
    Action("Back to map",R.drawable.ic_map,Modifier.fillMaxWidth(),true){Session.sheet(Sheet.NONE);Session.framePlan()}
}
@Composable private fun SquareRow(s:DriveState,k:Int,chosen:Boolean,distance:Double?=null) {
    val name=s.region?.town(Geo.center(k))?:"Ontario"
    val club=if(s.board==null)"No team data" else s.board.owners[k]?.name?:"Unlisted"
    val b=s.board
    val event=when {
        b==null -> ""
        k in b.losses -> " · Lost in 24 h"
        k in b.gains -> " · Gained in 24 h"
        else -> b.history[k]?.lastChange?.let{" · Changed "+age(it)}?:""
    }
    val label=if(distance==null) name else "$name · ${km(distance)}"
    val z=s.density.zones(k).filter{it.hot()}
    val data=if(z.isEmpty())"" else "\n"+z.size+" hot · "+z.first().label()
    Item(if(chosen)R.drawable.ic_minus else R.drawable.ic_plus,label,"$club$event$data",squareColor(s,k),Geo.code(k)){Session.toggle(k)}
}
@Composable private fun Directions(s:DriveState) {
    val p=s.preview?:return
    val fast=s.choices?.direct?:return
    var tab by remember{mutableIntStateOf(0)}
    Segments(listOf("Squares" to R.drawable.ic_target,"Turns" to R.drawable.ic_listordered),tab) {tab=it}
    V(12)
    if(tab==1) {
        LazyColumn {
            itemsIndexed(p.trip.turns){index,t->
                Item(arrow(t.sign),t.words,if(index==0)"Start" else km(t.at)+" from start",Cyan)
                Rule()
            }
        }
        return
    }
    val stats=remember(s.density,p){s.density.stats(p)}
    val maxM=maxOf(p.coverage.values.maxOrNull()?:1.0,fast.coverage.values.maxOrNull()?:1.0)
    val b=s.board
    LazyColumn {
        item{
            Row{
                Stat(km(stats.values.sumOf{it.metres()}),"Hot streets",Hot)
                Stat(stats.values.sumOf{it.zones()}.toString(),"Zones",White)
                Stat(stats.values.sumOf{it.measured()}.toString(),"Measured",Measured)
            }
            V(12)
            Eyebrow("Distinct roads in route order")
            V(4)
            val priority=if (b==null) "Offline estimate based on road coverage." else "Priority: recent losses and ownership changes."
            Txt("$priority Cyan shows extra road distance over Quick.",13,Muted,lines=5)
            V(12)
            Rule()
        }
        itemsIndexed(p.order){index,key->
            val name=s.region?.town(Geo.center(key))?:"Ontario"
            val owner=if(b==null)"No team data" else b.owners[key]?.name?:"Unlisted"
            val event=b?.history?.get(key)
            val note=when {
                b==null -> null
                key in b.losses -> "RCR loss in 24 h"
                key in b.gains -> "RCR gain in 24 h"
                event!=null -> "Changed ${age(event.lastChange)}"
                else -> null
            }
            val amount=p.coverage[key]?:0.0
            val base=fast.coverage[key]?:0.0
            val delta=amount-base
            val color=squareColor(s,key)
            V(13)
            Row(verticalAlignment=Alignment.CenterVertically){
                Txt("${index+1}.  $name",16,White,true,Modifier.weight(1f),lines=2)
                Spacer(Modifier.width(6.dp));Txt(km(amount),16,White,true)
            }
            V(4)
            Row(verticalAlignment=Alignment.CenterVertically) {
                Txt(owner+"  ·  "+Geo.code(key),13,color,true,Modifier.weight(1f),lines=2)
                if(kotlin.math.abs(delta)>=30)
                    Txt((if(delta>0)"+" else "-")+km(kotlin.math.abs(delta)),13,if(delta>0)Cyan else Warning,true)
            }
            if(note!=null) Txt(note,12,Muted,lines=2)
            stats[key]?.let{a->if(a.zones()>0){
                V(5)
                IconText(R.drawable.ic_flame,km(a.metres())+" hot · "+a.zones()+" zones · "+a.measured()+" measured",
                    if(a.measured()>0)Measured else Hot,12)
            }}
            V(8)
            Box(Modifier.fillMaxWidth().height(5.dp).clip(Curve).background(Tile)){
                Box(Modifier.fillMaxWidth((amount/maxM).toFloat()).fillMaxHeight().background(Cyan))
                Box(Modifier.fillMaxWidth((minOf(base,amount)/maxM).toFloat()).fillMaxHeight().background(Muted))
            }
            V(14)
            Rule()
        }
    }
}
