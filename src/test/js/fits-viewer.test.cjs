const {test}=require('node:test');
const assert=require('node:assert/strict');
const fs=require('node:fs');
const vm=require('node:vm');
const path=require('node:path');

test('FITS viewer decodes big-endian calibrated data and co-registered DQ with block padding',()=>{
 const context=vm.createContext({TextDecoder,HTMLElement:class {},customElements:{define(){}}});
 vm.runInContext(fs.readFileSync(path.resolve(__dirname,'../../main/resources/static/fits-viewer.js'),'utf8'),context);
 const n=2048,block=2880,ext=block+Math.ceil(n*n*4/block)*block;
 const data=new ArrayBuffer(ext+block+Math.ceil(n*n/block)*block);
 function header(offset,cards){
  const text=Object.entries(cards).map(([k,v])=>(k.padEnd(8)+'= '+v).padEnd(80)).join('')+'END'.padEnd(80);
  new Uint8Array(data,offset,block).set(Buffer.from(text.padEnd(block)));
 }
 header(0,{SIMPLE:'T',BITPIX:-32,NAXIS:2,NAXIS1:n,NAXIS2:n,BUNIT:"'Jy'"});
 header(ext,{XTENSION:"'IMAGE   '",BITPIX:8,NAXIS:2,NAXIS1:n,NAXIS2:n,EXTNAME:"'DQ'"});
 const view=new DataView(data);
 view.setFloat32(block,-.25);
 view.setFloat32(block+4,100);
 view.setFloat32(block+4*(n*n-1),.5);
 view.setUint8(ext+block+1,1);
 const {mask,pixels,peak}=context.readObservationImage(data);
 assert.equal(pixels[0],-.25);
 assert.equal(pixels.at(-1),.5);
 assert.equal(mask[1],1);
 assert.equal(peak,.5);
 assert.throws(()=>context.readObservationImage(data.slice(0,ext+block)),/掩码/);
});

test('live image frames use the spectator route without Agent credentials or source rows',()=>{
 const scripts=path.resolve(__dirname,'../../main/resources/static');
 const context=vm.createContext({});
 for(const file of ['sky-clock.js','observer.js'])vm.runInContext(fs.readFileSync(path.join(scripts,file),'utf8'),context);
 const obs=context.observerSky();
 obs.following='member';
 obs.imageFrame={step:4,image:{sha256:'test'}};
 const request=obs.imageRequest();
 assert.equal(request.url,'/api/watch/runs/member/images/4');
 assert.equal(request.headers,undefined);
 assert.equal(request.sha256,'test');
});
