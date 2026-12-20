import { fetchJson } from "./shared.js";

const el = (tag, cls, txt) => {
  const n = document.createElement(tag); if (cls) n.className = cls;
  if (txt !== undefined) n.textContent = txt; return n;
};
const id = s => document.getElementById(s);
const number = new Intl.NumberFormat(undefined, {maximumFractionDigits:1});
const dates = new Intl.DateTimeFormat(undefined,{month:"short",day:"numeric",timeZone:"UTC"});
const full = x => x == null ? "—" : number.format(x);
const duration = ms => ms == null ? "—" : ms < 60000 && ms > 0 ? "<1 min" : ms < 3600000 ? Math.round(ms/60000)+" min" : full(ms/3600000)+" h";
const percent = (n,d) => d ? full(n*100/d)+"%" : "—";
const utc = t => dates.format(t);
const svgEl = (tag, attrs) => {const n=document.createElementNS("http://www.w3.org/2000/svg",tag); for(const [k,v] of Object.entries(attrs)) n.setAttribute(k,String(v)); return n;};
let payload=null, pending=0;
function state() {
 const url=new URL(location.href);
 const days=Number(url.searchParams.get("days"));
 const view=url.hash.slice(1);
 return {days:[7,30,90].includes(days)?days:7,view:["engagement","performance"].includes(view)?view:"activity"};
}
function kpis(items){
 const list=el("dl","kpis"); for(const [title,value,note] of items){const cell=el("div","kpi"); cell.append(el("dt",null,title),el("dd",null,value),el("dd","metric-note",note)); list.append(cell);} return list;
}
function card(title,subtitle){const n=el("section","report-card");n.append(el("h2",null,title),el("p",null,subtitle));return n;}
function chart(title,subtitle,values,labels,kind="bars",format=full,cap=0){
 const c=card(title,subtitle),valid=values.filter(Number.isFinite);
 if(!valid.length){c.append(el("p","no-chart","No samples recorded in this period."));return c;}
 if(!valid.some(v=>v>0)&&kind==="bars"){c.append(el("p","no-chart","No recorded activity in this period."));return c;}
 const w=460,h=130, left=8,right=w-8, top=11,bottom=h-8;
 const max=Math.max(cap,...valid,1),x=i=>left+(i+.5)*(right-left)/values.length,y=v=>bottom-(bottom-top)*v/max;
 // Preserve gaps in telemetry. Even isolated samples remain visible.
 const svg=svgEl("svg",{viewBox:"0 0 "+w+" "+h,class:"report-chart",role:"img","aria-label":title+". Scale zero to "+format(max)+". Daily values are available in the data table."});
 for(const fraction of [0,.5,1])svg.append(svgEl("line",{x1:left,x2:right,y1:y(max*fraction),y2:y(max*fraction),class:"chart-rule"}));
 let path="",was=false;
 values.forEach((v,i)=>{if(!Number.isFinite(v)){was=false;return;} let mark;
  if(kind==="bars"){const bw=Math.max(1,(right-left)/values.length*.72); mark=svgEl("rect",{x:x(i)-bw/2,y:y(v),width:bw,height:Math.max(v>0?1:0,bottom-y(v)),rx:Math.min(2,bw/4),class:"chart-mark"});}
  else {path+=(was?" L ":" M ")+x(i)+" "+y(v);was=true;mark=svgEl("circle",{cx:x(i),cy:y(v),r:values.length>40?1.55:2.6,class:"chart-mark"});}
  const tip=svgEl("title",{});tip.textContent=labels[i]+": "+format(v);mark.append(tip);svg.append(mark);
 });
 if(kind==="line" && path) svg.append(svgEl("path",{d:path,class:"chart-line","pointer-events":"none"}));
 const foot=el("div","chart-foot");foot.append(el("span",null,labels[0]),el("span",null,"0 – "+format(max)),el("span",null,labels.at(-1)));
 c.append(svg,foot);return c;
}
function breakdown(title,sub,rows,format=full){
 const c=card(title,sub),sum=rows.reduce((n,[,v])=>n+(v||0),0);
 if(!sum){c.append(el("p","no-chart","Not enough recorded data for a breakdown."));return c;}
 const ul=el("ul","bar-list");for(const [name,v] of rows){const li=el("li","bar-row"),m=el("meter");m.min=0;m.max=sum;m.value=v;m.setAttribute("aria-label",name+" share: "+percent(v,sum));li.append(el("span",null,name),el("strong",null,format(v)+" · "+percent(v,sum)),m);ul.append(li);}
 c.append(ul);return c;
}
function table(headers,rows){
 const d=el("details","report-details"),wrap=el("div","data-scroll"),t=el("table");
 d.append(el("summary",null,"View daily data"));const head=t.createTHead().insertRow();
 for(const h of headers){let th=el("th",null,h);th.scope="col";head.append(th);}
 const body=t.createTBody(); for(const row of rows){let tr=body.insertRow(); row.forEach((v,i)=>{const td=el(i?"td":"th",null,v);if(i===0)td.scope="row";tr.append(td);});}
 wrap.append(t);d.append(wrap);return d;
}
function showReport(){
 const {view,days}=state();
 document.querySelectorAll("[data-view]").forEach(a=>{a.toggleAttribute("aria-current",a.dataset.view===view);if(a.hasAttribute("aria-current"))a.setAttribute("aria-current","page");});
 document.querySelectorAll("[data-days]").forEach(b=>b.setAttribute("aria-pressed",String(Number(b.dataset.days)===days)));
 const root=id("report"); if(!payload||payload.days!==days)return;
 root.replaceChildren();root.setAttribute("aria-busy","false");
 if(!payload.available){empty("Analytics unavailable",payload.message||"No Plan history is available.");return;}
 const {daily,totals:t,retention:r,modes:m,hours}=payload,labels=daily.map(d=>utc(d.date)), grid=el("div","report-grid");
 id("reportDates").textContent=utc(payload.start)+" – "+utc(payload.generatedAt)+" · UTC";
 id("reportFresh").textContent="Updated "+new Intl.DateTimeFormat(undefined,{hour:"2-digit",minute:"2-digit",timeZone:"UTC"}).format(payload.generatedAt)+" UTC";
 const v=key=>daily.map(d=>d.visits[key]), pf=key=>daily.map(d=>d.performance?.[key]??null);
 let dailyTable;
 if(view==="activity"){
   root.append(kpis([["Active players",full(t.uniquePlayers),"Distinct players across the period"],["Sessions",full(t.sessions),"Completed visits"],["Playtime",duration(t.playMs),"Including AFK time"],["Average visit",duration(t.sessions?t.playMs/t.sessions:null),"Per completed session"]]));
   grid.append(chart("Daily active players","Distinct players with a completed session starting that UTC day.",v("players"),labels),
    chart("Playtime by day","Total duration attributed to each session’s start date.",v("playMs"),labels,"bars",duration));
   const hourVals=Array(24).fill(0);for(const h of hours)hourVals[h.hour]=h.starts;
   const busiest=hourVals.indexOf(Math.max(...hourVals));
   const c=chart("When players join",t.sessions?"Most session starts: "+String(busiest).padStart(2,"0")+":00–"+String(busiest).padStart(2,"0")+":59 UTC.":"Session starts grouped by UTC hour.",hourVals,hourVals.map((_,i)=>String(i).padStart(2,"0")+":00 UTC"));
   const hourDetail=el("details","report-details");hourDetail.append(el("summary",null,"Show hourly counts"),el("p",null,hourVals.map((n,i)=>String(i).padStart(2,"0")+":00: "+n).join(" · ")));c.append(hourDetail);
   grid.append(c,breakdown("Players in this period","First-time and returning players are based on Plan’s server registration date.",[["First-time",t.firstTime],["Returning",t.returning],...(t.unknown?[["Registration unavailable",t.unknown]]:[])]));
   dailyTable=table(["Date (UTC)","Players","Sessions","Playtime"],daily.map((d,i)=>[labels[i],full(d.visits.players),full(d.visits.sessions),duration(d.visits.playMs)]));
 }else if(view==="engagement"){
   root.append(kpis([["7-day return",percent(r.returned,r.eligible),r.returned+" of "+r.eligible+" eligible first-time players"],["Active play",duration(t.playMs-t.afkMs),"Recorded playtime less tracked AFK"],["Mob kills",full(t.kills),"Across completed sessions"],["Player deaths",full(t.deaths),"Across completed sessions"]]));
   grid.append(breakdown("Playtime by game mode","Recorded mode time for completed sessions.",[["Survival",m.survival],["Creative",m.creative],["Adventure",m.adventure],["Spectator",m.spectator]],duration),
    breakdown("Active and AFK time","AFK depends on Plan’s tracking configuration.",[["Active",t.playMs-t.afkMs],["AFK",t.afkMs]],duration),
    chart("Session frequency","Number of completed sessions started on each day.",v("sessions"),labels));
   const c=card("Do first-time players come back?","Cohort: first visits from "+utc(payload.start-7*86400000)+" through "+utc(payload.generatedAt-7*86400000)+" UTC. Each player has a full seven days of follow-up.");
   c.append(el("p","no-chart",r.eligible?r.returned+" of "+r.eligible+" players started another completed session between 24 hours and seven days after registering.":"No eligible first-time players in that cohort. A rate of 0% would be misleading."));grid.append(c);
   dailyTable=table(["Date (UTC)","Sessions","Active","AFK","Mob kills","Deaths"],daily.map((d,i)=>[labels[i],full(d.visits.sessions),duration(d.visits.playMs-d.visits.afkMs),duration(d.visits.afkMs),full(d.visits.kills),full(d.visits.deaths)]));
 }else{
   const cpu=n=>n==null?"—":full(n)+"%",ram=n=>n==null?"—":full(n/1024)+" GiB";
   root.append(kpis([["Average TPS",full(t.meanTps),"Sample-weighted · target 20"],["Average CPU",cpu(t.meanCpu),"As reported by Plan"],["Average RAM",ram(t.meanRam),"Plan’s historical measure"],["Peak online",full(t.peakOnline),"Highest sampled player count"]]));
   grid.append(chart("Tick rate","Daily mean TPS. Gaps mean no samples.",pf("tps"),labels,"line",full,20),
    chart("CPU usage","Daily mean of recorded CPU samples.",pf("cpu"),labels,"line",cpu,100),
    chart("Memory usage","Daily mean RAM recorded by Plan; distinct from the live service limit.",pf("ramMiB"),labels,"line",ram),
    chart("Peak concurrent players","Highest number of players recorded online each day.",pf("peakOnline"),labels,"line"));
   dailyTable=table(["Date (UTC)","Samples","TPS","CPU","RAM","Peak online"],daily.map((d,i)=>[labels[i],full(d.performance?.samples??0),full(d.performance?.tps),cpu(d.performance?.cpu),ram(d.performance?.ramMiB),full(d.performance?.peakOnline)]));
 }
 root.append(grid,dailyTable);
 const notes=el("details","report-details");notes.append(el("summary",null,"How to read this report"),el("p",null,"Each range uses UTC calendar days, including today so far. Plan records completed sessions; their duration, activity and game-mode totals are attributed to the date they started. Zero sessions means none were recorded, not necessarily that the server was online. Performance uses "+full(t.performanceSamples)+" saved samples, not the console’s live health buffer. Missing measurements are shown as gaps. Reports are cached for up to one minute."));root.append(notes);
 id("announce").textContent=view[0].toUpperCase()+view.slice(1)+" report loaded for "+days+" days.";
}
function empty(title,msg){
 const n=el("div","report-empty");n.append(el("h2",null,title),el("p",null,msg));const b=el("button","secondary-button","Try again");b.type="button";b.onclick=load;n.append(b);id("report").replaceChildren(n);id("report").setAttribute("aria-busy","false");id("announce").textContent=title;
}
async function load(){
 const {days}=state(),ticket=++pending;payload=null;showReport();id("report").replaceChildren();id("report").setAttribute("aria-busy","true");id("reportDates").textContent="Loading "+days+" days…";id("reportFresh").textContent="";
 try{const result=await fetchJson("/api/analytics?days="+days);if(ticket!==pending)return;payload=result;if(!result.available)id("reportDates").textContent="No report available";showReport();}
 catch(e){if(ticket!==pending)return;if(e.status===403||e.status===401){location.replace("/login");return;} id("reportDates").textContent="Report unavailable";empty("Couldn’t load analytics","Check your connection and try again.");}
}
document.querySelectorAll("[data-days]").forEach(b=>b.onclick=()=>{if(Number(b.dataset.days)===state().days)return;const url=new URL(location.href);url.searchParams.set("days",b.dataset.days);history.pushState(null,"",url);load();});
function restore(){if(!payload||payload.days!==state().days){load();}else showReport();}
window.addEventListener("popstate",restore); window.addEventListener("hashchange",()=>{if(payload)showReport();});
id("analyticsLogout").onclick=async()=>{try{await fetchJson("/api/auth/logout",{method:"POST"});location.replace("/login");}catch{ id("reportFresh").textContent="Log out failed. Try again.";id("announce").textContent="Log out failed. Try again."; }};
load();
