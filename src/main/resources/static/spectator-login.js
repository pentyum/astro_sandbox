const form=document.getElementById('spectator-form');
form.addEventListener('submit',async event=>{
 event.preventDefault();
 const button=form.querySelector('button'),error=document.getElementById('spectator-error');
 button.disabled=true;error.textContent='';
 try{
  const response=await fetch('/api/spectator/session',{
   method:'POST',headers:{'Content-Type':'application/json'},
   body:JSON.stringify({password:form.elements.password.value,next:new URLSearchParams(location.search).get('next')})
  });
  const result=await response.json();
  if(!response.ok)throw Error(result.error||'观众登录失败');
  form.reset();location.replace(result.next);
 }catch(e){error.textContent=e.message;}finally{button.disabled=false;}
});
fetch('/api/observe/endpoint',{cache:'no-store'}).then(r=>r.ok?r.json():{}).then(config=>{
 if(config.adminLoginAvailable)document.getElementById('admin-entry').hidden=false;
}).catch(()=>{});
