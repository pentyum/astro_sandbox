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
