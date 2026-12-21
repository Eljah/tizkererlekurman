const $=id=>document.getElementById(id),num=x=>Math.round(x).toLocaleString('ru-RU'),names={now:'Тоннель',old:'Хлебозаводская',none:'Без переходов'},modes=['now','old','none'];
const map=L.map('map',{preferCanvas:true,minZoom:0,maxZoom:19}).setView([55.824,48.96],12);
L.tileLayer('https://tile.openstreetmap.org/{z}/{x}/{y}.png',{minZoom:0,maxZoom:19,attribution:'© OpenStreetMap contributors'}).addTo(map);
let meta,manifest,selected=null,hit=L.layerGroup().addTo(map),diffIndex=new Map(),tip=null;
const ROOT=30,FOREST=20000,ENTRIES=20100,DELTA=20200,SELECTED=20300;
const panes={forest:350,delta:360,trees:380,entries:410,selected:415,hit:420};
for(const [name,z] of Object.entries(panes)){map.createPane('urman-'+name);map.getPane('urman-'+name).style.zIndex=z;}
const BLANK='data:image/png;base64,iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAACklEQVQIHWP4DwABAQEAG7buVgAAAABJRU5ErkJggg==';
let coverage={},packs=new Map(),cacheBytes=0;
function unpack(buffer){
 const v=new DataView(buffer);let p=0;const int=()=>{if(p+4>v.byteLength)throw Error('Повреждённый пакет');const n=v.getUint32(p);p+=4;return n};
 if(int()!==0x55525431)throw Error('Неверный формат тайлов');const nr=int(),nf=int(),refs=new Map(),frames=[];
 for(let i=0;i<nr;i++){const tile=int(),option=int(),frame=int();refs.set(tile*65536+option,frame)}
 for(let i=0;i<nf;i++){const len=int();if(p+len>v.byteLength)throw Error('Повреждённый PNG');frames.push(new Uint8Array(buffer,p,len));p+=len}
 if(p!==v.byteLength)throw Error('Лишние данные в пакете');return {refs,frames,bytes:buffer.byteLength};
}
async function getPack(z,bx,by){
 const key=z+'/'+bx+'-'+by;if(!coverage[z]?.has(bx+'-'+by))return null;
 if(packs.has(key)){const item=packs.get(key);packs.delete(key);packs.set(key,item);return item.promise}
 const item={bytes:0};item.promise=fetch('tiles/z'+z+'/'+bx+'-'+by+'.bin?v='+encodeURIComponent(meta.release)).then(async r=>{if(!r.ok)throw Error('Тайл '+key+': '+r.status);const data=unpack(await r.arrayBuffer());item.bytes=data.bytes;cacheBytes+=data.bytes;for(const [old,o] of packs){if(cacheBytes<=64*1024*1024)break;if(old===key||!o.bytes)continue;packs.delete(old);cacheBytes-=o.bytes}return data}).catch(e=>{packs.delete(key);throw e});packs.set(key,item);return item.promise;
}
const Raster=L.GridLayer.extend({
 initialize(name){L.GridLayer.prototype.initialize.call(this,{pane:'urman-'+name,tileSize:256,minZoom:0,maxZoom:19,noWrap:true,keepBuffer:1,updateWhenIdle:true});this.option=-1;this.on('tileunload',e=>{e.tile._cancel=true;if(e.tile._url)URL.revokeObjectURL(e.tile._url)})},
 setOption(option,enabled){const changed=this.option!==option;this.option=option;if(enabled&&option>=0){if(!map.hasLayer(this))this.addTo(map);else if(changed)this.redraw()}else if(map.hasLayer(this))map.removeLayer(this)},
 createTile(coords,done){const im=document.createElement('img');im.alt='';im.setAttribute('aria-hidden','true');const option=this.option,z=coords.z,x=coords.x,y=coords.y,b=meta.block;
  const finish=()=>{if(!im._cancel)done(null,im)};
  getPack(z,Math.floor(x/b),Math.floor(y/b)).then(pack=>{if(im._cancel)return;const f=pack?.refs.get(((y%b)*b+x%b)*65536+option);if(f===undefined){im.style.visibility='hidden';finish();return}const bytes=pack.frames[f];if(!bytes)throw Error('PNG не найден в пакете');im._url=URL.createObjectURL(new Blob([bytes],{type:'image/png'}));im.onload=finish;im.onerror=()=>{if(!im._cancel)done(Error('Не удалось декодировать PNG'),im)};im.src=im._url}).catch(e=>{console.error(e);if(!im._cancel)done(e,im)});return im;
 }
});
const raster={};for(const name of ['forest','delta','trees','entries','selected'])raster[name]=new Raster(name);
const legend=L.control({position:'bottomright'});legend.onAdd=()=>{let d=L.DomUtil.create('div','legend');d.innerHTML='Вес входов<div class="bar"></div>Меньше → больше<br>Толщина синих линий — квартиры<div class="bar diff"></div>Потери / прирост к тоннелю';return d};legend.addTo(map);
function render(){
 if(!meta)return;const mode=$('mode').value,mi=modes.indexOf(mode),k=+$('limit').value-1,opt=mi*10+k,d=meta.modes[mode],info=manifest.scenarios[mode],w=info.weight[k],avg=w?Math.round(info.weightedDistance[k]/w):0;
 $('km').textContent=(k+1)+' км';$('stats').innerHTML='<strong>'+num(w)+'</strong>квартиро-эквивалентов в пределах '+(k+1)+' км<br>Средний путь: '+num(avg)+' м'+(mode==='now'?'':('<br>Изменение маршрута до 10 км: '+num(mode==='old'?manifest.changedOldWeight:manifest.changedNoneWeight)+' квартиро-эквивалентов'));
 $('compare').innerHTML=Object.entries(manifest.scenarios).map(([m,v])=>'<div><span>'+names[m]+'</span><b>'+num(v.weight[k])+' ('+(v.weight[k]-manifest.scenarios.now.weight[k]>=0?'+':'')+num(v.weight[k]-manifest.scenarios.now.weight[k])+')</b></div>').join('');
 raster.forest.setOption(FOREST+opt,$('forest').checked);raster.delta.setOption(DELTA+opt,$('delta').checked&&mi!==0);raster.trees.setOption(selected===null?opt:ROOT+selected*30+opt,$('trees').checked);
 raster.entries.setOption(ENTRIES+opt,$('entries').checked);raster.selected.setOption(selected===null?-1:SELECTED+selected*30+opt,$('entries').checked&&selected!==null);
 hit.clearLayers();let m=Math.max(1,...d.entries.map(p=>p[2+k]));if($('entries').checked)d.entries.forEach((p,i)=>{let w=p[2+k];if(w<=0)return;L.circleMarker([p[1],p[0]],{pane:'urman-hit',radius:Math.max(8,4+8*Math.sqrt(w/m)),stroke:false,fill:true,fillOpacity:0,interactive:true}).bindTooltip('Вход '+(i+1)+': '+num(w)+' квартир').on('click',()=>{selected=selected===i?null:i;render()}).addTo(hit)});
 $('selection').textContent=selected===null?'Все входы':('Вход '+(selected+1)+': '+num(d.entries[selected][2+k])+' квартир');
 diffIndex=new Map();if($('delta').checked&&mi!==0){for(const a of meta.modes.now.cells)diffIndex.set(a[0]+','+a[1],-a[2+k]);for(const a of d.cells){const key=a[0]+','+a[1];diffIndex.set(key,(diffIndex.get(key)||0)+a[2+k])}}
 if(tip){map.removeLayer(tip);tip=null;}
}
map.on('mousemove',e=>{if(!meta||!diffIndex.size)return;const x=Math.floor((e.latlng.lng-49.1)/manifest.lonStep),y=Math.floor((e.latlng.lat-55.8)/manifest.latStep),d=diffIndex.get(x+','+y)||0;if(Math.abs(d)<.01){if(tip){map.removeLayer(tip);tip=null}return}if(!tip)tip=L.tooltip({direction:'top',opacity:.9}).addTo(map);tip.setLatLng(e.latlng).setContent((d>0?'+':'')+num(d)+' квартир')});
$('mode').onchange=()=>{selected=null;render()};$('reset').onclick=()=>{selected=null;render()};for(const id of ['limit','forest','trees','entries','delta'])$(id).oninput=render;
(async()=>{try{const r=await fetch('tiles/metadata.json?v=tile-v1',{cache:'no-store'});if(!r.ok)throw Error('Набор статических тайлов не опубликован: '+r.status);meta=await r.json();if(meta.format!=='URT1'||meta.maxZoom!==19||meta.minZoom!==0)throw Error('Неполный набор тайлов');manifest=meta.calculation;for(const [z,ids] of Object.entries(meta.coverage))coverage[z]=new Set(ids);const b=meta.forestBounds;map.fitBounds([[b[1],b[0]],[b[3],b[2]]].map(p=>L.latLng(p)),{padding:[60,60]});$('source').textContent='OSM: '+manifest.osmTimestamp+' · расчёт: '+manifest.yomgaqCommit+' · '+num(meta.pngCount)+' уникальных статических PNG; z0–19 · отдельные деревья входов. Сопоставлено с codificator: '+num(manifest.codificatorMatched)+' домов.';render()}catch(e){$('stats').textContent='Ошибка: '+e.message;console.error(e)}})();