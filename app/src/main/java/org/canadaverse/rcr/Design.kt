package org.canadaverse.rcr

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.style.*
import androidx.compose.ui.unit.*
import java.util.Locale
import kotlin.math.roundToInt

val Ink=Color(0xFF0D1117)
val Panel=Color(0xFF13191F)
val Tile=Color(0xFF202831)
val Edge=Color(0xFF303C46)
val White=Color(0xFFF7F8FC)
val Muted=Color(0xFFABB9C6)
val Lime=Color(0xFFCAFA25)
val Purple=Color(0xFFC18AFF)
val Cyan=Color(0xFF00E5FF)
val Warning=Color(0xFFFFC361)
val Hot=Color(0xFFFFBB4B)
val Measured=Color(0xFFF0ABFC)
val Danger=Color(0xFFFF8A80)
val Display=FontFamily(Font(R.font.anton))
val Face=FontFamily(Font(R.font.space))
val Curve=RoundedCornerShape(8.dp)
fun km(m:Double)=if(m<950) "${m.roundToInt()} m" else String.format(Locale.CANADA,"%.1f km",m/1000)
fun duration(seconds:Int):String {
    if(seconds<60) return "${seconds.coerceAtLeast(0)} sec"
    val min=(seconds/60.0).roundToInt()
    return if(min<60)"$min min" else if(min%60==0)"${min/60} h" else "${min/60} h ${min%60} min"
}
fun age(at:Long):String {
    val seconds=(System.currentTimeMillis()/1000-at).coerceAtLeast(0)
    return when {
        seconds<60 ->"Just now"
        seconds<3600->"${seconds/60} min ago"
        seconds<86400->"${seconds/3600} h ago"
        else->"${seconds/86400} d ago"
    }
}
fun squareColor(s:DriveState,key:Int)=when(s.board?.owners?.get(key)?.name){
    Game.RCR->Lime
    null->Muted
    else->Purple
}
@Composable fun Txt(value:String,size:Int=15,color:Color=White, bold:Boolean=false, modifier:Modifier=Modifier,
                     lines:Int=1, display:Boolean=false, align:TextAlign?=null) {
    Text(value,modifier=modifier,fontFamily=if(display)Display else Face, fontWeight=if(bold)FontWeight.Bold else FontWeight.Normal,
        color=color,fontSize=size.sp,lineHeight=(size*1.28).sp,maxLines=lines,overflow=TextOverflow.Ellipsis,
        letterSpacing=0.sp,textAlign=align)
}
@Composable fun I(id:Int,desc:String?=null,color:Color=White,size:Int=20) {
    Icon(painterResource(id),contentDescription=desc,tint=color,modifier=Modifier.size(size.dp))
}
@Composable fun Tool(id:Int,desc:String, tint:Color=White,bg:Color=Color.Transparent, size:Int=44,onTap:()->Unit) {
    Box(Modifier.size(size.dp).clip(Curve).background(bg).clickable(role=Role.Button,onClick=onTap),contentAlignment=Alignment.Center){ I(id,desc,tint) }
}
@Composable fun Action(label:String,id:Int,modifier:Modifier=Modifier,primary:Boolean=false, enabled:Boolean=true,onTap:()->Unit) {
    val fg=when{!enabled->Muted;primary->Ink;else->White}
    Row(modifier.heightIn(min=50.dp).clip(Curve).background(if(!enabled)Tile else if(primary)Lime else Tile)
        .clickable(role=Role.Button,enabled=enabled,onClick=onTap).padding(horizontal=10.dp,vertical=10.dp),
        verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.Center) {
        I(id,null,fg,19);Spacer(Modifier.width(8.dp))
        Txt(label,15,fg,true,lines=2,align=TextAlign.Center)
    }
}
@Composable fun Segments(choices:List<Pair<String,Int>>,current:Int,onPick:(Int)->Unit) {
    Row(Modifier.fillMaxWidth().clip(Curve).background(Ink).border(1.dp,Edge,Curve).padding(3.dp)){
        choices.forEachIndexed{ idx, (name,id)->
            val selected=idx==current
            Row(Modifier.weight(1f).heightIn(min=42.dp).clip(RoundedCornerShape(6.dp))
                .background(if(selected)Tile else Color.Transparent).clickable(role=Role.Tab){onPick(idx)}
                .padding(horizontal=3.dp,vertical=4.dp),horizontalArrangement=Arrangement.Center,
                verticalAlignment=Alignment.CenterVertically) {
                if(id!=0) {I(id,null,if(selected)Lime else Muted,16);Spacer(Modifier.width(6.dp))}
                Txt(name,14,if(selected)White else Muted,selected,lines=2,align=TextAlign.Center)
            }
        }
    }
}
@Composable fun Item(id:Int,title:String, subtitle:String, color:Color=White, end:String?=null, action:(()->Unit)?=null){
    Row(Modifier.fillMaxWidth().then(if(action==null)Modifier else Modifier.clickable(role=Role.Button,onClick=action))
        .padding(vertical=12.dp),verticalAlignment=Alignment.CenterVertically) {
        Box(Modifier.size(40.dp).clip(Curve).background(Tile),contentAlignment=Alignment.Center){I(id,null,color)}
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)){
            Txt(title,16,White,true,lines=2)
            if(subtitle.isNotEmpty())Txt(subtitle,13,Muted,lines=3)
        }
        if(end!=null)Txt(end,13,color,true,Modifier.padding(start=5.dp))
        if(action!=null)I(R.drawable.ic_chevronright,null,Muted,17)
    }
}
@Composable fun RowScope.Stat(value:String,label:String,fg:Color=White) {
    Column(Modifier.weight(1f).padding(end=4.dp)) {
        Txt(value,19,fg,true,lines=2)
        Txt(label,12,Muted,lines=2)
    }
}
@Composable fun Rule()=HorizontalDivider(color=Edge)
@Composable fun V(h:Int=12)=Spacer(Modifier.height(h.dp))
@Composable fun Eyebrow(t:String)=Txt(t.uppercase(Locale.CANADA),12,Muted,true)
@Composable fun Crest(size:Int=40)=Image(painterResource(R.drawable.crest),"Royal City Recon",Modifier.size(size.dp))
@Composable fun IconText(icon:Int,label:String,tint:Color=Muted,size:Int=13) {
    Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(6.dp)){
        I(icon,null,tint,16);Txt(label,size,tint,true,lines=2)
    }
}
