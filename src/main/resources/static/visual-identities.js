document.addEventListener('alpine:init',()=>Alpine.data('portraitManager',()=>({
  active:'default', models:[], groups:[], id:'', label:'', busy:false, notice:'', revision:0,
  async init(){try{await this.load();}catch(e){this.notice=e.message;}},
  async api(path='',options={}){
    const res=await fetch('/api/admin/visual-identities'+path,{...options,credentials:'same-origin',cache:'no-store'});
    if(!res.ok)throw Error((await res.json().catch(()=>null))?.error || '请求失败 '+res.status);
    if(!options.method)return res.json();
  },
  async load(){const catalog=await this.api();this.groups=catalog.groups;this.models=catalog.models;},
  editable(model){return this.groups.find(g=>g.id===this.active)?.models.includes(model);},
  source(model){return this.editable(model)?this.active:this.groups.find(g=>g.id==='default')?.models.includes(model)?'default':null;},
  url(model){return '/api/admin/visual-identities/'+this.active+'/'+model+'?v='+this.revision;},
  async change(action){
    if(this.busy)return;
    this.busy=true;
    try{await action();await this.load();this.revision++;this.notice='已保存';}
    catch(e){this.notice=e.message;}
    finally{this.busy=false;}
  },
  createGroup(){
    return this.change(async()=>{
      await this.api('/groups',{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify({id:this.id,label:this.label})});
      this.active=this.id;this.id='';this.label='';this.$refs.create.close();
    });
  },
  remove(model){
    if(confirm('恢复 '+model+' 的默认立绘？'))return this.change(()=>this.api('/'+this.active+'/'+model,{method:'DELETE'}));
  },
  upload(model,event){
    const file=event.target.files[0],group=this.active;event.target.value='';if(!file)return;
    return this.change(async()=>{
      if(!['image/png','image/webp','image/jpeg'].includes(file.type)||file.size>16*1024*1024)throw Error('请选择 16 MiB 以内的 PNG、WebP 或 JPEG');
      const image=await createImageBitmap(file);
      let png;
      try{
        if(image.width*image.height>20000000)throw Error('立绘不能超过 2000 万像素');
        const canvas=document.createElement('canvas');canvas.width=image.width;canvas.height=image.height;
        canvas.getContext('2d').drawImage(image,0,0);png=await new Promise(done=>canvas.toBlob(done,'image/png'));
      }finally{image.close();}
      if(!png || png.size>8000000)throw Error('转换后的 PNG 须在 8 MB 以内，请缩小图片');
      await this.api('/'+group+'/'+model,{method:'PUT',headers:{'Content-Type':'image/png'},body:png});
    });
  }
})));
