package com.iwankurnia.files.feature.network.sendtopc

import java.security.MessageDigest
import java.util.Base64

/**
 * The page the PC's browser gets: one self-contained HTML file, no external fonts or scripts.
 * Names from the phone only ever reach the page through textContent, never as HTML. The script is
 * allowed by its hash in the Content-Security-Policy.
 */
object WebPage {
    private const val STYLE = """
:root{color-scheme:light dark;--bg:#FBF8F6;--card:#F3EEEB;--chip:#ECE6E2;--tx:#1C1B1C;--mu:#5F5A5C;--ac:#9A4F24;--on:#fff;--co:#FFDBC9;--onco:#331200;--err:#BA1A1A;--line:#D8D0CB}
@media (prefers-color-scheme:dark){:root{--bg:#101314;--card:#1a1d1f;--chip:#24282b;--tx:#eef0f1;--mu:#a9b0b5;--ac:#ffb68a;--on:#3a1d0b;--co:#5a3420;--onco:#ffdcc6;--err:#ffb4ab;--line:#3a3e42}}
*{box-sizing:border-box}
html,body{margin:0;background:var(--bg);color:var(--tx);font:16px/1.45 system-ui,-apple-system,"Segoe UI",Roboto,Ubuntu,sans-serif}
main{max-width:880px;margin:0 auto;padding:32px 20px 80px}
h1{font-size:40px;line-height:1.05;margin:0 0 6px;letter-spacing:-1px;font-weight:800}
p{margin:0}
.mu{color:var(--mu)}
.card{background:var(--card);border-radius:24px;padding:22px}
.stack{display:flex;flex-direction:column;gap:16px}
.row{display:flex;align-items:center;gap:12px}
.pill{border:0;border-radius:999px;height:44px;padding:0 18px;font:inherit;font-weight:600;cursor:pointer;background:var(--chip);color:var(--tx)}
.pill.ac{background:var(--ac);color:var(--on)}
.pill:focus-visible,.digit:focus-visible,a:focus-visible,.item:focus-visible{outline:3px solid var(--ac);outline-offset:2px}
a{color:var(--ac)}
.digits{display:flex;gap:10px}
.digit{width:56px;height:68px;border-radius:18px;border:2px solid var(--line);background:var(--bg);color:var(--tx);text-align:center;font:600 30px ui-monospace,Menlo,Consolas,monospace}
.err{color:var(--err)}
header{display:flex;align-items:flex-end;justify-content:space-between;gap:16px;margin-bottom:18px}
nav{display:flex;flex-wrap:wrap;align-items:center;gap:4px;margin:4px 0 14px}
nav button{border:0;background:none;color:var(--ac);font:inherit;font-weight:600;padding:6px 8px;border-radius:12px;cursor:pointer}
nav button[aria-current]{color:var(--tx);cursor:default}
nav span{color:var(--mu)}
#drop{border:2px dashed var(--line);border-radius:24px;padding:22px;text-align:center;transition:background .15s}
#drop.over{background:var(--co);color:var(--onco);border-color:var(--ac)}
ul{list-style:none;margin:0;padding:0;display:flex;flex-direction:column;gap:2px}
.item{display:flex;align-items:center;gap:14px;width:100%;border:0;background:var(--card);color:var(--tx);font:inherit;text-align:left;padding:12px 16px;border-radius:6px;cursor:pointer;min-height:56px}
li:first-child .item{border-radius:20px 20px 6px 6px}
li:last-child .item{border-radius:6px 6px 20px 20px}
li:only-child .item{border-radius:20px}
.item:hover{filter:brightness(.97)}
.ic{width:40px;height:40px;border-radius:12px;background:var(--chip);display:flex;align-items:center;justify-content:center;flex:none;font-size:12px;font-weight:700;color:var(--mu)}
.ic.dir{background:var(--co);color:var(--onco)}
.nm{flex:1;min-width:0;overflow:hidden;text-overflow:ellipsis;white-space:nowrap;font-weight:600}
.meta{color:var(--mu);font-size:14px;white-space:nowrap;font-variant-numeric:tabular-nums}
.bars{display:flex;flex-direction:column;gap:10px;margin:14px 0}
.bar{background:var(--card);border-radius:18px;padding:12px 16px}
.track{height:6px;border-radius:3px;background:var(--chip);overflow:hidden;margin-top:8px}
.fill{height:100%;width:0;background:var(--ac);border-radius:3px;transition:width .2s}
[hidden]{display:none!important}
"""

    private const val BODY = """
<main>
<section id="pair" class="stack" hidden>
 <div><h1 class="phone">Files</h1><p class="mu">Type the 4-digit code shown on the phone.</p></div>
 <form id="pairForm" class="card stack" autocomplete="off">
  <div class="digits" role="group" aria-label="Pairing code">
   <input class="digit" inputmode="numeric" maxlength="1" aria-label="Digit 1">
   <input class="digit" inputmode="numeric" maxlength="1" aria-label="Digit 2">
   <input class="digit" inputmode="numeric" maxlength="1" aria-label="Digit 3">
   <input class="digit" inputmode="numeric" maxlength="1" aria-label="Digit 4">
  </div>
  <p id="pairMsg" class="mu" role="status">The code is on the Send to PC screen.</p>
  <div><button class="pill ac" type="submit">Connect</button></div>
 </form>
</section>
<section id="wait" class="stack" hidden>
 <div><h1 class="phone">Files</h1><p class="mu" role="status">Waiting for an OK on the phone…</p></div>
</section>
<section id="stop" class="stack" hidden>
 <div><h1 class="phone">Files</h1><p id="stopMsg" role="status"></p></div>
 <div><button id="again" class="pill" type="button">Try again</button></div>
</section>
<section id="files" hidden>
 <header><div><h1 class="phone">Files</h1><p class="mu">Click a file to download it. Drop files here to send them to the phone.</p></div>
 <a href="#" id="logout">Disconnect</a></header>
 <nav id="crumbs" aria-label="Folders"></nav>
 <div id="drop"><p><strong>Drop files here</strong> <span class="mu">or</span> <button id="pick" class="pill" type="button">Choose files</button></p>
  <p id="where" class="mu"></p><input id="picker" type="file" multiple hidden></div>
 <div id="bars" class="bars" aria-live="polite"></div>
 <p id="listMsg" class="mu" role="status"></p>
 <ul id="list"></ul>
</section>
</main>
"""

    private const val SCRIPT = """
(function(){
'use strict';
var cwd='/',phone='Files',polling=null;
function $(s){return document.querySelector(s);}
function show(id){['pair','wait','stop','files'].forEach(function(s){$('#'+s).hidden=(s!==id);});
 if(id==='pair'){var d=document.querySelectorAll('.digit');d.forEach(function(x){x.value='';});d[0].focus();}}
function setPhone(n){phone=n||'Files';document.title='Files on '+phone;document.querySelectorAll('.phone').forEach(function(h){h.textContent='Files on '+phone;});}
function size(b){if(b<1000)return b+' B';var u=['KB','MB','GB','TB'],i=-1;do{b/=1000;i++;}while(b>=1000&&i<3);return (b<10?b.toFixed(1):Math.round(b))+' '+u[i];}
function when(ms){if(!ms)return '';var d=new Date(ms);return d.toLocaleDateString('en-GB',{day:'numeric',month:'short',year:'numeric'});}
function ext(n){var i=n.lastIndexOf('.');return i>0?n.slice(i+1,i+5).toUpperCase():'FILE';}
function api(url,opt){opt=opt||{};opt.credentials='same-origin';opt.headers=Object.assign({'X-Files':'1'},opt.headers||{});
 return fetch(url,opt).then(function(r){if(r.status===401){stopped('The phone disconnected this browser. Type the code again to reconnect.');throw new Error('401');}return r;});}
function stopped(msg){$('#stopMsg').textContent=msg;show('stop');}
function state(){fetch('/api/state',{credentials:'same-origin',headers:{'X-Files':'1'}}).then(function(r){return r.json();}).then(function(s){
 setPhone(s.phone);clearTimeout(polling);
 if(s.status==='ok'){show('files');load(cwd);}
 else if(s.status==='waiting'){show('wait');polling=setTimeout(state,1500);}
 else if(s.status==='blocked'){stopped('The phone said no. Ask the phone’s owner, then start again there.');}
 else if(s.status==='locked'){stopped('Too many wrong codes. On the phone, stop Send to PC and start it again for a new code.');}
 else{show('pair');}
}).catch(function(){stopped('Can’t reach the phone. Check it’s still on the Send to PC screen and on the same Wi-Fi.');});}
var digits=document.querySelectorAll('.digit');
digits.forEach(function(d,i){
 d.addEventListener('input',function(){d.value=d.value.replace(/\D/g,'').slice(-1);if(d.value&&i<3)digits[i+1].focus();if(code().length===4)pair();});
 d.addEventListener('keydown',function(e){if(e.key==='Backspace'&&!d.value&&i>0){digits[i-1].focus();}});
 d.addEventListener('paste',function(e){var t=(e.clipboardData||window.clipboardData).getData('text').replace(/\D/g,'').slice(0,4);if(t.length){e.preventDefault();t.split('').forEach(function(c,j){digits[j].value=c;});if(t.length===4)pair();else digits[t.length].focus();}});
});
function code(){var c='';digits.forEach(function(d){c+=d.value;});return c;}
$('#pairForm').addEventListener('submit',function(e){e.preventDefault();pair();});
function pair(){var c=code();if(c.length!==4){$('#pairMsg').textContent='Type all four digits.';return;}
 fetch('/api/pair',{method:'POST',credentials:'same-origin',headers:{'X-Files':'1','Content-Type':'application/json'},body:JSON.stringify({code:c})})
 .then(function(r){return r.json();}).then(function(s){
  if(s.status==='wrong'){$('#pairMsg').textContent='That isn’t the code. '+s.triesLeft+(s.triesLeft===1?' try':' tries')+' left.';$('#pairMsg').className='err';show('pair');}
  else state();
 }).catch(function(){$('#pairMsg').textContent='Can’t reach the phone.';});}
$('#again').addEventListener('click',function(){state();});
$('#logout').addEventListener('click',function(e){e.preventDefault();fetch('/api/logout',{method:'POST',credentials:'same-origin',headers:{'X-Files':'1'}}).finally(function(){stopped('Disconnected. Type the code again to reconnect.');});});
function load(path){api('/api/list?path='+encodeURIComponent(path)).then(function(r){
 if(!r.ok)throw new Error('list');return r.json();}).then(function(d){cwd=d.path;crumbs(d.crumbs);list(d.items);
 $('#where').textContent='They go to '+(d.uploadTo||'this folder')+'.';
}).catch(function(e){if(e.message!=='401'){$('#listMsg').textContent='Can’t open that folder.';}});}
function crumbs(cs){var n=$('#crumbs');n.textContent='';cs.forEach(function(c,i){
 if(i>0){var s=document.createElement('span');s.textContent='›';s.setAttribute('aria-hidden','true');n.appendChild(s);}
 var b=document.createElement('button');b.type='button';b.textContent=c.name;
 if(i===cs.length-1)b.setAttribute('aria-current','page');else b.addEventListener('click',function(){load(c.path);});n.appendChild(b);});}
function list(items){var ul=$('#list');ul.textContent='';$('#listMsg').textContent=items.length?'':'Nothing in this folder yet.';
 items.forEach(function(it){var li=document.createElement('li');var b=document.createElement('button');b.type='button';b.className='item';
  var ic=document.createElement('span');ic.className='ic'+(it.dir?' dir':'');ic.textContent=it.dir?'DIR':ext(it.name);ic.setAttribute('aria-hidden','true');
  var nm=document.createElement('span');nm.className='nm';nm.textContent=it.name;
  var meta=document.createElement('span');meta.className='meta';meta.textContent=it.dir?when(it.modified):size(it.size)+' · '+when(it.modified);
  b.appendChild(ic);b.appendChild(nm);b.appendChild(meta);
  b.setAttribute('aria-label',(it.dir?'Folder ':'Download ')+it.name);
  b.addEventListener('click',function(){if(it.dir)load(it.path);else download(it);});
  li.appendChild(b);ul.appendChild(li);});}
function bar(label){var w=document.createElement('div');w.className='bar';var t=document.createElement('div');t.className='row';
 var l=document.createElement('span');l.className='nm';l.textContent=label;var p=document.createElement('span');p.className='meta';p.textContent='0%';
 t.appendChild(l);t.appendChild(p);var tr=document.createElement('div');tr.className='track';var f=document.createElement('div');f.className='fill';tr.appendChild(f);
 w.appendChild(t);w.appendChild(tr);$('#bars').appendChild(w);
 return{set:function(x){var pc=Math.round(x*100);f.style.width=pc+'%';p.textContent=pc+'%';},
  done:function(msg,bad){p.textContent=msg;if(bad)p.className='meta err';f.style.width='100%';setTimeout(function(){w.remove();},bad?8000:2500);}};}
var BIG=200*1000*1000;
function download(it){var url='/api/download?path='+encodeURIComponent(it.path);
 if(it.size>BIG){var a=document.createElement('a');a.href=url;a.download=it.name;document.body.appendChild(a);a.click();a.remove();return;}
 var b=bar('Downloading '+it.name);var x=new XMLHttpRequest();x.open('GET',url);x.responseType='blob';x.setRequestHeader('X-Files','1');
 x.onprogress=function(e){if(e.lengthComputable)b.set(e.loaded/e.total);};
 x.onload=function(){if(x.status!==200){b.done(x.status===401?'Disconnected':'Failed',true);return;}
  var u=URL.createObjectURL(x.response);var a=document.createElement('a');a.href=u;a.download=it.name;document.body.appendChild(a);a.click();a.remove();
  setTimeout(function(){URL.revokeObjectURL(u);},60000);b.done('Done');};
 x.onerror=function(){b.done('Failed',true);};x.send();}
var queue=[],busy=false;
function send(files){var list=[];for(var i=0;i<files.length;i++)list.push(files[i]);if(!list.length)return;
 var dir=cwd;list.forEach(function(f,i){queue.push({file:f,dir:dir,index:i+1,count:list.length});});pump();}
function pump(){if(busy||!queue.length)return;busy=true;var j=queue.shift();var b=bar('Sending '+j.file.name);
 var x=new XMLHttpRequest();
 x.open('PUT','/api/upload?dir='+encodeURIComponent(j.dir)+'&name='+encodeURIComponent(j.file.name)+'&index='+j.index+'&count='+j.count);
 x.setRequestHeader('X-Files','1');x.setRequestHeader('Content-Type','application/octet-stream');
 x.upload.onprogress=function(e){if(e.lengthComputable)b.set(e.loaded/e.total);};
 x.onload=function(){var ok=x.status===200||x.status===201;var msg='Failed';
  try{var r=JSON.parse(x.responseText);if(ok)msg=r.name!==j.file.name?'Saved as '+r.name:'Done';else if(r.error)msg=r.error;}catch(_){}
  b.done(ok?msg:msg,!ok);busy=false;if(ok&&j.dir===cwd)load(cwd);if(x.status===401){stopped('The phone disconnected this browser.');queue=[];return;}pump();};
 x.onerror=function(){b.done('Failed',true);busy=false;pump();};x.send(j.file);}
var drop=$('#drop');
['dragenter','dragover'].forEach(function(t){document.addEventListener(t,function(e){e.preventDefault();drop.classList.add('over');});});
['dragleave','drop'].forEach(function(t){document.addEventListener(t,function(e){e.preventDefault();if(t==='drop'||e.target===document.documentElement)drop.classList.remove('over');});});
document.addEventListener('drop',function(e){var dt=e.dataTransfer;if(!dt)return;var files=[],skipped=0;
 if(dt.items&&dt.items.length){for(var i=0;i<dt.items.length;i++){var it=dt.items[i];if(it.kind!=='file')continue;
  var en=it.webkitGetAsEntry?it.webkitGetAsEntry():null;if(en&&en.isDirectory){skipped++;continue;}var f=it.getAsFile();if(f)files.push(f);}}
 else{for(var k=0;k<dt.files.length;k++)files.push(dt.files[k]);}
 if(skipped)$('#listMsg').textContent='Folders can’t be sent yet: open the folder and drop the files inside it.';
 send(files);});
$('#pick').addEventListener('click',function(){$('#picker').click();});
$('#picker').addEventListener('change',function(){send(this.files);this.value='';});
state();
})();
"""

    val scriptHash: String by lazy {
        "'sha256-" + Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-256").digest(SCRIPT.toByteArray(Charsets.UTF_8))) + "'"
    }

    val html: String by lazy {
        "<!doctype html><html lang=\"en-GB\"><head><meta charset=\"utf-8\">" +
            "<meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">" +
            "<meta name=\"referrer\" content=\"no-referrer\"><title>Files</title><style>" + STYLE + "</style></head><body>" +
            BODY + "<script>" + SCRIPT + "</script></body></html>"
    }

    /** Only this page's own script runs; nothing loads from elsewhere. */
    val contentSecurityPolicy: String by lazy {
        "default-src 'none'; script-src $scriptHash; style-src 'unsafe-inline'; connect-src 'self'; img-src 'self' data: blob:; " +
            "base-uri 'none'; form-action 'none'; frame-ancestors 'none'"
    }
}
