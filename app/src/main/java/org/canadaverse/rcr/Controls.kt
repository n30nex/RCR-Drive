package org.canadaverse.rcr

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.graphhopper.util.Instruction
import androidx.lifecycle.compose.collectAsStateWithLifecycle

@Composable private fun NearbyPanel(s:DriveState,compact:Boolean) {
    val b=s.board
    val here=s.searchCenter.at
    val usingFix=s.browse==null && s.isGps
    val cells=remember(here,s.region) {
        s.region?.roads?.cells().orEmpty().filter{here.distance(Geo.center(it))<=10000}
    }
    val owned=remember(b,cells){cells.count{b?.ours(it)==true}}
    val rival=remember(b,cells){cells.count{b?.owners?.containsKey(it)==true}-owned}
    val heat=remember(s.density,cells,s.focus,b){cells.sumOf{k->
        if(s.focus==Game.Focus.NEARBY || b==null ||
            (s.focus==Game.Focus.HOLD && b.ours(k)) ||
            (s.focus==Game.Focus.TAKE && !b.ours(k) && k in b.owners))s.density.hot(k) else 0
    }}
    val zone=if(usingFix)s.region?.town(here)?:s.start.name else s.searchCenter.name
    Row(Modifier.fillMaxWidth().heightIn(min=42.dp),verticalAlignment=Alignment.CenterVertically) {
        Row(Modifier.weight(1f).clickable{Session.search(Pick.START)}.heightIn(min=42.dp),
            verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(7.dp)){
            I(if(usingFix)R.drawable.ic_locatefixed else R.drawable.ic_mappin,null,Cyan,17)
            Txt(zone,18,White,true,Modifier.weight(1f,fill=false))
            I(R.drawable.ic_chevrondown,null,Muted,16)
        }
        Txt("10 km  ·  "+when { usingFix->"GPS";s.browse!=null->"Map";else->"Preview" },12,Muted,true)
        if(s.undo.isNotEmpty())Tool(R.drawable.ic_undo2,"Restore squares",Cyan){Session.change{it.copy(targets=it.undo,undo=emptyList())}}
    }
    V(if(compact)2 else 6)
    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(6.dp)) {
        val entries=listOf(Triple(R.drawable.ic_flame,Hot,"Hot zones"),Triple(R.drawable.ic_target,Purple,"Take"),Triple(R.drawable.ic_shield,Lime,"Hold"))
        val amounts=listOf(heat.toString(),if(b==null)"-" else rival.toString(),if(b==null)"-" else owned.toString())
        for((n,t) in entries.withIndex()){
            val active=s.focus.ordinal==n
            Row(Modifier.weight(1f).clip(Curve).background(if(active)t.second.copy(alpha=.12f) else Tile)
                .border(1.dp,if(active)t.second.copy(.69f) else Edge,Curve)
                .clickable{Session.change{it.copy(focus=Game.Focus.entries[n],showHeat=if(n==0)true else it.showHeat,
                    showOwners=if(n>0)true else it.showOwners)}}.padding(horizontal=7.dp,vertical=7.dp),
                horizontalArrangement=Arrangement.spacedBy(6.dp),verticalAlignment=Alignment.CenterVertically){
                I(t.first,null,t.second,17)
                Column(Modifier.weight(1f)) {
                    Txt(amounts[n],17,White,true)
                    Txt(t.third,11,if(active)t.second else Muted,true,lines=2)
                }
            }
        }
    }
    V(if(compact)8 else 12)
    Action(when(s.focus){
        Game.Focus.TAKE->"Choose rival squares"
        Game.Focus.HOLD->"Reinforce RCR"
        else->"Choose squares"
    },R.drawable.ic_target,Modifier.fillMaxWidth(),true){Session.sheet(Sheet.SQUARES)}
}
@Composable fun PlannerControls(s:DriveState,compact:Boolean) {
    val keys=s.targets
    val first=keys.isEmpty()
    val ctx=LocalContext.current
    Column(Modifier.fillMaxWidth().padding(horizontal=16.dp,vertical=if(compact)8.dp else 13.dp)){
        if(first) {
            NearbyPanel(s,compact)
            return@Column
        }
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
            Column(Modifier.weight(1f).clickable{Session.sheet(Sheet.SQUARES)}){
                Row(verticalAlignment=Alignment.CenterVertically) {
                    Txt("${keys.size} square"+if(keys.size==1)"" else "s",20,White,true)
                    Spacer(Modifier.width(6.dp));I(R.drawable.ic_chevronup,null,Muted,16)
                }
                if(s.board==null){
                    Txt("No team data",12,Muted)
                } else{
                    val held=keys.count{s.board?.ours(it)==true}
                    val other=keys.count{s.board?.owners?.containsKey(it)==true}-held
                    val single=keys.singleOrNull()?.let{s.board?.owners?.get(it)?.name}
                    Txt(single?:listOfNotNull(if(other>0)"$other rival" else null,if(held>0)"$held RCR" else null,
                        if(keys.size-held-other>0)"${keys.size-held-other} unlisted" else null).joinToString("  ·  "),12,Muted,lines=2)
                }
            }
            if(s.undo.isNotEmpty())Tool(R.drawable.ic_undo2,"Undo",Muted){Session.change{it.copy(targets=it.undo,undo=emptyList())}}
            Tool(R.drawable.ic_trash2,"Clear squares",Muted){Session.change{it.copy(undo=it.targets,targets=emptyList())}}

        }
        val hot=keys.sumOf{s.density.hot(it)}
        Row(Modifier.fillMaxWidth().clickable{Session.sheet(Sheet.SQUARES)}.heightIn(min=30.dp),verticalAlignment=Alignment.CenterVertically){
            val top=s.density.zones(keys.last()).firstOrNull{it.hot()}
            IconText(R.drawable.ic_flame,hot.toString()+" hot zones",if(top?.measured()==true)Measured else Hot)
            Spacer(Modifier.width(8.dp))
            if(top!=null)Txt(top.label(),12,Muted,modifier=Modifier.weight(1f))
        }
        V(if(compact)3 else 7)
        Segments(listOf("Round trip" to R.drawable.ic_repeat2,"One way" to R.drawable.ic_arrowright),if(s.round)0 else 1){
            if(it==0)Session.change {st->st.copy(end=null)} else Session.search(Pick.END)
        }
        V(5)
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)) {
            Row(Modifier.weight(1f).clickable{Session.search(Pick.START)}.heightIn(min=48.dp),verticalAlignment=Alignment.CenterVertically) {
                I(R.drawable.ic_circledot,null,Cyan,16);Spacer(Modifier.width(7.dp))
                Column(Modifier.weight(1f)){Txt(if(s.round)"Start & finish" else "Start",11,Muted);Txt(if(s.isGps)s.start.name else s.start.name+" · preview",14,White,true,lines=2)}
                I(R.drawable.ic_chevrondown,null,Muted,15)
            }
            if(s.end!=null){
                Row(Modifier.weight(1f).clickable{Session.search(Pick.END)}.heightIn(min=48.dp),verticalAlignment=Alignment.CenterVertically){
                    I(R.drawable.ic_flag,null,Purple,16);Spacer(Modifier.width(6.dp))
                    Column(Modifier.weight(1f)){Txt("Finish",11,Muted);Txt(s.end.name,14,White,true)}
                    I(R.drawable.ic_chevrondown,null,Muted,15)
                }
            }else{
                Row(Modifier.clip(Curve).background(Tile).clickable{Session.sheet(Sheet.SQUARES)}.padding(10.dp),
                    verticalAlignment=Alignment.CenterVertically){IconText(R.drawable.ic_timer,"+${s.extra} min",White)}
            }
        }
        V(6)
        Action("Compare routes",R.drawable.ic_route,Modifier.fillMaxWidth(),true){Session.changedPrefs(ctx);Session.calculate()}
    }
}
@Composable fun Preview(s:DriveState,locating:Boolean,locate:(Boolean)->Unit) {
    val plan=s.preview?:return
    val options=s.choices?:return
    val stats=remember(s.density,plan){s.density.stats(plan)}
    Column(Modifier.fillMaxWidth().padding(horizontal=16.dp,vertical=10.dp)){
        Row(verticalAlignment=Alignment.CenterVertically) {
            Tool(R.drawable.ic_arrowleft,"Edit route"){Session.edit()}
            Txt(if(s.round){if(s.isGps)"Return to start" else "Round trip"} else "One way",18,White,true,Modifier.weight(1f),align=TextAlign.Center)
            Tool(R.drawable.ic_listordered,"Square coverage and turns"){Session.sheet(Sheet.DIRECTIONS)}
        }
        if(options.more!=null){
            Segments(listOf("Quick" to R.drawable.ic_clock,"Coverage" to R.drawable.ic_flame),if(s.expanded)1 else 0){
                Session.change{st->st.copy(expanded=it==1)};Session.fitTrip()
            }
            V(8)
        }
        Row(Modifier.fillMaxWidth()) {
            Stat(duration(plan.trip.seconds),"Estimate")
            Stat(km(plan.trip.meters),"Distance")
            Stat(km(plan.unique()),"Distinct",Lime)
            Stat(stats.values.sumOf{it.zones()}.toString(),"Hot zones",Hot)
        }
        V(5)
        val alt=options.more
        val gain=if(alt!=null)"+${km(alt.unique()-options.direct.unique())} of new streets · ${if(alt.trip.seconds>options.direct.trip.seconds)"+"+duration(alt.trip.seconds-options.direct.trip.seconds) else "no extra time"}" else if(s.quickOnly)"Quick route · ${s.targets.size} selected" else "No longer crossing within +${s.extra} min"
        Row(Modifier.fillMaxWidth().heightIn(min=36.dp).clickable { Session.sheet(Sheet.DIRECTIONS) },verticalAlignment=Alignment.CenterVertically) {
            Txt(if(s.expanded||alt==null)gain else "${s.targets.size} squares · ${s.start.name} to ${s.end?.name?:s.start.name}",13,
                if(s.expanded)Cyan else Muted,modifier=Modifier.weight(1f),lines=2)
            Spacer(Modifier.width(4.dp));Txt("Details",13,White,true);I(R.drawable.ic_chevronright,null,Muted,16)
        }
        Row(Modifier.fillMaxWidth().clickable{ Session.sheet(Sheet.GEAR) }.heightIn(min=38.dp),verticalAlignment=Alignment.CenterVertically){
            I(R.drawable.ic_radio,null,Muted,16);Spacer(Modifier.width(7.dp))
            Txt(s.device.title,13,Muted,true,Modifier.weight(1f))
            Txt(when(s.device){Device.PHONE->"Record"; Device.NONE->"Off"; else->"External"},12,if(s.device==Device.PHONE)Cyan else Muted);I(R.drawable.ic_chevronright,null,Muted,16)
        }
        Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
            Action("Rehearse",R.drawable.ic_play,Modifier.weight(1f),enabled=!locating){Session.drive(true)}
            Action(if(locating)"Locating…" else if(s.isGps)"Start drive" else "Use GPS",R.drawable.ic_navigation,Modifier.weight(1.1f),true,!locating){
                locate(s.isGps)
            }
        }
    }
}
fun arrow(sign:Int)=when(sign){
    Instruction.TURN_RIGHT,Instruction.TURN_SHARP_RIGHT->R.drawable.ic_cornerupright
    Instruction.TURN_LEFT,Instruction.TURN_SHARP_LEFT->R.drawable.ic_cornerupleft
    Instruction.TURN_SLIGHT_LEFT,Instruction.KEEP_LEFT->R.drawable.ic_arrowupleft
    Instruction.TURN_SLIGHT_RIGHT,Instruction.KEEP_RIGHT->R.drawable.ic_arrowupright
    Instruction.USE_ROUNDABOUT,Instruction.U_TURN_LEFT,Instruction.U_TURN_RIGHT,Instruction.U_TURN_UNKNOWN->R.drawable.ic_rotateccw
    Instruction.FINISH->R.drawable.ic_flag
    else->R.drawable.ic_arrowup
}
@Composable fun NextTurn(s:DriveState,modifier:Modifier) {
    val f=s.frame
    Row(modifier.fillMaxWidth().padding(10.dp).clip(Curve).background(Ink.copy(.96f)).border(1.dp,Edge,Curve)
        .padding(13.dp),verticalAlignment=Alignment.CenterVertically) {
        I(if(f==null||s.guidanceStatus!=null)R.drawable.ic_navigation else arrow(f.turn.sign),null,Lime,32)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            val state=s.guidanceStatus
            if(state!=null)Txt(state,18,Warning,true,lines=2)
            else if(s.free)Txt("Phone recording",18,Cyan,true)
            else if(f!=null) {
                Txt((if(s.simulation)"REHEARSAL  ·  " else "")+km(f.toTurn),15,Lime,true)
                Txt(f.turn.words,18,White,true,lines=3)
                if(f.nextTarget!=0) {
                    val number=s.trip?.order?.indexOf(f.nextTarget)?:-1
                    val where=remember(s.region,f.nextTarget){s.region?.town(Geo.center(f.nextTarget))}
                    if(number>=0 && where!=null)Txt("Next: ${number+1} · $where",13,Muted,true)
                }else if(f.visited.size==s.totalAtLaunch) Txt(if(s.round)"Returning to start" else "To destination",13,Cyan,true)
            }
        }
    }
}
@Composable fun FollowingTurn(s:DriveState) {
    val now=s.frame?.turn?:return
    val next=s.trip?.trip?.turns?.firstOrNull { it.at>now.at+5 }?:return
    Rule()
    Row(Modifier.fillMaxWidth().padding(16.dp),verticalAlignment=Alignment.CenterVertically) {
        I(arrow(next.sign),null,Cyan,23)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)){
            Txt("Then in "+km(next.at-now.at),13,Cyan,true)
            Txt(next.words,15,Muted,true,lines=3)
        }
    }
}
@Composable fun Driving(s:DriveState) {
    val f=s.frame
    val ctx=LocalContext.current
    Column(Modifier.fillMaxWidth().padding(horizontal=16.dp,vertical=12.dp)){
        Row(verticalAlignment=Alignment.CenterVertically){
            Column(Modifier.weight(1f)){
                Txt(if(s.free)km(s.travelled)+" driven" else km(f?.remaining?:s.trip?.trip?.meters?:0.0)+" left",19,White,true,lines=2)
                if(f!=null && !s.simulation)Txt(duration(f.secondsLeft)+" remaining",13,Cyan,true,lines=2)
                if(s.device==Device.PHONE && !s.simulation)Txt(s.recorded.toString()+" Wi-Fi rows",13,Cyan,true)
                if(!s.free)Txt("${f?.visited?.size?:s.completed} of ${s.totalAtLaunch} visited",13,Muted)
            }
            if(!s.free && !s.voice && !s.mute)Txt("No offline voice",12,Warning,modifier=Modifier.widthIn(max=82.dp),lines=2)
            if(!s.free)Tool(if(s.mute)R.drawable.ic_volumex else R.drawable.ic_volume2,"Voice guidance",if(s.mute)Muted else Lime){
                Session.change{it.copy(mute=!it.mute)};Session.changedPrefs(ctx)
            }
            Tool(R.drawable.ic_square,"End drive",Danger,Tile){Session.sheet(Sheet.CONFIRM_END)}
        }
        if(s.usingMesh || s.usingAircraft) {
            val mesh by MeshReceiver.count.collectAsStateWithLifecycle()
            val air by AircraftReceiver.count.collectAsStateWithLifecycle()
            V(5)
            Row(horizontalArrangement=Arrangement.spacedBy(16.dp)){
                if(s.usingMesh)IconText(R.drawable.ic_bluetooth,mesh.toString()+" nodes",Purple)
                if(s.usingAircraft)IconText(R.drawable.ic_radiotower,air.toString()+" aircraft",Cyan)
            }
        }
        if(s.simulation) {
            V()
            Row(horizontalArrangement=Arrangement.spacedBy(10.dp)){
                Action(if(s.paused)"Resume" else "Pause",if(s.paused)R.drawable.ic_play else R.drawable.ic_pause,Modifier.weight(1f),true){
                    Session.change{it.copy(paused=!it.paused)}
                }
                Action("Next turn",R.drawable.ic_skipforward,Modifier.weight(1f)){Session.advance((f?.toTurn?:0.0)+12.0)}
            }
        }
    }
}
@Composable fun TripEnd(s:DriveState) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
        horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.Center) {
        Crest(84);V(20)
        Eyebrow(if(s.simulation)"Rehearsal" else "Drive summary")
        if(s.free) {
            Txt(s.recorded.toString(),48,Cyan,display=true)
            Txt("Wi-Fi rows",18,White,true)
        } else {
        Txt("${s.completed} / ${s.totalAtLaunch}",55,Lime,display=true)
        Txt("Squares visited",20,White,true);V(6)
        Txt(km(s.uniqueMetres)+" distinct in grid",16,Cyan,true,lines=2)
        }
        V(20)
        Rule();V(14)
        Row(Modifier.fillMaxWidth()){
            Stat(km(s.travelled),"Distance")
            Stat(duration((s.elapsed/1000).toInt()),"Elapsed")
            if(s.free)Stat("Wi-Fi","Source") else Stat(s.reroutes.toString(),"Reroutes")
        }
        if(s.usingMesh||s.usingAircraft) {
            V(12)
            Row(Modifier.fillMaxWidth()){
                if(s.usingMesh)Stat(s.meshNodes.toString(),"Mesh session",Purple)
                if(s.usingAircraft)Stat(s.aircraft.toString(),"ADS-B session",Cyan)
            }
            V();Action("Receivers",R.drawable.ic_radio,Modifier.fillMaxWidth()){Session.clearPrivateTrip();Session.page(Page.GEAR)}
        }
        V(14);Rule();V(18)
        Txt(when{
            s.simulation->"No game data was submitted."
            s.device==Device.PHONE && s.recorded==0->"No Wi-Fi file. Check Drives for any radio receipts."
            s.device==Device.PHONE->"Open Drives to check both upload receipts."
            s.device==Device.NONE->"No Wi-Fi CSV recorded."
            else->"Import your collector files in Drives. Visits do not confirm captures."
        },15,Muted,lines=4,align=TextAlign.Center)
        if(!s.simulation){
            V(18)
            Action("View drives",R.drawable.ic_list,Modifier.fillMaxWidth(),true){Session.clearPrivateTrip();Session.page(Page.DRIVES)}
        }
        V(24)
        if(s.simulation){
            Action("Back to route",R.drawable.ic_route,Modifier.fillMaxWidth(),true){Session.exitRehearsal()}
            V(10)
        }
        Action("New drive",R.drawable.ic_map,Modifier.fillMaxWidth(),false){Session.clearPrivateTrip()}
    }
}
