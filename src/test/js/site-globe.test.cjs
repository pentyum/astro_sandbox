const {test}=require('node:test');
const assert=require('node:assert/strict');
const {readFileSync}=require('node:fs');
const {join}=require('node:path');
const vm=require('node:vm');

function recorder(players){
 const text=new Map();
 const pen=new Proxy({
  clearRect(){text.clear();},measureText(s){return {width:s.length*12};},
  fillText(s,x,y){text.set(s,[x,y]);}
 },{get:(obj,k)=>obj[k]??(()=>{})});
 const canvas={getContext:()=>pen,toDataURL:()=>'data:image/png;base64,'};
 const realm=vm.createContext({document:{createElement:()=>canvas},HTMLElement:class{},customElements:{define(){}}});
 vm.runInContext(readFileSync(join(__dirname,'../../main/resources/static/site-globe.js'),'utf8'),realm);
 const movie=realm.SiteGlobe.movie(242);
 const moments=['opening','survey','rented_exposure','note','ended'].map((activity,step)=>({
  step,activity,lights:[],lat:step===2?-30:0,lon:step===2?80:0,
  pointLabel:step===2?'1:观测站a':null
 }));
 movie.load({initialLon:0,sites:[],moments,players});
 return (step,route=null)=>{
  movie.frames(step,0,1,15,!!route,route?[route]:null);
  return new Map(text);
 };
}
const origin={step:0,lat:0,lon:0},destination={step:1,lat:30,lon:40};

test('the management player remains at the survey position during a remote exposure and subsequent notes',()=>{
 const frame=recorder([{playerNumber:null,positions:[origin,destination]}]);
 const start=frame(0).get('当前位置'),arrived=frame(1).get('当前位置');
 assert.notDeepEqual(start,arrived);
 const remote=frame(2);
 assert.deepEqual(remote.get('当前位置'),arrived);
 assert.ok(remote.has('1:观测站a'));
 assert.deepEqual(frame(3).get('当前位置'),arrived);
 assert.deepEqual(frame(0).get('当前位置'),start);
});

test('PvP separates co-located numbers and animates only the moving player',()=>{
 const frame=recorder([{playerNumber:1,positions:[origin,destination]},{playerNumber:2,positions:[origin]}]);
 const opening=frame(0);
 assert.deepEqual([...opening.keys()].sort(),['1','2']);
 assert.notDeepEqual(opening.get('1'),opening.get('2'));
 const midway=frame(1,[15,20]),arrival=frame(1);
 assert.notDeepEqual(midway.get('1'),arrival.get('1'));
 assert.deepEqual(midway.get('2'),arrival.get('2'));
 assert.deepEqual(frame(4),arrival);
});

function movingClassic(start,bearing,degrees,shape={aKm:1,bKm:1,cKm:1}){
 const rad=Math.PI/180,lat=start.lat*rad,lon=start.lon*rad,az=bearing*rad;
 const n=[Math.cos(lat)*Math.cos(lon),Math.cos(lat)*Math.sin(lon),Math.sin(lat)];
 const east=[-Math.sin(lon),Math.cos(lon),0],north=[-Math.sin(lat)*Math.cos(lon),-Math.sin(lat)*Math.sin(lon),Math.cos(lat)];
 const axes=[shape.aKm,shape.bKm,shape.cKm],unit=a=>a.map(v=>v/Math.hypot(...a));
 const u=unit(n.map((x,i)=>x*axes[i])),v=unit(east.map((x,i)=>(x*Math.sin(az)+north[i]*Math.cos(az))/axes[i]));
 const vec=a=>({x:a[0],y:a[1],z:a[2]}),phase=degrees*rad;
 const e=unit(u.map((x,i)=>(x*Math.cos(phase)+v[i]*Math.sin(phase))/axes[i]));
 const end={lat:Math.asin(e[2])/rad,lon:Math.atan2(e[1],e[0])/rad};
 const record={start,end,travelAngle:phase,finalPhase:phase%(2*Math.PI),track:{shape,u:vec(u),v:vec(v)}};
 let frame,anchor;
 const pen=new Proxy({
  clearRect(){frame={labels:[],ends:[],directions:[]};anchor=null;},
  translate(x,y){anchor=[x,y];},
  arc(x,y,r){if(r===3)frame.ends.push([x,y]);},
  measureText(s){return {width:s.length*11};},
  fillText(text,x,y){frame.labels.push([text,x,y,this.globalAlpha]);},
  rotate(a){frame.directions.push([a,anchor]);}
 },{get:(obj,k)=>obj[k]??(()=>{})});
 const canvas={getContext:()=>pen,toDataURL:()=>'data:image/png;base64,'+Buffer.from(JSON.stringify(frame)).toString('base64')};
 const realm=vm.createContext({document:{createElement:()=>canvas},HTMLElement:class{},customElements:{define(){}}});
 vm.runInContext(readFileSync(join(__dirname,'../../main/resources/static/site-globe.js'),'utf8'),realm);
 const movie=realm.SiteGlobe.movie(242);
 movie.load({initialLon:0,classic:true,shape,sites:[],journeys:{1:record},moments:[
  {step:0,activity:'opening',lights:[],...start},{step:1,activity:'observation',lights:[],...end}
 ]});
 const clock={first:5,depart:15,arrive:45,last:55};
 return (step,t,move=false,count=1)=>Array.from(movie.frames(step,t,count,10,move,null,move?clock:null),s=>JSON.parse(Buffer.from(s,'base64').toString()));
}

test('a classic move faces both ends, draws direction arrows, then returns to its original overview',()=>{
 for(const [start,bearing,degrees,shape] of [
  [{lat:10,lon:170},90,43], [{lat:70,lon:50},0,65,{aKm:11,bKm:10,cKm:8}],
  [{lat:0,lon:160},90,2], [{lat:0,lon:160},90,180], [{lat:-55,lon:160},90,279], [{lat:30,lon:160},15,450]
 ]){
  const frame=movingClassic(start,bearing,degrees,shape);
  assert.deepEqual(frame(1,5,true),frame(0,5));
  assert.deepEqual(frame(1,55,true),frame(1,5));
  for(const t of [15,45]){
   const shot=frame(1,t,true)[0];
   assert.equal(shot.ends.length,1);
   assert.ok(shot.directions.length>=2);
   const ends=[shot.ends[0],shot.directions.at(-1)[1]];
   assert.ok(ends.flat().every(p=>Number.isFinite(p)&&p>0&&p<242));
   assert.equal(shot.labels[0][0],'当前位置');assert.equal(shot.labels[0][3],1);
  }
  for(const shot of frame(1,16,true,28))assert.equal(shot.labels[0][3],1);
  assert.deepEqual(frame(1,22,true,8).slice(4),frame(1,26,true,4));
 }
});
