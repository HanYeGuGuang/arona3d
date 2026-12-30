// ARONA3D 站点 Worker
// 静态资源走 ASSETS；day.glb / night.glb 被切成 <25 MiB 的分片（见 build-deploy-assets.sh），
// 这里按 manifest 顺序拼接成一条流返回，绕开 Cloudflare 单文件 25 MiB 限制。
// 若以后启用 R2，只要给 wrangler.toml 加上 MODELS 绑定，就会优先走 R2。

const GLB_KEYS = new Set(['day.glb', 'night.glb']);
const PART_MANIFEST = '/glb-parts.json';

let partsCache = null;
async function loadParts(env) {
  if (partsCache) return partsCache;
  const res = await env.ASSETS.fetch(new Request('https://assets.internal' + PART_MANIFEST));
  if (!res.ok) return (partsCache = {});
  partsCache = await res.json();
  return partsCache;
}

function rangeOf(header) {
  const m = /^bytes=(\d+)-(\d*)$/.exec(header || '');
  if (!m) return null;
  const start = Number(m[1]);
  const end = m[2] === '' ? null : Number(m[2]);
  if (end !== null && end < start) return null;
  return { start, end };
}

/** 把多个静态分片按顺序拼成一条 ReadableStream（支持字节区间） */
function concatParts(env, origin, parts, startByte, endByte) {
  let index = 0;
  let offset = 0;
  let reader = null;
  let finished = false;
  return new ReadableStream({
    async pull(controller) {
      for (;;) {
        if (finished) {
          controller.close();
          return;
        }
        if (!reader) {
          if (index >= parts.length) {
            controller.close();
            return;
          }
          const res = await env.ASSETS.fetch(new Request(origin + '/' + parts[index]));
          if (!res.ok || !res.body) {
            controller.error(new Error(`分片缺失: ${parts[index]}`));
            return;
          }
          reader = res.body.getReader();
        }
        const { done, value } = await reader.read();
        if (done) {
          reader = null;
          index += 1;
          continue;
        }
        if (!value || value.byteLength === 0) continue;
        const chunkStart = offset;
        const chunkEnd = offset + value.byteLength - 1;
        offset += value.byteLength;
        if (chunkEnd < startByte) continue;
        if (endByte !== null && chunkStart > endByte) {
          finished = true;
          continue;
        }
        const from = Math.max(0, startByte - chunkStart);
        const to = endByte === null ? value.byteLength : Math.min(value.byteLength, endByte - chunkStart + 1);
        controller.enqueue(new Uint8Array(value.buffer, value.byteOffset + from, to - from));
        return;
      }
    },
  });
}

async function serveFromAssets(request, env, key) {
  const manifest = await loadParts(env);
  const parts = manifest[key];
  if (!parts || !parts.length) return new Response(`缺少 ${key} 的分片清单`, { status: 500 });

  const origin = new URL(request.url).origin;
  const range = rangeOf(request.headers.get('range'));
  const total = parts.reduce((n, p) => n + (p.bytes || 0), 0);
  const headers = new Headers({
    'content-type': 'model/gltf-binary',
    'cache-control': 'public, max-age=31536000, immutable',
    'accept-ranges': 'bytes',
    'x-arona-bytes': String(total),
  });

  if (range) {
    const end = range.end === null ? total - 1 : Math.min(range.end, total - 1);
    headers.set('content-range', `bytes ${range.start}-${end}/${total}`);
    headers.set('content-length', String(end - range.start + 1));
    return new Response(
      request.method === 'HEAD' ? null : concatParts(env, origin, parts.map((p) => p.path), range.start, end),
      { status: 206, headers }
    );
  }

  if (total > 0) headers.set('content-length', String(total));
  return new Response(
    request.method === 'HEAD' ? null : concatParts(env, origin, parts.map((p) => p.path), 0, null),
    { status: 200, headers }
  );
}

async function serveFromR2(request, env, key) {
  const range = rangeOf(request.headers.get('range'));
  const obj = range
    ? await env.MODELS.get(key, {
        range: { offset: range.start, length: range.end === null ? undefined : range.end - range.start + 1 },
      })
    : await env.MODELS.get(key);
  if (!obj) return null;
  const headers = new Headers();
  obj.writeHttpMetadata(headers);
  headers.set('content-type', 'model/gltf-binary');
  headers.set('cache-control', 'public, max-age=31536000, immutable');
  headers.set('etag', obj.httpEtag);
  headers.set('accept-ranges', 'bytes');
  if (obj.range && range) {
    const off = obj.range.offset ?? 0;
    const len = obj.range.length ?? obj.size - off;
    headers.set('content-range', `bytes ${off}-${off + len - 1}/${obj.size}`);
    headers.set('content-length', String(len));
    return new Response(request.method === 'HEAD' ? null : obj.body, { status: 206, headers });
  }
  headers.set('content-length', String(obj.size));
  return new Response(request.method === 'HEAD' ? null : obj.body, { status: 200, headers });
}


const ES_POLYFILL = `<script>(function(){
if(!Object.hasOwn){Object.hasOwn=function(o,k){return o!=null&&Object.prototype.hasOwnProperty.call(o,k);};}
if(!Array.prototype.at){Array.prototype.at=function(n){n=Math.trunc(n)||0;if(n<0)n+=this.length;return this[n];};}
if(!String.prototype.at){String.prototype.at=function(n){n=Math.trunc(n)||0;if(n<0)n+=this.length;return this[n];};}
if(!Object.fromEntries){Object.fromEntries=function(it){var o={};for(var i=0;i<it.length;i++){o[it[i][0]]=it[i][1];}return o;};}
if(!globalThis.structuredClone){globalThis.structuredClone=function(v){try{return JSON.parse(JSON.stringify(v));}catch(e){return v;}};}
if(!String.prototype.replaceAll){String.prototype.replaceAll=function(a,b){return this.split(a).join(b);};}
})();</script>`;


const DL_HUD = `<script>(function(){
function hud(){var h=document.getElementById('__dl');if(h)return h;h=document.createElement('div');h.id='__dl';h.style.cssText='position:fixed;left:50%;transform:translateX(-50%);bottom:24px;z-index:70;font:12px/1.6 Consolas,monospace;color:#9fe8ff;background:rgba(0,0,0,.45);padding:4px 10px;border-radius:6px;display:none';(document.body||document.documentElement).appendChild(h);return h;}
var of=window.fetch;
if(of&&!window.__dlPatched){
  window.__dlPatched=true;
  window.fetch=function(input,init){
    var url='';
    try{url=typeof input==='string'?input:(input&&input.url)||String(input);}catch(e){}
    return of.apply(this,arguments).then(function(res){
      if(!res||!res.body||!res.body.getReader||!/(day|night)\.glb/.test(url))return res;
      var total=parseInt(res.headers.get('content-length')||res.headers.get('x-arona-bytes')||'0',10)||0;
      var got=0,el=hud();el.style.display='block';
      function show(){el.textContent='场景资源 '+(got/1048576).toFixed(1)+' / '+(total?(total/1048576).toFixed(1)+' MB':'?')+'（'+(total?Math.round(got/total*100):0)+'%）';}
      show();
      var rd=res.body.getReader();
      function pump(c){return rd.read().then(function(r){
        if(r.done){if(total&&got>=total){el.textContent='场景资源已下载完成';setTimeout(function(){el.style.display='none';},2000);}c.close();return;}
        got+=r.value.byteLength;show();c.enqueue(r.value);return pump(c);
      }).catch(function(e){el.textContent='场景资源下载中断：'+e;c.error(e);});}
      var body=new ReadableStream({start:function(c){return pump(c);}});
      var headers=new Headers(res.headers);headers.delete('content-encoding');headers.delete('content-length');
      return new Response(body,{status:res.status,statusText:res.statusText,headers:headers});
    });
  };
}
})();</script>`;

function injectPolyfill(html) {
  const anchor = html.includes('</head>') ? '</head>' : '<head>';
  return html.replace(anchor, ES_POLYFILL + DL_HUD + anchor);
}

export default {
  async fetch(request, env) {
    const url = new URL(request.url);
    const key = decodeURIComponent(url.pathname).replace(/^\/+/, '');

    if (GLB_KEYS.has(key)) {
      if (request.method !== 'GET' && request.method !== 'HEAD') {
        return new Response('Method Not Allowed', { status: 405, headers: { allow: 'GET, HEAD' } });
      }
      try {
        if (env.MODELS) {
          const r2 = await serveFromR2(request, env, key);
          if (r2) return r2;
        }
        return await serveFromAssets(request, env, key);
      } catch (e) {
        return new Response(`场景加载失败: ${e.message}`, { status: 500 });
      }
    }

    const res = await env.ASSETS.fetch(request);
    if ((res.headers.get('content-type') || '').includes('text/html')) {
      // 注入 ES 兼容垫片：老安卓 WebView 缺 Object.hasOwn 等会整页静默卡在加载页
      const html = await injectPolyfill(await res.text());
      return new Response(html, {
        headers: {
          'content-type': 'text/html; charset=utf-8',
          'cache-control': 'no-cache',
        },
      });
    }
    return res;
  },
};
