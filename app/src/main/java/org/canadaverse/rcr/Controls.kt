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

@Composable fun PlannerControls(s:DriveState,compact:Boolean) {
    val keys=s.targets
    val first=keys.isEmpty()
    val ctx=LocalContext.current
    Column(Modifier.fillMaxWidth().padding(horizontal=16.dp,vertical=if(compact)8.dp else 13.dp)){
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
            Column(Modifier.weight(1f).clickable{Session.sheet(Sheet.SQUARES)}){
                Row(verticalAlignment=Alignment.CenterVertically) {
                    Txt(if(first)"Drive planner" else "${keys.size} square"+if(keys.size==1)"" else "s",20,White,true)
                    Spacer(Modifier.width(6.dp));I(R.drawable.ic_chevronup,null,Muted,16)
                }
                if(!first && s.board==null){
                    Txt("No team data",12,Muted)
                } else if(!first){
                    val held=keys.count{s.board?.ours(it)==true}
                    val other=keys.count{s.board?.owners?.containsKey(it)==true}-held
                    val single=keys.singleOrNull()?.let{s.board?.owners?.get(it)?.name}
                    Txt(single?:listOfNotNull(if(other>0)"$other rival" else null,if(held>0)"$held RCR" else null,
                        if(keys.size-held-other>0)"${keys.size-held-other} unlisted" else null).joinToString("  ·  "),12,Muted,lines=2)
                }
            }
            if(s.undo.isNotEmpty())Tool(R.drawable.ic_undo2,"Undo",Muted){Session.change{it.copy(targets=it.undo,undo=emptyList())}}
            if(!first)Tool(R.drawable.ic_trash2,"Clear squares",Muted){Session.change{it.copy(undo=it.targets,targets=emptyList())}}
            else Tool(R.drawable.ic_list,"Select squares",Muted){Session.sheet(Sheet.SQUARES)}
        }
        V(if(compact)5 else 11)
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
        if(first)Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(10.dp)){
            Action("Cambridge 8",R.drawable.ic_star,Modifier.weight(1.15f),primary=true){Session.preset()}
            Action("Squares",R.drawable.ic_plus,Modifier.weight(.85f)){Session.sheet(Sheet.SQUARES)}
        }else Action("Compare routes",R.drawable.ic_route,Modifier.fillMaxWidth(),true){Session.changedPrefs(ctx);Session.calculate()}
    }
}
@Composable fun Preview(s:DriveState,locating:Boolean,locate:(Boolean)->Unit) {
    val plan=s.preview?:return
    val options=s.choices?:return
    Column(Modifier.fillMaxWidth().padding(horizontal=16.dp,vertical=10.dp)){
        Row(verticalAlignment=Alignment.CenterVertically) {
            Tool(R.drawable.ic_arrowleft,"Edit route"){Session.edit()}
            Txt(if(s.round){if(s.isGps)"Return to start" else "Round trip"} else "One way",18,White,true,Modifier.weight(1f),align=TextAlign.Center)
            Tool(R.drawable.ic_listordered,"Square coverage and turns"){Session.sheet(Sheet.DIRECTIONS)}
        }
        if(options.more!=null){
            Segments(listOf("Quick" to R.drawable.ic_clock,"More streets" to R.drawable.ic_route),if(s.expanded)1 else 0){
                Session.change{st->st.copy(expanded=it==1)};Session.fitTrip()
            }
            V(8)
        }
        Row(Modifier.fillMaxWidth()) {
            Stat(duration(plan.trip.seconds),"Estimate")
            Stat(km(plan.trip.meters),"Distance")
            Stat(km(plan.unique()),"Unique in grid",Lime)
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
            Txt(if(s.device==Device.NONE)"Off" else "External",12,Muted);I(R.drawable.ic_chevronright,null,Muted,16)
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
                Txt(km(f?.remaining?:s.trip!!.trip.meters)+" left",19,White,true,lines=2)
                if(f!=null && !s.simulation)Txt(duration(f.secondsLeft)+" remaining",13,Cyan,true,lines=2)
                Txt("${f?.visited?.size?:s.completed} of ${s.totalAtLaunch} visited",13,Muted)
            }
            if(!s.voice && !s.mute)Txt("No offline voice",12,Warning,modifier=Modifier.widthIn(max=82.dp),lines=2)
            Tool(if(s.mute)R.drawable.ic_volumex else R.drawable.ic_volume2,"Voice guidance",if(s.mute)Muted else Lime){
                Session.change{it.copy(mute=!it.mute)};Session.changedPrefs(ctx)
            }
            Tool(R.drawable.ic_square,"End drive",Danger,Tile){Session.sheet(Sheet.CONFIRM_END)}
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
        Txt("${s.completed} / ${s.totalAtLaunch}",55,Lime,display=true)
        Txt("Squares visited",20,White,true);V(6)
        Txt(km(s.uniqueMetres)+" distinct in grid",16,Cyan,true,lines=2)
        V(20)
        Rule();V(14)
        Row(Modifier.fillMaxWidth()){
            Stat(km(s.travelled),"Along route")
            Stat(duration((s.elapsed/1000).toInt()),"Elapsed")
            Stat(s.reroutes.toString(),"Reroutes")
        }
        V(14);Rule();V(18)
        Txt(if(s.simulation)"No game data was submitted." else "Road visits are not confirmed captures. Check your collector for uploads.",15,Muted,lines=3,align=TextAlign.Center)
        V(24)
        if(s.simulation){
            Action("Back to route",R.drawable.ic_route,Modifier.fillMaxWidth(),true){Session.exitRehearsal()}
            V(10)
        }
        Action("New drive",R.drawable.ic_map,Modifier.fillMaxWidth(),!s.simulation){Session.clearPrivateTrip()}
    }
}
