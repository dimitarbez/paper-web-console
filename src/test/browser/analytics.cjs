// Run against a disposable Paper + Plan fixture, never production.
// PWC_TEST_URL and PWC_TEST_PASSWORD_FILE must refer to the test instance.
// PLAYWRIGHT_MODULE, AXE_MODULE and CHROMIUM_BIN select locally installed tooling.
const fs=require("node:fs"), assert=require("node:assert/strict");
const driver=require(process.env.PLAYWRIGHT_MODULE || "playwright")[process.env.PWC_BROWSER||"chromium"];
const axe=fs.readFileSync(require.resolve(process.env.AXE_MODULE || "axe-core/axe.min.js"),"utf8");
const base=new URL(process.env.PWC_TEST_URL);
if(!["127.0.0.1","localhost","[::1]"].includes(base.hostname))throw new Error("Use a loopback disposable fixture.");
const pass=fs.readFileSync(process.env.PWC_TEST_PASSWORD_FILE,"utf8").trim();
(async()=>{
 const b=await driver.launch(process.env.CHROMIUM_BIN?{executablePath:process.env.CHROMIUM_BIN}:{});
 try{
  for(const [w,h] of (process.env.PWC_BROWSER==="webkit"?[[390,844]]:[[320,680],[390,844],[768,1000],[1440,950]])){
   const p=await b.newPage({locale:"en-US",viewport:{width:w,height:h},isMobile:w<500,hasTouch:w<500});
   p.setDefaultTimeout(8000);p.setDefaultNavigationTimeout(10000);
   const errs=[],offOrigin=[];
   p.on("pageerror",e=>errs.push(e.message));p.on("request",r=>{if(new URL(r.url()).host!==base.host)offOrigin.push(new URL(r.url()).host);});
   const fit=async()=>assert(await p.evaluate(()=>document.documentElement.scrollWidth<=innerWidth+1),"Horizontal overflow at "+w);
   await p.goto(new URL("/analytics",base).toString());await p.waitForURL(/\/login$/);
   await p.locator("#passwordInput").fill(pass);await p.locator('#loginForm button[type="submit"]').click();await p.waitForURL(u=>u.pathname==="/");
   await fit();await p.getByRole("link",{name:"Players",exact:true}).click();await p.getByRole("heading",{name:"Players",exact:true}).waitFor();await fit();
   await p.getByRole("link",{name:"Analytics",exact:true}).click();
   for(const days of [7,30,90]){
    await p.getByRole("button",{name:days+" days",exact:true}).click();
    for(const view of ["Activity","Engagement","Performance"]){
     await p.getByRole("link",{name:view,exact:true}).click();
     await p.waitForSelector(".kpi");
     assert.equal(await p.getByRole("slider").count(),0);
     assert.equal(await p.locator('input[type="range"]').count(),0);
     assert.match(await p.locator("#reportDates").textContent(),new RegExp(days+" complete days"));
     if(view==="Activity"){
      await p.locator('[data-metric="time"]').click();
      await p.locator(".trend-legend").getByText("Active play",{exact:true}).waitFor();
      const playtime=p.getByRole("button",{name:"Inspect playtime by day"});
      const periodCount=days+1;
      const box=await playtime.boundingBox();
      const end={x:Math.max(1,box.width*(1-.5/periodCount)),y:box.height/2};
      if(w<500) await playtime.tap({position:end});
      else await playtime.hover({position:end});
      assert.match(await p.locator(".chart-readout").textContent(),/partial/);
      await p.locator('[data-metric="time"]').focus();
      await p.keyboard.press("Tab");
      assert(await playtime.evaluate(button=>button===document.activeElement));
      await playtime.press("Home");
      assert.doesNotMatch(await p.locator(".chart-readout").textContent(),/partial/);
      await playtime.press("End");
      assert.match(await p.locator(".chart-readout").textContent(),/partial/);
      await playtime.press("ArrowLeft");
      assert.doesNotMatch(await p.locator(".chart-readout").textContent(),/partial/);
      await p.locator('[data-metric="players"]').click();
      if(await p.locator(".heat-grid button").count()){
       assert.equal(await p.locator(".heat-grid button").count(),42);
       const cell=p.locator(".heat-grid button[tabindex='0']");
       const before=await cell.getAttribute("aria-label");
       await cell.press("ArrowUp");
       assert.notEqual(await cell.getAttribute("aria-label"),before);
      }
     }
     if(view==="Performance"){
      await p.locator('[data-metric="tps"]').click();
      await p.getByText("Daily low",{exact:true}).waitFor();
      assert.match(await p.locator(".chart-insight").textContent(),/fell below 10/);
      const tps=p.getByRole("button",{name:"Inspect tps by day"});
      const sample=await (await p.request.get(new URL("/api/analytics?days="+days,base).toString())).json();
      await tps.press("End");
      const recent=sample.daily.at(-1)?.performance?.lowestTps;
      const f=x=>new Intl.NumberFormat("en-US",{maximumFractionDigits:2}).format(x);
      assert((await p.locator(".chart-readout").textContent()).includes("partial"));
      assert((await p.locator(".chart-readout").textContent()).includes(recent==null?"No valid TPS samples":(f(recent)+" lowest")));
      await tps.press("Escape");
      const min=Math.min(...sample.daily.slice(0,-1).map(d=>d.performance?.lowestTps??Infinity));
      assert((await p.locator(".chart-readout").textContent()).includes(f(min)+" lowest"));
      await p.locator('[data-metric="cpu"]').click();
      await p.getByText("Daily mean CPU",{exact:true}).waitFor();
      await p.locator('[data-metric="memory"]').click();
      await p.getByText("Daily mean RAM",{exact:true}).waitFor();
     }await p.waitForFunction(view=>document.getElementById("announce").textContent.startsWith(view+" report loaded"),view);
     await fit();assert.equal(await p.locator(".report-nav a[aria-current=page]").textContent(),view);
     if(days===7&&view==="Activity"){
      await p.locator("summary").filter({hasText:"View daily data"}).click();assert.equal(await p.locator("tbody tr").count(),8);
      await p.getByRole("region",{name:"Player activity data table"}).focus();
      assert.match(await p.locator("tbody tr").last().textContent(),/partial today/);
      await fit();
     }
     if(days===30&&(w===390||w===1440)){
      await p.evaluate(axe);const violations=await p.evaluate(async()=>(await axe.run({runOnly:{type:"tag",values:["wcag2a","wcag2aa","wcag21aa"]}})).violations.map(v=>({id:v.id,nodes:v.nodes.map(n=>n.target)})));
      assert.deepEqual(violations,[],"Accessibility violations "+JSON.stringify(violations));
      if(process.env.PWC_SCREENSHOTS) {if(view==="Performance") await p.locator('[data-metric="tps"]').click(); await p.screenshot({path:process.env.PWC_SCREENSHOTS+"/"+view.toLowerCase()+"-"+w+".png",fullPage:true,animations:"disabled"}); }
     }
    }
   }
   await p.reload();await p.getByRole("heading",{name:"What changed on the server?",exact:true}).waitFor();assert.equal(await p.locator("[data-days][aria-pressed=true]").textContent(),"90 days");
   if(w===390){
    // Authenticated fixture API supplies the same schema; only empty measurements are injected here.
    const api=await (await p.request.get(new URL("/api/analytics?days=90",base).toString())).json();
    const missing={...api,totals:{...api.totals,measuredTps:0},daily:api.daily.map(d=>({...d,performance:null}))};
    await p.route("**/api/analytics?days=90",route=>route.fulfill({json:missing}));
    await p.reload();
    await p.getByText("Plan has no player counts for these dates.",{exact:true}).waitFor();
    assert.equal(await p.locator(".trend-svg").count(),0);
    await p.getByRole("link",{name:"Activity",exact:true}).click();
    const empty=Object.fromEntries(Object.keys(api.daily[0].visits).map(k=>[k,0]));
    await p.unroute("**/api/analytics?days=90");
    await p.route("**/api/analytics?days=90",route=>route.fulfill({json:{...api,daily:api.daily.map(d=>({...d,covered:true,visits:empty}))}}));
    await p.reload();await p.getByText("No player visits recorded in this period.",{exact:true}).waitFor();
    assert.equal(await p.getByRole("button",{name:"Inspect players by day"}).count(),0);
    await p.unroute("**/api/analytics?days=90");
   }
   await p.getByRole("button",{name:"Log out",exact:true}).click();await p.waitForURL(/\/login$/);
   assert.equal((await p.request.get(new URL("/api/analytics",base).toString())).status(),403);assert.deepEqual(errs,[]);assert.deepEqual(offOrigin,[]);
   await p.close();console.log("OK: "+w+" px, sign-in, all nine reports, keyboard & direct chart inspection, no sliders, daily values, navigation, logout and private API"+(w===390||w===1440?", axe":""));
  }
 }finally{await b.close();}
})().catch(e=>{console.error(e);process.exitCode=1});
