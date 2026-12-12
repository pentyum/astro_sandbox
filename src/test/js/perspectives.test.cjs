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
  await sky.switchMode('galaxy');
  const loading=sky.setGalaxyObserver('free');
  sky.switchMode('sky');
  assert.equal(surveySignal.aborted,true);
  assert.deepEqual([viewer.az,viewer.alt,viewer.fov],[123,45,34]);
  surveyReply({ok:true,json:async()=>({sources:[{id:'obsolete'}]})});
  await loading;
  assert.equal(sky.galaxyCount,0);
  assert(!frames.some(rows=>rows.length));
  sky.pause();listReply({ok:true,json:async()=>[]});await entering;
});

test('station survey rotates the captured frame and reuses its selected source, timestamp and measurements',async()=>{
  const scripts=path.resolve(__dirname,'../../main/resources/static');
  let listReply;
  const requests=[];
  const context=vm.createContext({
    fetch:url=>{
      requests.push(url);
      if(url==='/api/watch/games')return new Promise(resolve=>{listReply=resolve;});
      assert.match(url,/^\/api\/watch\/target\?/);
      return Promise.resolve({ok:true,json:async()=>({distance_pc:.06})});
    },
    sessionStorage:{getItem(){return null;}},AbortController,URLSearchParams,describeStation:()=>({}),
    clearTimeout(){},clearInterval(){},setTimeout:()=>1,matchRuleForm:()=>({}),matchInvitation:()=>({clearInvitation(){}})
  });
  for(const file of ['sky-clock.js','watch.js'])vm.runInContext(fs.readFileSync(path.join(scripts,file),'utf8'),context);
  const sky=vm.runInContext('spectatorSky()',context);
  const viewer={az:0,alt:0,fov:34,draw(){},set(mode,rows){this.rows=rows;},
    pointAt(az,alt){Object.assign(this,{az,alt});},galacticReadings:()=>[],observationReadings:()=>[],astrometryReadings:()=>[]};
  const entering=sky.enter(viewer,null);
  const frame={world:{bodies:[{key:'p1',name:'测试站'}],stationKey:'p1',skyKeys:{}},scene:{discs:{}},
    stars:[{ref:'body:companion1',az:0,alt:30,mag:-6.2,name:'南门二A',number:'3.4',
      details:{radial_velocity_kms:-4.5,spectral_type:'G2V'}}],
    t:271,lat:-11,lon:32,axes:{north:{x:0,y:1,z:0},east:{x:1,y:0,z:0},up:{x:0,y:0,z:1}}};
  sky.receive(frame);
  await sky.pick('body:companion1',false);
  await sky.switchMode('galaxy');
  assert.equal(sky.galaxyObserver,'station');
  const [row]=viewer.rows;
  assert.equal(row.l_deg,90);assert(Math.abs(row.b_deg-30)<1e-10);
  assert.equal(row.az_deg,undefined);
  assert.equal(row.mag_g,-6.2);assert.equal(row.radial_velocity_kms,-4.5);
  assert.equal(row.spectral_type,'G2V');assert.equal(row.number,'3.4');assert.equal(row.display_name,'南门二A');
  assert.equal(viewer.selectedId,'body:companion1');assert.equal(requests[1],requests[2]);
  assert.match(requests[2],/body=p1&t=271&lat=-11&lon=32/);
  sky.receive({...frame,stars:[{...frame.stars[0],az:90}]});
  assert.equal(viewer.rows[0].l_deg,0);
  sky.pause();listReply({ok:true,json:async()=>[]});await entering;
});

test('a lost browser registration survives a reload without storing the platform credential',async()=>{
  const values=new Map(),keys=[];
  const context=vm.createContext({
    crypto:require('node:crypto').webcrypto,
    sessionStorage:{
      getItem:key=>values.get(key)??null,
      setItem:(key,value)=>values.set(key,value),
      removeItem:key=>values.delete(key)
    },
    clearTimeout(){},clearInterval(){},setTimeout:()=>1,
    fetch:async()=>({ok:true,json:async()=>({step:0})})
  });
  const scripts=path.resolve(__dirname,'../../main/resources/static');
  for(const file of ['sky-clock.js','observer.js']){
    vm.runInContext(fs.readFileSync(path.join(scripts,file),'utf8'),context);
  }
  async function submit(fail){
    const observer=context.observerSky();
    await observer.enter({set(){},reset(){}},{run:'test'});
    observer.gameInput='room';
    observer.call=async (route,body,token,key)=>{
      assert.equal(route,'/runs');
      assert.equal(token,'sensitive');
      keys.push(key);
      if(fail)throw Error('lost reply');
      return {stationRule:{},keyId:'key-id',userId:1,runId:'run'};
    };
    await observer.start('sensitive');
  }
  await assert.rejects(submit(true),/lost reply/);
  assert.ok(keys[0]);
  assert.ok(!JSON.stringify([...values]).includes('sensitive'));
  await submit(false);
  assert.equal(keys[0],keys[1]);
  await submit(false);
  assert.notEqual(keys[1],keys[2]);
  assert.ok(!JSON.stringify([...values]).includes('sensitive'));
});

test('browser retries the same step after reload with only a fingerprint in storage',async()=>{
  const values=new Map(), keys=[];
  const context=vm.createContext({
    crypto:require('node:crypto').webcrypto,TextEncoder,
    sessionStorage:{
      getItem:key=>values.get(key)??null,
      setItem:(key,value)=>values.set(key,value),
      removeItem:key=>values.delete(key)
    },skySiteControls:()=>({})
  });
  vm.runInContext(fs.readFileSync(path.join(__dirname,'../../main/resources/static/observer.js'),'utf8'),context);
  async function send(fail){
    const observer=context.observerSky();
    observer.runId='my-run';
    observer.call=async (route,body,token,key)=>{
      keys.push(key);
      if(fail)throw Error('lost');
      return {type:'note',step:1};
    };
    await observer.submit({type:'note',text:'private note'});
  }
  await assert.rejects(send(true),/lost/);
  assert.ok(!JSON.stringify([...values]).includes('private note'));
  await send(false);
  assert.ok(keys[0]);
  assert.equal(keys[0],keys[1]);
  assert.equal(values.size,0);
  await send(false);
  assert.notEqual(keys[1],keys[2]);
});

test('survey settings follow the saved game when changing instruments',()=>{
  const scripts=path.resolve(__dirname,'../../main/resources/static');
  const context=vm.createContext({});
  for(const file of ['sky-clock.js','observer.js']){
    vm.runInContext(fs.readFileSync(path.join(scripts,file),'utf8'),context);
  }
  const observer=vm.runInContext('observerSky()',context);
  observer.applyRule({classicFieldWidthDeg:2});
  assert.deepEqual([observer.fieldWidth,observer.radius],[2,1]);
  const telescopes=[{id:'deep',fieldWidthDeg:1}];
  observer.applyRule({management:{surveyFieldWidthDeg:60,surveyMaxSeconds:60,telescopes}});
  assert.deepEqual([observer.fieldWidth,observer.radius,observer.exposureSeconds],[60,30,60]);
  observer.operations={sites:[{siteId:1,telescope:'deep'}]};
  observer.operatingSite='1';
  observer.chooseInstrument();
  assert.deepEqual([observer.fieldWidth,observer.radius,observer.exposureSeconds],[1,.5,60]);
  observer.operatingSite='';
  observer.chooseInstrument();
  assert.deepEqual([observer.fieldWidth,observer.radius,observer.exposureSeconds],[60,30,60]);
  observer.applyRule({management:{surveyMaxSeconds:45,telescopes:[{id:'deep',fieldRadiusDeg:3}]}});
  assert.deepEqual([observer.fieldWidth,observer.radius,observer.exposureSeconds],[undefined,180,45]);
});

test('rentals leave a fixed field to the rented telescope and keep the old radius for legacy rooms',async()=>{
  const observer=vm.runInNewContext(fs.readFileSync(path.resolve(__dirname,'../../main/resources/static/observer.js'),'utf8')+'\nobserverSky()', {skySiteControls:()=>({})});
  let request;
  observer.matchSend=async cmd=>{request=cmd;};
  observer.refreshMatch=async()=>{};
  observer.matchPointing=true;
  observer.applyRule({management:{surveyFieldWidthDeg:60,surveyMaxSeconds:60,telescopes:[{id:'deep',fieldWidthDeg:1}]}});
  await observer.placeMatchOrder('request');
  assert.equal(request.terms.band,'G');
  assert.equal('radius' in request.terms,false);
  observer.applyRule({management:{surveyMaxSeconds:60,telescopes:[{id:'deep',fieldRadiusDeg:3}]}});
  observer.radius=.5;
  await observer.placeMatchOrder('accept');
  assert.equal(request.terms.radius,.5);
});
