document.addEventListener('alpine:init', () => {
  const api = '/api/admin/tts';
  const voices = api + '/voices';
  function json(method, value) {
    return {method, headers: {'Content-Type': 'application/json'}, body: JSON.stringify(value)};
  }
  async function request(url, options, audio = false) {
    const response = await fetch(url, {cache: 'no-store', ...options});
    if (response.status === 401) {
      location.assign('/login');
      throw Error('请重新登录管理台');
    }
    if (!response.ok) {
      const detail = await response.json().catch(() => ({}));
      throw Error(detail.error || detail.message || '请求失败（' + response.status + '）');
    }
    if (audio) return response.blob();
    if (response.status !== 204) return response.json();
  }
  async function operation(page, work) {
    if (page.busy) return;
    page.busy = true;
    page.notice = '';
    page.error = '';
    try { await work(); }
    catch (error) { page.error = error.message; }
    finally { page.busy = false; }
  }

  Alpine.data('voiceLibrary', () => ({
    entries: [], mode: 'import', loaded: false, busy: false, error: '', notice: '',
    editing: '', reference: '', preview: '', audioUrl: '', cloud: null, search: '', filter: 'visible',
    cacheUsage: null, cacheBusy: false, cacheError: '',
    async init() { await Promise.all([operation(this, () => this.reload()), this.refreshCache()]); },
    sizeLabel(bytes) {
      const units = ['B', 'KiB', 'MiB', 'GiB', 'TiB'];
      let unit = 0;
      while (bytes >= 1024 && unit < units.length-1) { bytes /= 1024; unit++; }
      return bytes.toLocaleString('zh-CN', {maximumFractionDigits: 2}) + ' ' + units[unit];
    },
    async refreshCache(method='GET') {
      if (this.cacheBusy) return;
      this.cacheBusy=true; this.cacheError='';
      try { this.cacheUsage=await request(api+'/cache', {method}); }
      catch (error) { this.cacheError=error.message; }
      finally { this.cacheBusy=false; }
    },
    clearCache() {
      if (window.confirm('清空所有账号的配音缓存？以后使用这些录音时需要重新合成。')) return this.refreshCache('DELETE');
    },
    async reload() { this.entries = await request(voices); this.loaded = true; },
    async upload(form) {
      await operation(this, async () => {
        const body = new FormData(form);
        if (this.mode === 'clone') {
          body.set('provider', 'qwen3-tts');
          if (body.get('file').name.toLowerCase().endsWith('.pt')) throw Error('克隆音色需要参考录音。');
        }
        const entry = await request(voices, {method: 'POST', body});
        form.reset();
        this.mode = 'import';
        await this.reload();
        this.notice = '已保存音色「' + entry.name + '」。';
      });
    },
    fileUrl(v, preview = false) {
      return voices + '/file?' + new URLSearchParams({preset: v.preset, preview});
    },
    stopPreview() {
      this.preview = '';
      if (this.audioUrl.startsWith('blob:')) URL.revokeObjectURL(this.audioUrl);
      this.audioUrl = '';
    },
    destroy() { this.stopPreview(); },
    async listen(v) {
      await operation(this, async () => {
        this.stopPreview();
        await this.$nextTick();
        if (v.kind === 'pt') {
          this.notice = '正在生成试听…';
          try {
            const wav = await request(voices + '/sample?' + new URLSearchParams({preset: v.preset}), {method: 'POST'}, true);
            this.audioUrl = URL.createObjectURL(wav);
          } finally { this.notice = ''; }
        } else {
          this.audioUrl = this.fileUrl(v, true);
        }
        this.preview = v.preset;
      });
    },
    async saveReference(v) {
      await operation(this, async () => {
        await request(voices + '/reference', json('PUT', {preset: v.preset, referenceText: this.reference}));
        this.editing = '';
        await this.reload();
        this.notice = '参考原文已保存。';
      });
    },
    async remove(v) {
      if (!window.confirm('删除音色「' + v.name + '」？')) return;
      await operation(this, async () => {
        await request(voices + '?' + new URLSearchParams({preset: v.preset}), {method: 'DELETE'});
        if (this.preview === v.preset) this.stopPreview();
        if (this.editing === v.preset) this.editing = '';
        await this.reload();
        this.notice = '音色已删除。';
      });
    },
    filtered() {
      const term = this.search.trim().toLowerCase();
      return (this.cloud?.voices || []).filter(v => (this.filter === 'all' || (this.filter === 'hidden') === v.hidden)
        && (v.name + ' ' + v.id).toLowerCase().includes(term));
    },
    async loadCloud(refresh = false) {
      await operation(this, async () => {
        this.cloud = await request(voices + (refresh ? '/cloud/refresh' : '/cloud'), {method: refresh ? 'POST' : 'GET'});
      });
    },
    async toggleCloud(v) {
      await operation(this, async () => {
        this.cloud = await request(voices + '/cloud', json('PATCH', {ids: [v.id], hidden: !v.hidden}));
        this.notice = '火山音色显示设置已保存。';
      });
    }
  }));
});
