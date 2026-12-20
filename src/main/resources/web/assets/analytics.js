import { fetchJson } from "./shared.js";

const el = (tag, cls, text) => {
    const n = document.createElement(tag);
    if (cls) n.className = cls;
    if (text !== undefined) n.textContent = text;
    return n;
};
const id = s => document.getElementById(s);
const number = new Intl.NumberFormat(undefined, {maximumFractionDigits: 1});
const rateNumber = new Intl.NumberFormat(undefined, {maximumFractionDigits: 2});
const dates = new Intl.DateTimeFormat(undefined, {month: "short", day: "numeric", timeZone: "UTC"});
const full = x => x == null ? "—" : number.format(x);
const duration = ms => ms == null ? "—" : ms < 60_000 && ms > 0 ? "<1 min"
    : ms < 3_600_000 ? Math.round(ms / 60_000) + " min" : full(ms / 3_600_000) + " h";
const pct = (n, d) => d ? rateNumber.format(n * 100 / d) + "%" : "—";
const cpu = x => x == null ? "—" : full(x) + "%";
const memory = x => x == null ? "—" : full(x / 1024) + " GiB";
const utc = t => dates.format(t);
const DAY = 86_400_000;
const svgEl = (tag, attrs) => {
    const n = document.createElementNS("http://www.w3.org/2000/svg", tag);
    for (const [key,val] of Object.entries(attrs)) n.setAttribute(key, String(val));
    return n;
};
let payload = null, pending = 0;
let activityMetric = "players", performanceMetric = "load";
function state() {
    const url = new URL(location.href), days = Number(url.searchParams.get("days")), view = url.hash.slice(1);
    return {days: [7, 30, 90].includes(days) ? days : 7,
        view: ["engagement", "performance"].includes(view) ? view : "activity"};
}
function card(title, subtitle) {
    const c = el("section", "report-card"), head = el("div", "chart-heading");
    head.append(el("h2", null, title), el("p", null, subtitle)); c.append(head); return c;
}
function kpis(items) {
    const list = el("dl", "kpis");
    for (const [title, value, note] of items) {
        const cell = el("div", "kpi");
        cell.append(el("dt", null, title), el("dd", null, value), el("dd", "metric-note", note));
        list.append(cell);
    }
    return list;
}
function delta(cur, prev, formatter, comparable) {
    if (!comparable || cur == null || prev == null) return "Not enough prior history to compare";
    if (cur === prev) return "No change from prior period";
    const diff = Math.abs(cur - prev);
    if (prev === 0) return formatter(cur) + " vs none in prior period";
    return (cur > prev ? "+" : "−") + formatter(diff) + " vs prior period";
}
function legend(series) {
    const list = el("ul", "trend-legend");
    for (const s of series) {
        const row = el("li"); row.append(el("span", "legend-dot tone-" + s.tone), el("span", null, s.name)); list.append(row);
    }
    return list;
}
function plot(daily, series, opts = {}) {
    const n = daily.length, chart = el("div", "trend"), maxValue = Math.max(0, ...series.flatMap(s => s.values.filter(Number.isFinite)));
    if (!series.some(s => s.values.some(Number.isFinite))) {
        chart.append(el("p", "no-chart", "Plan didn’t record samples for this metric in the selected dates.")); return chart;
    }
    const format = opts.format ?? full, min = opts.min ?? 0;
    const max = opts.max ?? Math.max(1, Math.ceil(maxValue));
    const w = 540, h = 150, top = 8, bottom = h - 2;
    const x = i => (i + .5) * w / n, y = value => bottom - (bottom - top) * (value - min) / (max - min);
    const grid = el("div", "trend-grid"), axis = el("div", "trend-axis"), body = el("div", "trend-body");
    const chartRoot = svgEl("svg", {viewBox: "0 0 " + w + " " + h, preserveAspectRatio: "none", class: "trend-svg", "aria-hidden": "true"});
    for (const fraction of [1, .5, 0]) {
        const value = min + (max - min) * fraction;
        chartRoot.append(svgEl("line", {x1: 0, x2: w, y1: y(value), y2: y(value), class: "chart-rule"}));
        axis.append(el("span", null, format(value)));
    }
    // The last slot is today, not a full day. Keep it visibly distinct and outside comparisons.
    chartRoot.append(svgEl("rect", {x: w - w / n, width: w / n, y: top, height: bottom - top, class: "today-band"}));
    if (opts.threshold) {
        const ty = y(opts.threshold);
        chartRoot.append(svgEl("line", {x1: 0, x2: w, y1: ty, y2: ty, class: "threshold-line"}));
    }
    const lower = Array(n).fill(0);
    for (const s of series) {
        let path = "", continued = false;
        s.values.forEach((v, i) => {
            if (!Number.isFinite(v)) { continued = false; return; }
            if (opts.bars) {
                const bw = w / n * .77, base = lower[i];
                lower[i] += v;
                if (v > 0) chartRoot.append(svgEl("rect", {x: x(i) - bw / 2, y: y(lower[i]), width: bw,
                    height: y(base) - y(lower[i]), class: "tone-" + s.tone}));
            } else {
                path += (continued ? " L " : " M ") + x(i) + " " + y(v);
                continued = true;
                if (n < 45 || !Number.isFinite(s.values[i - 1]) || !Number.isFinite(s.values[i + 1]))
                    chartRoot.append(svgEl("circle", {cx: x(i), cy: y(v), r: 2.4, class: "tone-" + s.tone}));
            }
        });
        if (!opts.bars && path) chartRoot.append(svgEl("path", {d: path, class: "trend-line tone-" + s.tone}));
    }
    const cursor = svgEl("line", {y1: top, y2: bottom, class: "chart-cursor"});
    chartRoot.append(cursor);
    const labels = el("div", "trend-labels");
    labels.append(el("span", null, utc(daily[0].date)), el("span", null, utc(daily[Math.floor(n / 2)].date)),
        el("span", null, "Today · partial"));
    const pickerLabel = el("label", "trend-inspector"), pickerTitle = el("span", "inspector-label", "Inspect a day");
    const input = el("input");
    input.type = "range"; input.min = 0; input.max = n - 1; input.step = 1;
    const summary = el("p", "trend-value"); summary.setAttribute("aria-live", "polite");
    pickerLabel.append(pickerTitle, input);
    const select = idx => {
        const d = daily[idx];
        const label = utc(d.date) + (idx === n - 1 ? " · partial" : "");
        input.value = idx;
        input.setAttribute("aria-valuetext", label);
        cursor.setAttribute("x1", x(idx)); cursor.setAttribute("x2", x(idx));
        const measured = opts.inspect?.(d) ?? series.map(s => s.name + " " + format(s.values[idx])).join(" · ");
        summary.replaceChildren(el("strong", null, label), el("span", null, d.covered ? measured : "No Plan history recorded yet."));
    };
    const pointer = e => {
        const rect = chartRoot.getBoundingClientRect();
        select(Math.max(0, Math.min(n - 1, Math.floor((e.clientX - rect.left) / rect.width * n))));
    };
    chartRoot.addEventListener("pointermove", e => { if (e.pointerType === "mouse") pointer(e); });
    chartRoot.addEventListener("click", pointer);
    input.addEventListener("input", () => select(Number(input.value)));
    select(opts.selected ?? Math.max(0, n - 2));
    body.append(chartRoot, labels); grid.append(axis, body);
    const key = legend(opts.threshold ? [...series, {name: opts.threshold + " TPS threshold", tone: "threshold"}] : series);
    chart.append(key, grid, pickerLabel, summary);
    return chart;
}
function selector(label, options, key, change) {
    const group = el("div", "period-options metric-options");
    group.setAttribute("role", "group"); group.setAttribute("aria-label", label);
    for (const [value, text] of options) {
        const button = el("button", null, text); button.type = "button";
        button.dataset.metric = value;
        button.setAttribute("aria-pressed", String(value === key));
        button.onclick = () => { if (value !== key) change(value); };
        group.append(button);
    }
    return group;
}
const weekdays = ["Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun"];
const times = ["00", "04", "08", "12", "16", "20"];
function heatmap(data) {
    const c = card("When do players join?", "Average recorded session starts per weekday and four-hour block (UTC).");
    if (!data.some(d => d.starts)) {
        c.append(el("p", "no-chart", "No completed sessions to compare yet.")); return c;
    }
    const avg = d => d.occurrences ? d.starts / d.occurrences : null;
    const maximum = Math.max(...data.map(d => avg(d) ?? 0));
    const busiest = data.find(d => avg(d) === maximum);
    const range = d => weekdays[d.weekday] + " " + String(d.startHour).padStart(2,"0") + ":00–"
        + String(d.startHour + 3).padStart(2,"0") + ":59 UTC";
    const grid = el("div", "heat-grid"), summary = el("p", "trend-value heat-info"), foot = el("div", "heat-legend");
    grid.setAttribute("role", "group"); grid.setAttribute("aria-label", "Weekday and start time. Use arrow keys to inspect another block.");
    grid.append(el("span")); times.forEach(t => grid.append(el("span", "heat-axis", t + ":00")));
    summary.setAttribute("aria-live", "polite");
    const buttons = []; let selected;
    const select = (d, b) => {
        if (selected) { selected.tabIndex = -1; selected.setAttribute("aria-pressed", "false"); }
        selected = b; b.tabIndex = 0; b.setAttribute("aria-pressed", "true");
        summary.replaceChildren(el("strong", null, range(d)), el("span", null, d.occurrences
            ? full(avg(d)) + " average · " + full(d.starts) + " across " + d.occurrences + " " + weekdays[d.weekday] + (d.occurrences === 1 ? " occurrence" : " occurrences")
            : "No covered dates for this weekday."));
    };
    data.forEach((d, i) => {
        if (i % 6 === 0) grid.append(el("span", "heat-axis heat-day", weekdays[d.weekday]));
        const v = avg(d);
        const b = el("button", "heat-slot"); b.type = "button"; b.tabIndex = -1;
        b.dataset.level = v == null ? "gap" : v === 0 ? "0" : String(Math.ceil(v / maximum * 4));
        b.setAttribute("aria-pressed", "false");
        b.setAttribute("aria-label", range(d) + ": " + (v == null ? "no coverage" : full(v) + " average starts"));
        b.addEventListener("click", () => select(d, b));
        b.addEventListener("pointerenter", e => { if (e.pointerType === "mouse" && !grid.contains(document.activeElement)) select(d, b); });
        b.addEventListener("keydown", e => {
            const shift = {ArrowLeft: -1, ArrowRight: 1, ArrowUp: -6, ArrowDown: 6}[e.key];
            if (!shift) return;
            e.preventDefault();
            const next = Math.min(data.length - 1, Math.max(0, i + shift));
            select(data[next], buttons[next]); buttons[next].focus();
        });
        grid.append(b); buttons.push(b);
    });
    select(busiest, buttons[data.indexOf(busiest)]);
    foot.append(el("span", null, "Fewer starts"));
    for (const level of [0,1,2,3,4]) { const swatch = el("i", "heat-slot"); swatch.dataset.level = level; foot.append(swatch); }
    foot.append(el("span", null, "More starts"));
    c.append(grid, foot, summary); return c;
}
function breakdown(title, sub, rows, format = full) {
    const c = card(title, sub), total = rows.reduce((n, [,v]) => n + (v || 0), 0);
    if (!total) { c.append(el("p", "no-chart", "No recorded data for this breakdown.")); return c; }
    const ul = el("ul", "bar-list");
    for (const [name, value] of rows) {
        const li = el("li", "bar-row"), meter = el("meter");
        meter.min = 0; meter.max = total; meter.value = value; meter.setAttribute("aria-label", name + " share");
        li.append(el("span", null, name), el("strong", null, format(value) + " · " + pct(value, total)), meter); ul.append(li);
    }
    c.append(ul); return c;
}
function table(headers, rows) {
    const detail = el("details", "report-details"), wrap = el("div", "data-scroll"), t = el("table");
    detail.append(el("summary", null, "View daily data"));
    const head = t.createTHead().insertRow();
    for (const h of headers) { const th = el("th", null, h); th.scope = "col"; head.append(th); }
    const body = t.createTBody();
    for (const row of rows) {
        const line = body.insertRow();
        row.forEach((value, i) => {
            const cell = el(i ? "td" : "th", null, value);
            if (i === 0) cell.scope = "row";
            line.append(cell);
        });
    }
    wrap.append(t); detail.append(wrap); return detail;
}
const visit = (daily, key) => daily.map(d => d.covered ? d.visits[key] : null);
const perf = (daily, key) => daily.map(d => d.performance?.[key] ?? null);
const series = (name, tone, values) => ({name, tone, values});

function activity(root, r) {
    const {daily, totals: t, comparison: c} = r, prior = c.prior;
    const compare = (a, b, fmt = full) => delta(a, b, fmt, c.hasEarlierHistory);
    root.append(kpis([
        ["Active players", full(t.uniquePlayers), compare(t.uniquePlayers, prior.uniquePlayers)],
        ["First-time players", full(t.firstTime), compare(t.firstTime, prior.firstTime)],
        ["Completed sessions", full(t.sessions), compare(t.sessions, prior.sessions)],
        ["Playtime", duration(t.playMs), compare(t.playMs, prior.playMs, duration)]
    ]));
    const main = card("How is player activity changing?", "Daily totals from completed sessions. A player can appear on more than one day.");
    main.append(selector("Activity measure", [["players","Players"],["time","Playtime"]], activityMetric, value => {
        activityMetric = value; showReport("activity", value);
    }));
    const values = activityMetric === "players" ? [
        series("Returning", "primary", visit(daily, "returning")),
        series("First-time", "secondary", visit(daily, "firstTime")),
        ...(daily.some(d => d.visits.unknown) ? [series("Registration unknown","neutral",visit(daily,"unknown"))] : [])
    ] : [
        series("Active play","primary",daily.map(d => d.covered ? d.visits.playMs - d.visits.afkMs : null)),
        series("AFK","neutral",visit(daily,"afkMs"))
    ];
    const max = Math.max(...visit(daily, activityMetric === "players" ? "players" : "playMs").filter(Number.isFinite), 0);
    main.append(plot(daily, values, {bars: true, max: activityMetric === "players" ? Math.max(2, Math.ceil(max / 2) * 2) : Math.max(3_600_000, Math.ceil(max / 3_600_000) * 3_600_000),
        format: activityMetric === "players" ? full : duration}));
    const secondary = el("div", "report-grid");
    secondary.append(heatmap(r.heatmap), breakdown("Who played?", "Distinct people across this period; not the sum of daily counts.",
        [["First-time",t.firstTime],["Returning",t.returning],...(t.unknown ? [["Registration unknown",t.unknown]] : [])]));
    root.append(main, secondary);
    return table(["Date","Players","First-time","Returning","Sessions","Playtime"], daily.map(d => [
        dayLabel(d, r), ...(!d.covered ? Array(5).fill("—") : [full(d.visits.players),full(d.visits.firstTime),full(d.visits.returning),full(d.visits.sessions),duration(d.visits.playMs)])
    ]));
}
function engagement(root, r) {
    const {totals: t, retention, priorRetention, comparison: c, modes, daily} = r;
    const retRate = retention.eligible ? retention.returned * 100 / retention.eligible : null;
    const earlier = priorRetention.eligible ? priorRetention.returned * 100 / priorRetention.eligible : null;
    const change = retRate == null || earlier == null || !c.hasEarlierHistory
        ? "No comparable earlier cohort."
        : Math.abs(retRate-earlier) < .05 ? "Unchanged vs previous cohort."
            : (retRate > earlier ? "+" : "−") + full(Math.abs(retRate-earlier)) + " percentage points vs previous cohort.";
    root.append(kpis([
        ["7-day return rate", pct(retention.returned, retention.eligible), retention.eligible ? retention.returned + " of " + retention.eligible + " first-time players" : "No eligible first-time players"],
        ["Active play", duration(t.playMs - t.afkMs), delta(t.playMs-t.afkMs,c.prior.playMs-c.prior.afkMs,duration,c.hasEarlierHistory)],
        ["Average session", duration(t.sessions ? t.playMs / t.sessions : null), "Completed sessions, including AFK"],
        ["AFK share", pct(t.afkMs, t.playMs), "As tracked by Plan"]
    ]));
    const grid = el("div","report-grid");
    const cohort = breakdown("Do first-time players come back?",
        "First joins " + utc(r.start - 7*DAY) + " – " + utc(r.today - 8*DAY) + ". Each player had seven days to return.",
        [["Returned in 24 hours–7 days", retention.returned], ["No return recorded", retention.eligible - retention.returned]]);
    cohort.append(el("p", "chart-insight", change + (retention.eligible > 0 && retention.eligible < 10 ? " Small cohort: a single player can move the rate." : "")));
    grid.append(cohort, breakdown("What game modes get played?", "Time in game modes that Plan recorded, not the full session total.",
        [["Survival",modes.survival],["Creative",modes.creative],["Adventure",modes.adventure],["Spectator",modes.spectator]],duration));
    root.append(grid);
    return table(["Date","Sessions","Active","AFK","Mob kills","Deaths"], daily.map(d => [
        dayLabel(d,r),...(!d.covered ? Array(5).fill("—") : [full(d.visits.sessions),duration(d.visits.playMs-d.visits.afkMs),duration(d.visits.afkMs),full(d.visits.kills),full(d.visits.deaths)])
    ]));
}
function performance(root, r) {
    const {daily,totals:t} = r;
    const coverage = t.daysSampled + " of " + r.days + " complete days sampled";
    root.append(kpis([
        ["Low TPS samples", t.measuredTps ? pct(t.lowTps,t.measuredTps) : "—", t.measuredTps ? full(t.lowTps)+" of "+full(t.measuredTps)+" below 18 TPS" : "No valid TPS samples"],
        ["Days with dips", t.measuredTps ? full(t.daysLow) : "—", coverage],
        ["Peak concurrent players", full(t.peakOnline), "Highest recorded count"],
        ["Average RAM", memory(t.meanRam), "Plan samples, not the live service cap"]
    ]));
    const main = card("What changed on the server?", "Switch metrics to see when the server was busiest or slowest.");
    main.append(selector("Performance measure", [["load","Players"],["tps","TPS"],["cpu","CPU"],["memory","Memory"]],performanceMetric,v => {
        performanceMetric=v;showReport("performance",v);
    }));
    if (performanceMetric === "tps") {
        const worst = daily.slice(0,-1).reduce((best,d,i) => (d.performance?.lowestTps ?? Infinity) < (daily[best]?.performance?.lowestTps ?? 18) ? i : best, -1);
        main.append(plot(daily,[series("Daily mean","primary",perf(daily,"tps")),series("Daily low","secondary",perf(daily,"lowestTps"))],
            {max:20,threshold:18,selected:worst < 0 ? undefined : worst,inspect:d => {
                const v=d.performance;
                return v?.measuredTps ? full(v.tps)+" average · "+full(v.lowestTps)+" lowest · "+full(v.lowTps)+"/"+full(v.measuredTps)+" below 18"
                    : "No TPS samples for this day.";
            }}));
    } else {
        const [key,name,fmt,max] = {
            load:["peakOnline","Daily peak players",full,undefined],cpu:["cpu","Daily mean CPU",cpu,100],memory:["ramMiB","Daily mean RAM",memory,undefined]
        }[performanceMetric];
        main.append(plot(daily,[series(name,"primary",perf(daily,key))],{format:fmt,max,
            inspect:d => d.performance?.[key] == null ? "No measurements for this day." : name+" "+fmt(d.performance[key])+" · "+full(d.performance.samples)+" records"}));
    }
    const insight = t.measuredTps === 0 ? "No measurable TPS in the selected complete days."
        : t.lowTps === 0 ? "No sub-18 TPS samples observed across " + coverage.replace(" sampled","") + ". Missing data is not proof of uptime."
            : t.daysLow + " day" + (t.daysLow === 1 ? "" : "s") + " with at least one sample below 18 TPS. "
                + full(t.severeTps) + (t.severeTps === 1 ? " sample fell below 10." : " samples fell below 10.") + " Use the TPS chart or daily data to locate the dips.";
    main.append(el("p","chart-insight",insight));root.append(main);
    return table(["Date","TPS samples","Mean TPS","Lowest TPS","Below 18","CPU","RAM","Peak players"],daily.map(d => {
        const x=d.performance;
        return [dayLabel(d,r),full(x?.measuredTps),full(x?.tps),full(x?.lowestTps),x?.measuredTps ? full(x.lowTps) : "—",cpu(x?.cpu),memory(x?.ramMiB),full(x?.peakOnline)];
    }));
}
const dayLabel = (day,r) => utc(day.date)+(day.date===r.today?" (partial today)":"");

function showReport(focusView, focusMetric) {
    const {view,days}=state();
    document.querySelectorAll("[data-view]").forEach(a => {
        if (a.dataset.view === view) a.setAttribute("aria-current","page"); else a.removeAttribute("aria-current");
    });
    document.querySelectorAll("[data-days]").forEach(b => b.setAttribute("aria-pressed",String(Number(b.dataset.days)===days)));
    const root=id("report");
    if (!payload || payload.days !== days) return;
    root.replaceChildren();root.setAttribute("aria-busy","false");
    if (!payload.available) { empty("Analytics unavailable",payload.message || "No Plan history is available.");return; }
    id("reportDates").textContent=utc(payload.start)+" – "+utc(payload.today-DAY)+" UTC · "+days+" complete days";
    id("reportFresh").textContent=view==="performance" ? "Today shown separately"
        : "vs "+utc(payload.comparison.start)+" – "+utc(payload.comparison.end-DAY);
    root.append((view==="activity"?activity:view==="engagement"?engagement:performance)(root,payload));
    const notes=el("details","report-details");
    notes.append(el("summary", null, "How these numbers are calculated"), el("p",null,
        "Counters compare the last "+days+" complete UTC days with the previous "+days+". Today is available as a partial datapoint only, not included in period totals. "
        +"Session metrics count completed Plan sessions by their start date. A zero means no sessions were recorded, not that the server was necessarily online. "
        +"Performance shows measurements Plan saved; line gaps mean no available sample, not zero. The Console tab still shows live health."));
    root.append(notes);
    if (focusView === view && focusMetric) root.querySelector('[data-metric="'+focusMetric+'"]')?.focus();
    id("announce").textContent=view[0].toUpperCase()+view.slice(1)+" report loaded for "+days+" days.";
}
function empty(title,message) {
    const n=el("div","report-empty");
    n.append(el("h2",null,title),el("p",null,message));
    const b=el("button","secondary-button","Try again");b.type="button";b.onclick=load;n.append(b);
    id("report").replaceChildren(n);id("report").setAttribute("aria-busy","false");id("announce").textContent=title;
}
async function load() {
    const {days}=state(),ticket=++pending;payload=null;showReport();
    id("report").replaceChildren();id("report").setAttribute("aria-busy","true");
    id("reportDates").textContent="Loading "+days+" days…";id("reportFresh").textContent="";
    try {
        const result=await fetchJson("/api/analytics?days="+days);
        if (ticket!==pending) return;
        payload=result;
        if (!result.available) id("reportDates").textContent="No report available";
        showReport();
    } catch(e) {
        if (ticket!==pending) return;
        if (e.status===403||e.status===401) { location.replace("/login");return; }
        id("reportDates").textContent="Report unavailable";empty("Couldn’t load analytics","Check your connection and try again.");
    }
}
document.querySelectorAll("[data-days]").forEach(b=>b.onclick=()=>{
    if (Number(b.dataset.days)===state().days)return;
    const url=new URL(location.href);url.searchParams.set("days",b.dataset.days);
    history.pushState(null,"",url);load();
});
function restore() { if(!payload || payload.days!==state().days)load();else showReport(); }
window.addEventListener("popstate",restore);
window.addEventListener("hashchange",()=>{ if(payload)showReport(); });
id("analyticsLogout").onclick=async()=>{
    try { await fetchJson("/api/auth/logout",{method:"POST"});location.replace("/login"); }
    catch { id("reportFresh").textContent="Log out failed. Try again.";id("announce").textContent="Log out failed. Try again."; }
};
load();
