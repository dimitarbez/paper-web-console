// Run beside analytics.cjs against a disposable loopback-only Paper plus Plan seed.
const fs=require("node:fs"), assert=require("node:assert/strict");
const {chromium}=require(process.env.PLAYWRIGHT_MODULE||"playwright");
const axe=fs.readFileSync(require.resolve(process.env.AXE_MODULE||"axe-core/axe.min.js"),"utf8");
const base=new URL(process.env.PWC_TEST_URL);
if(!["127.0.0.1","localhost","[::1]"].includes(base.hostname))throw new Error("Use a loopback disposable fixture.");
const pass=fs.readFileSync(process.env.PWC_TEST_PASSWORD_FILE,"utf8").trim();
const at=path=>new URL(path,base).toString();
const rankApi="/api/analytics/rankings";
(async()=>{
 const browser=await chromium.launch(process.env.CHROMIUM_BIN?{executablePath:process.env.CHROMIUM_BIN}:{});
 try {
  for(const [width,height] of [[320,720],[390,844],[768,1000],[1440,1100]]){
   const page=await browser.newPage({locale:"en-US",viewport:{width,height},isMobile:width<500,hasTouch:width<500});
   try {
    page.setDefaultTimeout(10000);
    const errors=[],thirdParty=[];
    page.on("pageerror",e=>errors.push(e.message));
    page.on("request",req=>{if(new URL(req.url()).host!==base.host)thirdParty.push(req.url());});
    const denied=await page.request.get(at(rankApi+"?days=7"));
    assert.equal(denied.status(),403);assert.match(denied.headers()["cache-control"],/no-store/);
    await page.goto(at("/analytics?days=30#rankings"));
    await page.waitForURL(u=>u.pathname==="/login");
    await page.locator("#passwordInput").fill(pass);await page.locator('#loginForm button[type=submit]').click();
    await page.waitForURL(u=>u.pathname==="/");
    await page.getByRole("link",{name:"Analytics",exact:true}).click();
    await page.getByRole("link",{name:"Rankings",exact:true}).click();
    const fit=async()=>assert(await page.evaluate(()=>document.documentElement.scrollWidth<=innerWidth+1),"Horizontal overflow "+width);
    await page.getByRole("heading",{name:"Who made the leaderboard?"}).waitFor();
    assert.equal(await page.locator(".ranking-card").count(),5);
    assert.match(await page.locator("#reportDates").textContent(),/7 complete days/);
    await fit();
    const byName=(j,metric,name)=>j.boards.find(b=>b.metric===metric).entries.find(r=>r.name===name);
    const response=await page.request.get(at(rankApi+"?days=7"));
    assert.match(response.headers()["cache-control"],/private, no-store/);
    const j=await response.json();
    assert.equal(j.available,true);
    assert.equal(j.end-j.start,7*86400000);
    assert.equal(j.boards.length,5);
    assert.deepEqual(byName(j,"active","AwardBirch"),{place:1,name:"AwardBirch",value:172800,tiedPlayers:2});
    assert.equal(byName(j,"active","AwardFir").place,1);
    assert.equal(byName(j,"pvp","AwardMoss").value,4);
    assert.equal(byName(j,"mob","AwardMoss").value,4096);
    assert.equal(byName(j,"deaths","AwardMoss").value,23);
    const encoded=JSON.stringify(j);
    for(const secret of ["7bef444d","STONE_SWORD","victim","address","uuid","session_id"])
      assert(!encoded.includes(secret),secret+" leaked from ranking payload");
    const legacy=await (await page.request.get(at("/api/analytics?days=7"))).text();
    assert(!legacy.includes("AwardBirch")&&!legacy.includes("7bef444d"));
    assert.equal((await page.request.get(at(rankApi+"?days=14"))).status(),400);
    const activity=page.locator(".ranking-card").filter({has:page.getByRole("heading",{name:"Just Five More Minutes"})});
    assert.equal(await activity.locator('.rank-row[data-place="1"]').count(),2);
    assert.match(await activity.locator(".rank-rows").first().textContent(),/AwardBirch.*48h.*AwardFir.*48h/);
    if(await page.locator(".rank-more > summary").count()){
      const more=page.locator(".rank-more > summary").first();
      await more.focus();await page.keyboard.press("Enter");
      assert(await more.evaluate(s=>s.parentElement.open));
      await fit();
    }
    await page.getByRole("button",{name:"30 days",exact:true}).click();
    await page.getByText("Rankings report loaded for 30 days.",{exact:true}).waitFor({state:"attached"});
    await page.getByRole("link",{name:"Performance",exact:true}).click();
    await page.getByRole("heading",{name:"What changed on the server?"}).waitFor();
    await page.goBack();
    await page.getByRole("heading",{name:"Who made the leaderboard?"}).waitFor();
    assert.match(await page.locator("#reportDates").textContent(),/30 complete days/);
    await page.reload();await page.getByRole("heading",{name:"Who made the leaderboard?"}).waitFor();
    await fit();
    if(width===390||width===1440){
      await page.evaluate(axe);
      const findings=await page.evaluate(async()=>(await axe.run({runOnly:{type:"tag",values:["wcag2a","wcag2aa","wcag21aa"]}})).violations.map(v=>({id:v.id,nodes:v.nodes.map(n=>n.target)})));
      assert.deepEqual(findings,[]);
      if(process.env.PWC_SCREENSHOTS)await page.screenshot({path:process.env.PWC_SCREENSHOTS+"/rankings-"+width+".png",fullPage:true,animations:"disabled"});
    }
    if(width===390){
      const empty={...j,days:30,completedSessions:0,daysWithSessions:0,
        boards:j.boards.map(b=>({...b,scoredPlayers:0,entries:[]}))};
      await page.route("**/api/analytics/rankings?days=30",route=>route.fulfill({json:empty}));
      await page.reload();await page.getByText("No player-versus-player kills recorded.",{exact:true}).waitFor();
      assert.equal(await page.locator(".rank-empty").count(),5);
      await page.unroute("**/api/analytics/rankings?days=30");
      await page.route("**/api/analytics/rankings?days=30",route=>route.fulfill({json:{...empty,available:false,message:"Plan is not running on this server."}}));
      await page.reload();await page.getByText("Plan is not running on this server.",{exact:true}).waitFor();
      assert.equal(await page.locator(".ranking-card").count(),0);
      await page.unroute("**/api/analytics/rankings?days=30");
    }
    await page.getByRole("button",{name:"Log out",exact:true}).click();await page.waitForURL(u=>u.pathname==="/login");
    assert.equal((await page.request.get(at(rankApi))).status(),403);
    assert.deepEqual(errors,[]);assert.deepEqual(thirdParty,[]);
    console.log(width+" px: five private rankings; ties, scores, no raw data, period/back, auth and fit"+([390,1440].includes(width)?", axe":""));
   } finally {await page.close();}
  }
 } finally {await browser.close();}
})().catch(error=>{console.error(error);process.exitCode=1;});
