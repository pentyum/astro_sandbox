window.addEventListener('pageshow',event=>{if(event.persisted)location.reload();});
document.addEventListener('alpine:init',()=>{
 async function request(path,method='GET',body){
  const r=await fetch('/api/'+path,{method,cache:'no-store',headers:body?{'Content-Type':'application/json'}:{},body:body?JSON.stringify(body):undefined});
  if(r.status===401){location.replace('/login');throw Error('请登录');}
  const text=await r.text();const result=text?JSON.parse(text):null;
  if(!r.ok)throw Error(result?.error||'请求失败');return result;
 }
 Alpine.data('accountPage',()=>({
  user:null,keys:[],name:'',secret:'',invite:'',busy:false,error:'',
  async action(fn){if(this.busy)return;this.busy=true;this.error='';try{await fn();}catch(e){this.error=e.message;}finally{this.busy=false;}},
  async init(){await this.action(async()=>{this.user=await request('account/session');await this.reload();});},
  async reload(){this.keys=await request('account/keys');},
  async create(){await this.action(async()=>{await request('account/keys','POST',{name:this.name});this.name='';this.secret='';await this.reload();});},
  async reveal(k){await this.action(async()=>{this.secret=(await request('account/keys/'+k.id+'/secret','POST')).apiKey;});},
  async change(k,type){if(type==='delete'&&!confirm('删除「'+k.name+'」？使用这枚密钥的 Agent 将无法继续提交。'))return;
   await this.action(async()=>{await request('account/keys/'+k.id+(type==='default'?'/default':''),type==='default'?'PUT':'DELETE');this.secret='';await this.reload();});},
  async issue(){await this.action(async()=>{this.invite=(await request('admin/signup-invites','POST')).invite;});}
 }));
});
