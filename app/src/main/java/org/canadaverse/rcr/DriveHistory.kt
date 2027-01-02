package org.canadaverse.rcr

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.*
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.input.*
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.text.NumberFormat
import java.time.*
import java.time.format.DateTimeFormatter
import java.util.Locale
import org.canadaverse.rcr.Delivery.Status

private fun number(n:Int)=NumberFormat.getIntegerInstance(Locale.CANADA).format(n)
private fun stamp(r:DriveRecord)=DateTimeFormatter.ofPattern("MMM d, h:mm a",Locale.CANADA)
    .withZone(ZoneId.systemDefault()).format(Instant.ofEpochMilli(r.created))

private val Status.label get()=when(this){
    Status.REVIEW->"On phone"
    Status.QUEUED->"Queued"
    Status.SENDING->"Sending"
    Status.RECEIVED->"Received"
    Status.PENDING->"Processing"
    Status.UNKNOWN->"Unconfirmed"
    Status.REFUSED->"Not sent"
    Status.EMPTY->"Too little data"
    Status.AUTH->"Check key"
    Status.DUPLICATE->"Already sent"
}
private val Status.tint:Color get()=when(this){
    Status.RECEIVED,Status.DUPLICATE->Lime
    Status.QUEUED,Status.SENDING,Status.PENDING->Cyan
    Status.REFUSED,Status.AUTH,Status.UNKNOWN->Warning
    else->Muted
}
private fun Destination.symbol()=if(this==Destination.GAME)R.drawable.ic_crown else R.drawable.ic_database

@Composable fun DrivesPage(s:DriveState,locating:Boolean,locate:(Boolean)->Unit) {
    val info by Drives.archive.collectAsStateWithLifecycle()
    var account by remember{mutableStateOf<Destination?>(null)}
    var radioChange by remember{mutableStateOf<Boolean?>(null)}
    var details by rememberSaveable{mutableLongStateOf(-1L)}
    var exporting by rememberSaveable{mutableLongStateOf(-1L)}
    var confirm by remember{mutableStateOf(false)}
    val picker=rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()){files->
        if(files.isNotEmpty())Drives.importFiles(files)
    }
    val saver=rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")){uri->
        if(uri!=null && exporting>0)Drives.export(exporting,uri)
    }
    val locked=info.busy || !info.ready || locating
    val reviewing=info.review?:details
    val drive=info.recent.firstOrNull{it.id==reviewing}
    fun close(){details=-1;Drives.dismiss()}
    LazyColumn(Modifier.fillMaxSize(),contentPadding=PaddingValues(horizontal=18.dp,vertical=14.dp)) {
        item {
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                Txt("Drives",26,White,true,Modifier.weight(1f))
                IconText(R.drawable.ic_history,number(info.count)+" saved",Cyan)
            }
            V(12)
            Row(horizontalArrangement=Arrangement.spacedBy(9.dp)){
                Action(if(locating)"Locating..." else "Record",R.drawable.ic_wifi,Modifier.weight(1f),
                    true,!locked && s.region!=null){confirm=true}
                Action("Import CSV",R.drawable.ic_fileup,Modifier.weight(1.12f),enabled=!locked){
                    picker.launch(arrayOf("*/*"))
                }
            }
            if(info.busy || !info.ready || locating){
                V();LinearProgressIndicator(Modifier.fillMaxWidth(),color=Cyan,trackColor=Tile)
            }
            if(info.message!=null && drive==null){
                Row(Modifier.fillMaxWidth().padding(top=8.dp),verticalAlignment=Alignment.CenterVertically){
                    Txt(info.message.orEmpty(),14,White,modifier=Modifier.weight(1f),lines=5)
                    Tool(R.drawable.ic_x,"Dismiss",Muted){Drives.dismiss()}
                }
            }
            V(20)
            Row(verticalAlignment=Alignment.CenterVertically){
                Eyebrow("Auto-upload")
                Spacer(Modifier.weight(1f))
                Txt(info.connected.size.toString()+" / 2 linked",12,if(info.connected.size==2)Lime else Muted,true)
            }
            V(6);Rule()
            for(dest in Destination.entries) {
                val on=dest in info.connected
                val what=if(dest==Destination.GAME)"Personal key · Wi-Fi and BLE CSV" else "Team key · anonymous area totals"
                Item(dest.symbol(),dest.title,what,if(on)Lime else Cyan,if(on)"On" else "Link"){
                    if(!locked){Drives.dismiss();account=dest}
                }
                Rule()
            }
            val eligible=Destination.GAME in info.connected
            Row(Modifier.fillMaxWidth().padding(vertical=10.dp),verticalAlignment=Alignment.CenterVertically){
                I(R.drawable.ic_radiotower,null,if(info.radioEnabled)Lime else Muted,22)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)){
                    Txt("Radio reports",16,White,true,lines=2)
                    Txt(if(eligible)"WDGWars · aircraft and mesh" else "Link WDGWars first",13,Muted,lines=2)
                }
                Switch(checked=info.radioEnabled,onCheckedChange={radioChange=it},enabled=eligible && !locked,
                    modifier=Modifier.semantics { contentDescription="WDGWars radio reports" },
                    colors=SwitchDefaults.colors(checkedTrackColor=Lime,checkedThumbColor=Panel))
            }
            if(info.radio.isNotEmpty()){
                Eyebrow("Radio reports · last 30 days")
                for(r in info.radio){
                    Row(Modifier.fillMaxWidth().padding(vertical=4.dp),verticalAlignment=Alignment.CenterVertically){
                        val summary=number(r.planes)+" aircraft · "+number(r.nodes)+" mesh"
                        Txt(summary,13,Muted,modifier=Modifier.weight(1f),lines=2)
                        Txt(r.state.label+(if(r.state==Status.RECEIVED)" · "+number(r.imported)+" new" else ""),13,r.state.tint,true,lines=2)
                    }
                }
                V(6)
            }
            Rule()
            V(12)
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                Column(Modifier.weight(1f)){
                    Txt("Route history",16,White,true)
                    Txt(number(info.learned)+" local areas  ·  "+number(info.teamSize)+" team",13,Muted,lines=2)
                    if(info.teamTime>0)Txt("Team update "+age(info.teamTime/1000),12,Muted)
                }
                if(Destination.TEAM in info.connected)
                    Tool(R.drawable.ic_refreshcw,"Update team areas",Cyan,Tile){if(!locked)Drives.reload()}
            }
            V(22)
            Eyebrow("Recent drives")
            V(6);Rule()
            if(info.recent.isEmpty()) {
                V(18)
                IconText(R.drawable.ic_shield,"No drives on this phone",White,15);V(6)
                Txt("Biscuit, Durin and other WiGLE files stay local until you approve each upload.",14,Muted,lines=4)
            }
        }
        items(info.recent,key={it.id}) { r->
            Row(Modifier.fillMaxWidth().clickable{if(!locked){Drives.dismiss();details=r.id}}.padding(vertical=13.dp),
                verticalAlignment=Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Txt((if(r.imported)"Import" else "Phone")+" #"+r.id+"  ·  "+stamp(r),16,White,true,lines=2)
                    V(6)
                    Row(horizontalArrangement=Arrangement.spacedBy(12.dp)){
                        IconText(R.drawable.ic_wifi,number(r.wifi),Cyan)
                        IconText(R.drawable.ic_bluetooth,number(r.ble),Purple)
                    }
                    V(6)
                    for(dest in Destination.entries){
                        val state=r.receipt(dest).state()
                        Txt(dest.title+"  ·  "+state.label,13,state.tint,lines=2)
                    }
                }
                I(R.drawable.ic_chevronright,"View drive",Muted)
            }
            Rule()
        }
    }
    radioChange?.let{ enable->
        AlertDialog(onDismissRequest={radioChange=null},
            title={Txt(if(enable)"Send radio reports?" else "Stop radio uploads?",20,White,true,lines=2)},
            text={Txt(if(enable)"On new GPS drives, connected receivers can send the first public position, ID and time for each aircraft or mesh node to WDGWars. No messages, imported files or practice trips. Unsent reports expire after 24 hours."
                else "Unsent radio reports will be discarded. Drive CSV uploads and earlier receipts stay as they are.",15,Muted,modifier=Modifier.verticalScroll(rememberScrollState()),lines=22)},
            confirmButton={TextButton(onClick={radioChange=null;Drives.setRadio(enable)}){Txt(if(enable)"Enable" else "Stop & discard",15,if(enable)Lime else Warning,true)}},
            dismissButton={TextButton(onClick={radioChange=null}){Txt("Cancel",15,Muted,true)}})
    }
    if(confirm) AlertDialog(onDismissRequest={confirm=false},title={Txt("Record on this phone?",20,White,true,lines=2)},
        text={Column(Modifier.verticalScroll(rememberScrollState())) {
            Txt("Record GPS and fresh Android Wi-Fi observations. No route needed.",15,Muted,lines=4)
            V()
            Txt(if(info.connected.isEmpty())"Uploads off. This drive stays on your phone."
                else "Auto-upload when you finish: "+info.connected.joinToString(" and "){it.title}+".",15,White,true,lines=4)
            if(info.radioEnabled){V();Txt("Radio reports on for connected receivers.",14,Cyan,lines=3)}
            if(s.targets.isNotEmpty()){V();Txt("This clears your current square selection.",14,Warning,lines=3)}
        }},
        confirmButton={TextButton(onClick={confirm=false;locate(true)}){Txt("Start recording",15,Lime,true)}},
        dismissButton={TextButton(onClick={confirm=false}){Txt("Cancel",15,Muted,true)}})
    account?.let{ dest -> AccountDialog(dest,info){account=null;Drives.dismiss()} }
    if(drive!=null) DriveDialog(drive,info,::close){
        exporting=drive.id
        saver.launch("rcr-drive-"+drive.id+".csv")
    }
}
@Composable private fun AccountDialog(dest:Destination,a:Archive,close:()->Unit) {
    val on=dest in a.connected
    val initial=remember{on}
    var value by remember{mutableStateOf("")}
    val game=dest==Destination.GAME
    LaunchedEffect(on,a.busy){if(on!=initial && !a.busy)close()}
    AlertDialog(onDismissRequest={if(!a.busy)close()},properties=DialogProperties(securePolicy=SecureFlagPolicy.SecureOn),
        icon={I(if(on)R.drawable.ic_logout else R.drawable.ic_keyround,null,if(on)Danger else Cyan,24)},
        title={Txt(if(on)"Disconnect "+dest.title+"?" else "Link "+dest.title,20,White,true,lines=2)},
        text={Column(Modifier.verticalScroll(rememberScrollState())) {
            Txt(when {
                on && game->"Stops automatic uploads and discards pending radio reports. Saved CSVs stay on the phone for review."
                on->"Removes this key and pauses unsent drives. Saved CSVs stay on your phone."
                game->"New phone drives go to your WDGWars account with device addresses, times and GPS positions. Names are removed."
                else->"Share fixed Wi-Fi and Bluetooth counts by area and receive the team map. No names, addresses, trip paths or WDG key."
            },15,Muted,lines=8)
            if(!on) {
                V()
                Txt("Imports always need approval.",14,Cyan,true,lines=2)
                V()
                OutlinedTextField(value,{value=it.take(128)},Modifier.fillMaxWidth(),enabled=!a.busy,
                    label={Txt(if(game)"Personal WDG API key" else "Canadaverse team key",14,Muted)},
                    singleLine=true,shape=Curve,visualTransformation=PasswordVisualTransformation(),
                    keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Password,autoCorrectEnabled=false))
            }
            if(a.busy){V();LinearProgressIndicator(Modifier.fillMaxWidth(),color=Cyan)}
            if(a.message!=null){V();Txt(a.message,14,Warning,lines=4)}
        }},
        confirmButton={TextButton(enabled=!a.busy && (on || value.isNotBlank()),onClick={
            if(on)Drives.signOut(dest) else {Drives.signIn(dest,value);value=""}
        }){Txt(if(on)"Disconnect" else "Verify & enable",15,if(on)Danger else Lime,true)}},
        dismissButton={TextButton(enabled=!a.busy,onClick=close){Txt("Cancel",15,Muted,true)}})
}
@OptIn(ExperimentalMaterial3Api::class)
@Composable private fun DriveDialog(d:DriveRecord,a:Archive,close:()->Unit,export:()->Unit) {
    var remove by remember(d.id){mutableStateOf(false)}
    var choices by remember(d.id){mutableStateOf(emptySet<Destination>())}
    var confirm by remember(d.id){mutableStateOf(false)}
    val locked=d.busy || a.busy
    val sheet=rememberModalBottomSheetState(skipPartiallyExpanded=true)
    ModalBottomSheet(sheetState=sheet,onDismissRequest=close,containerColor=Panel) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start=18.dp,end=18.dp,bottom=22.dp)){
            Row(verticalAlignment=Alignment.CenterVertically){
                Txt((if(d.imported)"Imported drive #" else "Phone drive #")+d.id,21,White,true,Modifier.weight(1f))
                Tool(R.drawable.ic_x,"Close",Muted){close()}
            }
            Txt(stamp(d)+"  ·  "+number(d.areas)+" local areas",13,Muted)
            V(14)
            Row {
                Stat(number(d.wifi),"Wi-Fi",Cyan)
                Stat(number(d.fixed),"Fixed candidates",Lime)
                Stat(number(d.ble),"Bluetooth",Purple)
            }
            V(10)
            if(d.skipped>0)Txt(number(d.skipped)+" rows excluded",12,Muted)
            if(a.message!=null){V(8);Txt(a.message,14,Cyan,lines=4)}
            V(16)
            Eyebrow("Upload receipts")
            for(dest in Destination.entries){
                val receipt=d.receipt(dest)
                val state=receipt.state()
                val available=state.canQueue(dest) && dest in a.connected && !locked
                val game=dest==Destination.GAME
                val caption=when{
                    state==Status.UNKNOWN && game->"Check your WDG profile before any resend."
                    state==Status.PENDING->"Accepted for processing. Scoring not confirmed."
                    state==Status.RECEIVED && game->listOfNotNull(
                        receipt.imported().takeIf{it>=0}?.let{number(it)+" imported"},
                        receipt.captured().takeIf{it>=0}?.let{number(it)+" captured"}
                    ).joinToString(" · ").ifEmpty{"File received. Check WDG for score."}
                    state==Status.EMPTY->"No area met the sharing threshold."
                    state==Status.AUTH->"Disconnect, then verify the key again."
                    state.canQueue(dest) && dest !in a.connected->"Link "+dest.title+" to send."
                    game->"CSV with locations, times and device addresses"
                    else->number(d.shared)+" anonymous area totals"
                }
                V(8);Rule()
                Row(Modifier.fillMaxWidth().clickable(enabled=available){
                    choices=if(dest in choices)choices-dest else choices+dest
                }.padding(vertical=10.dp),verticalAlignment=Alignment.CenterVertically){
                    Column(Modifier.weight(1f)) {
                        Txt(dest.title+"  ·  "+state.label,15,state.tint,true,lines=2)
                        V(3)
                        Txt(caption,13,Muted,lines=3)
                    }
                    if(available)Checkbox(checked=dest in choices,onCheckedChange={choices=if(it)choices+dest else choices-dest})
                    else I(dest.symbol(),null,state.tint)
                }
            }
            if(d.imported && d.game.state().canQueue(Destination.GAME)) {
                Txt("Keep the original files. Leave WDGWars unchecked if your collector queued or submitted any of them.",14,Warning,lines=5)
                V(10)
            }
            if(choices.isNotEmpty()){
                Action(if(choices.size==2)"Review both uploads" else "Review upload",R.drawable.ic_cloudupload,
                    Modifier.fillMaxWidth(),true,!locked){confirm=true}
                V(8)
            }
            Row(verticalAlignment=Alignment.CenterVertically) {
                Action("Export CSV",R.drawable.ic_fileup,Modifier.weight(1f),enabled=!locked){export()}
                Spacer(Modifier.width(12.dp))
                Tool(R.drawable.ic_trash2,"Remove from this phone",if(locked)Muted else Danger,Tile,50){
                    if(!locked)remove=true
                }
            }
        }
    }
    if(remove)AlertDialog(onDismissRequest={remove=false},
        title={Txt("Remove local drive?",20,White,true,lines=2)},
        text={Txt("Deletes the app copy, local learning and unsent uploads. External originals and server receipts are unchanged.",15,Muted,lines=6)},
        confirmButton={TextButton(onClick={remove=false;Drives.remove(d.id);close()}){Txt("Remove",15,Danger,true)}},
        dismissButton={TextButton(onClick={remove=false}){Txt("Cancel",15,White,true)}})
    if(confirm)AlertDialog(onDismissRequest={confirm=false},
        title={Txt("Send drive #"+d.id+"?",20,White,true)},
        text={Column(Modifier.verticalScroll(rememberScrollState())) {
            if(Destination.GAME in choices){
                Txt("WDGWars receives my own observations with GPS, time and device addresses. I haven't submitted or queued these elsewhere.",15,White,lines=7)
                V()
            }
            if(Destination.TEAM in choices)Txt("Canadaverse receives "+d.shared+" anonymous area totals only.",15,Cyan,lines=4)
        }},
        confirmButton={TextButton(onClick={confirm=false;Drives.approve(d.id,choices);close()}){Txt("Confirm & send",15,Lime,true)}},
        dismissButton={TextButton(onClick={confirm=false}){Txt("Cancel",15,Muted,true)}})
}
