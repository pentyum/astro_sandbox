const test=require('node:test');
const assert=require('node:assert/strict');
const fs=require('node:fs');
const vm=require('node:vm');
const path=require('node:path');

test('observer entry follows only numbered observations and keeps the camera on the first frame',async()=>{
  const scripts=path.resolve(__dirname,'../../main/resources/static');
  const requests=[];
  let observation=null;
  const context=vm.createContext({
    fetch:async url=>{
      requests.push(url);
      return {ok:true,status:200,json:async()=>({step:observation?3:0,observation})};
    },
    setTimeout:()=>1,clearTimeout(){},clearInterval(){}
  });
  for(const file of ['sky-clock.js','observer.js']){
    vm.runInContext(fs.readFileSync(path.join(scripts,file),'utf8'),context);
  }
  const observer=vm.runInContext('observerSky()',context);
  const viewer={
    az:52,alt:31,fov:40,draw(){},set(mode,rows,world){this.rows=rows;this.world=world;},
    pointAt(az,alt){this.az=az;this.alt=alt;}
  };
  const view={run:'example',startLat:null,startLon:null};
  await observer.enter(viewer,view);
  assert.equal(observer.status,'等待 Agent 首次观测');
  assert.equal(viewer.rows.length,0);
  assert.equal(observer.stationLabel,'未知天体');
  assert.equal(observer.lat,null);
  observer.pause();

  observation={t_seconds:540,az:160,alt:30,radius:18,band:'G',station_lat_deg:null,station_lon_deg:null,
    sources:[{number:1,az_deg:165,alt_deg:29,mag_g:3.2}]};
  await observer.enter(viewer,view);
  assert.equal(observer.t,540);
  assert.equal(observer.hudName,'#1');
  assert.equal(viewer.world,null);
  assert.deepEqual([viewer.az,viewer.alt,viewer.fov],[52,31,40]);
  assert.deepEqual(requests,Array(2).fill('/api/watch/runs/example/observation?after=0'));
  observer.pause();
});

test('a late live observation cannot repaint the sky after returning to spectator mode',async()=>{
  const scripts=path.resolve(__dirname,'../../main/resources/static');
  let reply,draws=0;
  const context=vm.createContext({
    fetch:()=>new Promise(resolve=>{reply=resolve;}),
    clearTimeout(){},clearInterval(){},setTimeout:()=>1
  });
  for(const file of ['sky-clock.js','observer.js']){
    vm.runInContext(fs.readFileSync(path.join(scripts,file),'utf8'),context);
  }
  const observer=vm.runInContext('observerSky()',context);
  const viewer={set(){draws++;}};
  const pending=observer.enter(viewer,{run:'old'});
  observer.pause();
  reply({ok:true,status:200,json:()=>({step:0,observation:null})});
  await pending;
  assert.equal(draws,0);
});

test('leaving the galactic survey cancels its pending catalogue and restores the horizon camera',async()=>{
  const scripts=path.resolve(__dirname,'../../main/resources/static');
  let listReply,surveyReply,surveySignal;
  const context=vm.createContext({
    fetch:(url,options)=>new Promise(resolve=>{
      if(url==='/api/watch/games'){listReply=resolve;return;}
      assert.match(url,/^\/api\/watch\/galactic\?/);
      surveyReply=resolve;surveySignal=options.signal;
    }),
    sessionStorage:{getItem(){return null;}},AbortController,URLSearchParams,
    clearTimeout(){},clearInterval(){},setTimeout:()=>1,
    matchRuleForm:()=>({}),matchInvitation:()=>({clearInvitation(){}})
  });
  for(const file of ['sky-clock.js','watch.js']){
    vm.runInContext(fs.readFileSync(path.join(scripts,file),'utf8'),context);
  }
  const sky=vm.runInContext('spectatorSky()',context);
  const frames=[];
  const viewer={az:123,alt:45,fov:34,set(mode,rows){frames.push(rows);},pointAt(az,alt){Object.assign(this,{az,alt});}};
  const entering=sky.enter(viewer,null);
  const loading=sky.switchMode('galaxy');
  sky.switchMode('sky');
  assert.equal(surveySignal.aborted,true);
  assert.deepEqual([viewer.az,viewer.alt,viewer.fov],[123,45,34]);
  surveyReply({ok:true,json:async()=>({sources:[{id:'obsolete'}]})});
  await loading;
  assert.equal(sky.galaxyCount,0);
  assert(!frames.some(rows=>rows.length));
  sky.pause();listReply({ok:true,json:async()=>[]});await entering;
});
