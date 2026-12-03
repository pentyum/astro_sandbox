// Shared target details for the sky, administrator and replay pages.
(()=>{
 const hud=document.querySelector('[data-target-hud]');
 if(hud){
  hud.className='target-hud measurement-card';hud.setAttribute('aria-label','选中天体的信息');
  hud.setAttribute('x-cloak','');hud.setAttribute('x-show','hudName');
  hud.innerHTML='<strong x-text="hudName"></strong>'+['hudReadings','hudExtras'].map(key=>
   '<dl x-show="'+key+'.length"><template x-for="item in '+key+'" :key="item[0]"><div><dt x-text="item[0]"></dt><dd x-text="item[1]"></dd></div></template></dl>'
  ).join('')+'<small x-show="hudNote" x-text="hudNote"></small>';
 }
})();
