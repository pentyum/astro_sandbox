const skyClock=(()=>{
 const epoch=Date.UTC(2000,0,1,12);
 return {
  now:()=>Math.floor((Date.now()-epoch)/1000),
  calendar(t){
   const date=new Date(epoch+t*1000+8*3600*1000);
   return Number.isFinite(date.getTime())?date.toISOString().slice(0,19):'';
  },
  seconds:date=>(Date.parse(date+'+08:00')-epoch)/1000
 };
})();

// Benchmark durations use SI seconds, independent of the landing body's rotation.
function formatDuration(seconds){
 if(!Number.isFinite(seconds)||seconds<0)return '—';
 if(seconds===0)return '0 秒';
 if(seconds<0.001)return '不足 1 毫秒';
 let days=Math.floor(seconds/86400);
 let ms=Math.round((seconds%86400)*1000);
 if(ms===86400000){days++;ms=0;}
 if(!days && ms<1000)return ms+' 毫秒';
 const hours=Math.floor(ms/3600000),minutes=Math.floor(ms/60000)%60;
 const parts=[[days,'天'],[hours,'小时'],[minutes,'分钟'],[(ms%60000)/1000,'秒']];
 return parts.filter(([amount])=>amount>0).map(([amount,unit])=>amount+' '+unit).join(' ');
}

function formatScheduleTime(seconds){
 if(!Number.isFinite(seconds))return '—';
 const whole=Math.trunc(seconds),t=Math.abs(whole);
 const parts=[Math.floor(t/3600),Math.floor(t/60)%60,t%60];
 return (whole<0?'−':'')+parts.map(n=>String(n).padStart(2,'0')).join(':');
}

function formatObservationTime(seconds){
 if(!Number.isFinite(seconds))return '—';
 return (seconds<0?'−':'')+formatDuration(Math.abs(seconds));
}

// Free browsing applies a time immediately. In an Agent run it is a draft until
// an observation with a thought and reason is submitted. Live clocks are read-only.
function skySiteControls(){
 let timer,lastRefresh;
 return {
  date:'',stepSeconds:3600,syncTime:false,
  stopClock(){clearInterval(timer);this.syncTime=false;},
  dateSeconds(){
   if(this.syncTime)return skyClock.now();
   return this.date===skyClock.calendar(this.t)?this.t:skyClock.seconds(this.date);
  },
  setClockSync(enabled){
   if(this.clockMode!=='browse'||!this.clockReady)return;
   this.stopClock();this.syncTime=enabled;
   const time=skyClock.now();this.date=skyClock.calendar(time);lastRefresh=time;
   this.refreshSkyTime(time,true);
   if(enabled)timer=setInterval(()=>{
    if(document.hidden||this.clockMode!=='browse')return;
    const t=skyClock.now();this.date=skyClock.calendar(t);
    if(!this.clockPending()&&Math.abs(t-lastRefresh)>=5){lastRefresh=t;this.refreshSkyTime(t,true);}
   },1000);
  },
  applyTime(offset=0){
   if(this.clockMode==='live'||(this.syncTime&&offset)||!document.getElementById('sky-site-form').reportValidity())return;
   const t=this.dateSeconds()+offset;
   if(!Number.isFinite(t)){this.error='请输入有效的观测日期和时间';return;}
   if(this.clockMode==='agent'&&this.timeForwardOnly&&t<this.lastTime){
    this.error='观测时间须大于或等于 '+this.lastTime+' 秒。';return;
   }
   this.date=skyClock.calendar(t);
   if(this.clockMode==='agent'){this.t=t;this.error='';return;}
   return this.refreshSkyTime(t,false);
  },
  hangzhou(){
   if(this.clockMode!=='browse')return;
   const t=skyClock.now();this.date=skyClock.calendar(t);this.lat=30.2741;this.lon=120.1551;
   return this.refreshSkyTime(t,false,true);
  }
 };
}
