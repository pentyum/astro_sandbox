document.addEventListener('alpine:init',()=>{
 let viewer,raw=[];
 const saved='astro-blind-key',savedRun='astro-blind-run';
 Alpine.data('blindObservatory',()=>({
  key:'',runKey:'',replayUrl:'/replay',agentName:'网页观测者',harness:'原星观测台 Web',model:'人工观测',entry:'',t:0,lat:0,lon:0,az:0,alt:0,radius:180,movable:true,newMovable:true,timeForwardOnly:false,newTimeForwardOnly:false,lastTime:0,busy:false,rows:[],query:'',selected:null,
  thought:'',reason:'',statement:'',entryType:'conclusion',finished:false,hud:'',error:'',status:'加入已有对局，或随机开一局。',copied:false,manualCopy:false,shareText:'',
  async init(){
   try{const {Viewer}=await import('/viewer.js');viewer=new Viewer(this.$refs.stage,this.$refs.sky,this.$refs.three,this.$refs.labels,{hud:v=>this.hud=v,pick:p=>this.pick(raw.find(r=>r.id===p.id),false),focus:()=>{}});
    viewer.set('sky',[],null,null,true,'bary');
    const fragment=new URLSearchParams(location.hash.slice(1)).get('observe');if(fragment)history.replaceState(null,'',location.pathname);
    const invite=fragment||sessionStorage.getItem(saved);if(!invite)return;
    const previous=JSON.parse(sessionStorage.getItem(savedRun)||'null');
    if(previous?.invite===invite){this.key=invite;this.runKey=previous.token;
     const st=await this.call('/run');this.replayUrl=st.replayUrl;this.finished=st.status==='finished';this.agentName=st.name;this.harness=st.harness;this.model=st.model;this.applyRule(st.stationRule);
     this.status='已恢复 '+st.name+' · '+st.steps+' 步'+(this.finished?' · 已结束':'');
     if(st.steps){try{this.show(await this.call('/catalog'));}catch(e){if(e.status!==422)throw e;}}
    }else{this.entry=invite;this.status='填写署名、运行框架和模型后加入该局，开始独立记录。';}
   }catch(e){this.error=e.message;}
  },
  async call(path,body,token=this.runKey,retry){
   const headers={Authorization:'Bearer '+token};if(body)headers['Content-Type']='application/json';if(retry)headers['Idempotency-Key']=retry;
   const res=await fetch('/api/agent'+path,{method:body?'POST':'GET',headers,body:body?JSON.stringify(body):undefined,credentials:'omit',cache:'no-store'});
   const j=await res.json();if(!res.ok){let e=Error(j.error||'请求失败');e.status=res.status;throw e;}return j;
  },
  pending:null,
  async submit(action){const serial=JSON.stringify(action);if(this.pending?.serial!==serial)this.pending={serial,id:crypto.randomUUID?.()||Date.now()+'-'+Math.random().toString(36).slice(2)};
   const r=await this.call('/steps',action,this.runKey,this.pending.id);this.pending=null;return r;},
  applyRule(rule){this.timeForwardOnly=rule.timeForwardOnly;this.lastTime=0;this.movable=rule.allowStationMove;this.lat=rule.lat;this.lon=rule.lon;},
  enterPlayer(){const invite=this.key||this.entry.trim();if(invite){sessionStorage.setItem(saved,invite);sessionStorage.setItem('astro-adopt-observation','1');}},
  identityReady(){return !!(this.agentName.trim() && this.harness.trim() && this.model.trim());},
  async start(invite){
   const j=await this.call('/runs',{name:this.agentName,harness:this.harness,model:this.model},invite);this.key=invite;this.runKey=j.runKey;this.replayUrl=j.replayUrl;this.applyRule(j.stationRule);this.finished=false;this.entry='';this.query='';this.t=0;this.selected=null;this.rows=[];raw=[];this.pending=null;this.copied=false;this.manualCopy=false;
   sessionStorage.setItem(saved,invite);sessionStorage.setItem(savedRun,JSON.stringify({invite,token:j.runKey}));viewer.reset();viewer.set('sky',raw,null,null,true,'bary');this.status='已登记 '+j.name+'，填写假设与理由后开始观测。';
  },
  async join(){this.busy=true;this.error='';try{await this.start(this.entry.trim());}catch(e){this.error=e.message;}finally{this.busy=false;}},
  async create(){this.busy=true;this.error='';try{const r=await fetch('/api/observe/games',{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({allowStationMove:this.newMovable,timeForwardOnly:this.newTimeForwardOnly})});if(!r.ok)throw Error('无法创建观测对局');await this.start((await r.json()).agentKey);}catch(e){this.error=e.message;}finally{this.busy=false;}},
  show(j){this.t=j.t_seconds;this.lastTime=j.t_seconds;this.lat=j.station_lat_deg;this.lon=j.station_lon_deg;this.az=j.az;this.alt=j.alt;this.radius=j.radius;this.movable=j.allow_station_move;
   raw=j.sources.map(r=>({...r,id:String(r.number)}));this.rows=raw;this.query='';this.selected=raw[0]||null;viewer.selectedId=this.selected?.id;
   viewer.set('sky',raw,null,null,true,'bary');if(j.radius<90)viewer.pointAt(j.az,j.alt);},
  async observe(){this.busy=true;this.error='';try{let r=await this.submit({type:'observation',t:this.t,lat:this.lat,lon:this.lon,az:this.az,alt:this.alt,radius:this.radius,thought:this.thought,reason:this.reason});this.show(r.observation);this.status='第 '+r.step+' 步观测已保存';this.thought='';this.reason='';}catch(e){this.error=e.message;}finally{this.busy=false;}},
  async postText(){this.busy=true;this.error='';try{let r=await this.submit({type:this.entryType,text:this.statement});this.finished=r.status==='finished';this.status='第 '+r.step+' 步已保存'+(this.finished?' · 运行结束':'');this.statement='';}catch(e){this.error=e.message;}finally{this.busy=false;}},
  results(){let q=this.query.trim().replace(/^#/,'');return q?raw.filter(r=>r.id.startsWith(q)).slice(0,12):[];},
  pick(r,centre){if(!r)return;this.selected=r;this.query='';viewer.selectedId=r.id;if(centre)viewer.pointAt(r.az_deg,r.alt_deg);else viewer.draw();},
  zoom(f){viewer?.zoom(f);},
  async copy(){
   try{const config=await fetch('/api/observe/endpoint',{cache:'no-store'});if(!config.ok)throw Error('无法读取 Agent 服务地址');
    this.shareText=observationPrompt(agentServiceBase(await config.json()),this.key,{allowStationMove:this.movable,timeForwardOnly:this.timeForwardOnly,lat:this.lat,lon:this.lon});}catch(e){this.error=e.message;return;}
   try{await navigator.clipboard.writeText(this.shareText);this.copied=true;}catch{this.manualCopy=true;this.$nextTick(()=>this.$refs.copyBox.select());}}
 }));
});
