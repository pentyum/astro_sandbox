export function managementTools(signal,onGameCreated){
 let ownerKey,editOriginal;
 async function request(path,method='GET',data){
  const headers={};
  if(ownerKey)headers['X-Owner-Key']=ownerKey;
  if(data)headers['Content-Type']='application/json';
  const response=await fetch('/api'+path,{method,headers,body:data?JSON.stringify(data):undefined,signal,cache:'no-store'});
  if(!response.ok){
   const problem=await response.json().catch(()=>({}));
   throw Error(problem.error||'HTTP '+response.status);
  }
  return response.json();
 }
 return {
  panel:'edit',world:null,sourceLabel:'',stationChoice:'',editKey:'',edit:{},rules:null,
  submitting:false,loadingRules:false,regenConfirm:false,popVersion:0,systems:0,message:'',dialogError:'',
  ruleFields:[['minPlanets','行星数下限',1],['maxPlanets','行星数上限',1],['maxMoons','每颗最多卫星',1],['spacing','轨道间距倍数',.01],['eMax','偏心率上限',.01],['giantFraction','巨行星概率',.01],['albedoMin','几何反照率下限',.01],['albedoMax','几何反照率上限',.01],['tiltMax','轴倾角上限 / °',1],['spinMinDays','自转最短 / 天',.01],['spinMaxDays','自转最长 / 天',.01]],
  editFields:[['aKm','半长轴 / km'],['e','偏心率'],['inc','轨道倾角 / °'],['node','升交点 / °'],['peri','近心点幅角 / °'],['mean','初始平近点角 / °'],['spinDays','有符号自转 / 天'],['tilt','轴倾角 / °'],['spinNode','自转轴节点 / °'],['phase','本初子午线相位 / °'],['precessionYears','轴进动 / 年（0 关闭）'],['albedo','几何反照率'],['bond','Bond 反照率'],['greenhouse','温室增温 / K'],['radiusKm','半径 / km'],['massEarth','质量 / 地球质量']],
  async load({type,id}){
   let path;
   if(type==='earth'){path='/admin/earth/world';this.sourceLabel='地球自由浏览';}
   else if((type==='game'||type==='archive')&&/^[0-9a-f-]{36}$/i.test(id)){
    path='/admin/'+(type==='archive'?'archives':'games')+'/'+id+'/world';
    this.sourceLabel=(type==='archive'?'观测存档 ':'当前对局 ')+id.slice(0,8);
   }else throw Error('无效的管理目标');
   ownerKey=(await request(path,'POST')).ownerKey;
   this.world=await request('/world');
   this.editKey=this.world.stationKey;
   this.stationChoice=this.landableBodies().some(b=>b.key===this.editKey)?this.editKey:'';
   this.loadEdit();
  },
  solids(){return this.world?.bodies.filter(b=>b.kind!=='star')||[];},
  landableBodies(){return this.solids().filter(b=>!(this.world.solar && b.key==='earth'));},
  loadEdit(){let b=this.world.bodies.find(b=>b.key===this.editKey);this.edit={aKm:b.orbit.aKm,e:b.orbit.e,inc:b.orbit.inc,node:b.orbit.node,peri:b.orbit.peri,mean:b.orbit.mean,spinDays:b.spin.days,tilt:b.spin.tilt,spinNode:b.spin.node,phase:b.spin.phase,precessionYears:b.spin.precessionYears,albedo:b.albedo,bond:b.bond,greenhouse:b.greenhouse,radiusKm:b.radiusKm,massEarth:b.massEarth};editOriginal={...this.edit};},
  async selectPanel(panel){
   this.panel=panel;this.regenConfirm=false;this.dialogError='';this.message='';
   if(panel!=='population'||this.rules||this.loadingRules)return;
   this.loadingRules=true;
   try{this.showPopulation(await request('/population'));}
   catch(e){if(!signal.aborted)this.dialogError=e.message;}
   finally{this.loadingRules=false;}
  },
  showPopulation(p){this.rules=p.rules;this.popVersion=p.version;this.systems=p.systems;},
  async saveEdit(){
   if(this.submitting)return;
   this.submitting=true;this.dialogError='';
   try{
    const values=Object.fromEntries(Object.entries(this.edit).filter(([key,value])=>value!==editOriginal[key]));
    const game=await request('/admin/games/revise','POST',{stationKey:this.stationChoice,bodyKey:this.editKey,values});
    await onGameCreated(game);
   }catch(e){if(!signal.aborted)this.dialogError=e.message;}finally{this.submitting=false;}
  },
  async regenerate(){
   if(this.submitting||!this.regenConfirm)return;
   this.submitting=true;this.dialogError='';
   try{
    this.showPopulation(await request('/population/regenerate','POST',this.rules));
    this.regenConfirm=false;this.message='已发布行星目录 v'+this.popVersion;
   }catch(e){if(!signal.aborted)this.dialogError=e.message;}finally{this.submitting=false;}
  }
 };
}
