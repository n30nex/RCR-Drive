// Convert the team's Lucide set to Android VectorDrawables at build preparation time.
const fs = require('node:fs');
const icons = require('lucide');
const keep = 'Radio Navigation Crown Route ListOrdered Map Flag Settings2 Clock ArrowUpLeft Volume2 MapPin RefreshCw LocateFixed CircleDot RadioTower ChevronUp Search Signal Crosshair Timer Trash2 Undo2 RotateCcw X VolumeX ArrowLeft ExternalLink ArrowRight ArrowUp Square CornerUpRight CornerUpLeft Layers List ArrowUpRight Play Pause Target Plus Minus ChevronRight SkipForward WifiOff Navigation2 CircleCheck Repeat2 Activity ChevronDown Compass Headphones Star'.split(" ");
keep.push('Flame','Wifi','Bluetooth','FileUp','CloudUpload','KeyRound','Shield','History','Database','CircleAlert','LogOut');
const dir='app/src/main/res/drawable';
fs.mkdirSync(dir,{recursive:true});
for(const name of keep){
 const shapes=icons[name][2].map(([el,a])=>{
  if(el==='path')return a.d;
  if(el==='ellipse')return 'M'+(+a.cx-a.rx)+','+a.cy+'a'+a.rx+','+a.ry+' 0 1,0 '+a.rx*2+',0a'+a.rx+','+a.ry+' 0 1,0 '+(-2*a.rx)+',0';
  if(el==='circle')return 'M'+(+a.cx-a.r)+','+a.cy+'a'+a.r+','+a.r+' 0 1,0 '+a.r*2+',0a'+a.r+','+a.r+' 0 1,0 '+(-2*a.r)+',0';
  if(el==='line')return 'M'+a.x1+','+a.y1+'L'+a.x2+','+a.y2;
  if(el==='polygon'||el==='polyline')return 'M'+a.points+(el==='polygon'?'Z':'');
  if(el==='rect'){
   const x=Number(a.x),y=Number(a.y),r=Number(a.rx||0),w=Number(a.width),h=Number(a.height);
   return 'M'+(x+r)+','+y+'h'+(w-2*r)+'q'+r+',0 '+r+','+r+'v'+(h-2*r)+'q0,'+r+' '+(-r)+','+r+'h'+(2*r-w)+'q'+(-r)+',0 '+(-r)+','+(-r)+'v'+(2*r-h)+'q0,'+(-r)+' '+r+','+(-r)+'z';
  }
  throw Error(el);
 });
 const xml='<vector xmlns:android="http://schemas.android.com/apk/res/android" android:width="24dp" android:height="24dp" android:viewportWidth="24" android:viewportHeight="24">\n'+shapes.map(d=>'    <path android:strokeWidth="2" android:strokeColor="#ffffff" android:strokeLineJoin="round" android:strokeLineCap="round" android:pathData="'+d+'"/>').join('\n')+'\n</vector>\n';
 fs.writeFileSync(dir+'/ic_'+name.toLowerCase()+'.xml',xml);
}
