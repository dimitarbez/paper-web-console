import { fetchJson } from "/assets/shared.js";

const id = name => document.getElementById(name);
const dialog = id("healthHistoryDialog");
const openButton = id("openHealthHistory");
const status = id("healthHistoryStatus");
const tickChart = id("tickChart");
const ramChart = id("ramChart");
const svgNS = "http://www.w3.org/2000/svg";
const gib = 1024 ** 3;
let timer;
let request;
let stopped;
let snapshot = null;

openButton.addEventListener("click", () => {
    stopped = false;
    dialog.showModal();
    refresh();
});
dialog.addEventListener("close", () => {
    if (dialog.open) return;
    clearTimeout(timer);
    request?.abort();
    request = null;
    const drawer = id("healthDrawer");
    const target = drawer.contains(openButton) && !drawer.open ? id("panelToggle") : openButton;
    target.focus({ preventScroll: true });
});
new ResizeObserver(() => {
    if (dialog.open && snapshot) render(snapshot);
}).observe(tickChart);
document.addEventListener("visibilitychange", () => {
    if (!dialog.open || stopped) return;
    if (document.hidden) {
        clearTimeout(timer);
        request?.abort();
        request = null;
    } else {
        refresh();
    }
});

function svg(svg, name, attrs, text) {
    const node = document.createElementNS(svgNS, name);
    for (const [key, value] of Object.entries(attrs)) node.setAttribute(key, value);
    if (text !== undefined) node.textContent = text;
    svg.appendChild(node);
    return node;
}

function dataNumber(value) {
    return Number.isFinite(value) && value >= 0;
}

function chart(element, values, end, windowMillis, step, scale, threshold, axisLabel) {
    element.replaceChildren();
    const width = element.clientWidth;
    if (!width) return;
    const left = 67, right = width - 8, top = 13, bottom = 117;
    element.setAttribute("viewBox", `0 0 ${width} 148`);
    const x = at => left + (at - end + windowMillis) / windowMillis * (right - left);
    const y = value => bottom - value / scale * (bottom - top);
    for (const mark of [0, scale / 2, scale]) {
        svg(element, "line", {x1:left,x2:right,y1:y(mark),y2:y(mark),class:"history-grid"});
        svg(element, "text", {x:left-9,y:y(mark)+4,"text-anchor":"end"}, axisLabel(mark));
    }
    for (const [fraction, label] of [[0,"−30 min"],[0.5,"−15 min"],[1,"Now"]]) {
        svg(element, "text", {x:left+(right-left)*fraction,y:141,"text-anchor":fraction===0?"start":fraction===1?"end":"middle"}, label);
    }
    if (dataNumber(threshold) && threshold <= scale) {
        svg(element, "line", {x1:left,x2:right,y1:y(threshold),y2:y(threshold),class:"history-threshold"});
    }
    let previous = null;
    let coords = [];
    const segments = [];
    for (const point of values) {
        if (!dataNumber(point.value) || (previous !== null && point.at - previous > step * 1.8)) {
            if (coords.length) segments.push(coords);
            coords = [];
        }
        if (dataNumber(point.value)) {
            coords.push([x(point.at).toFixed(2), y(point.value).toFixed(2)]);
            previous = point.at;
        } else {
            previous = null;
        }
    }
    if (coords.length) segments.push(coords);
    for (const segment of segments) {
        if (segment.length > 1) {
            svg(element, "path", {d:segment.map(([px,py], index)=>(index?"L":"M")+px+" "+py).join(" "),class:"history-series"});
        } else {
            svg(element, "circle", {cx:segment[0][0],cy:segment[0][1],r:2.7,class:"history-point"});
        }
    }
    const last = segments.at(-1)?.at(-1);
    if (last && segments.at(-1).length > 1) svg(element, "circle", {cx:last[0],cy:last[1],r:2.7,class:"history-point"});
}

function summarize(values, format) {
    const measured = values.filter(point => dataNumber(point.value));
    if (!measured.length) return "No samples available.";
    return "Latest " + format(measured.at(-1).value) + " · Peak " +
        format(Math.max(...measured.map(point => point.value)));
}

function render(data) {
    const end = data.nowEpochMillis, windowMs = data.windowMillis, interval = data.intervalMillis;
    const points = data.points.filter(point => point.atEpochMillis >= end - windowMs && point.atEpochMillis <= end);
    const lastPoint = points.at(-1);
    const elapsed = points.length ? Math.max(0, Math.floor((lastPoint.atEpochMillis - points[0].atEpochMillis) / 60_000)) : 0;
    const message = !points.length ? "Waiting for the first sample…" : end - lastPoint.atEpochMillis > 15_000
        ? "Collection delayed · showing recorded samples"
        : elapsed < 29 ? "Building history · " + (elapsed ? elapsed + " min collected" : "less than a minute collected")
        : "Live history";
    if (status.textContent !== message) status.textContent = message;
    const tick = points.map(point => ({at:point.atEpochMillis,value:point.tickMillis}));
    const ram = points.map(point => ({at:point.atEpochMillis,value:point.serviceRamBytes}));
    const cap = [...points].reverse().find(point => dataNumber(point.serviceLimitBytes))?.serviceLimitBytes;
    const tickMax = Math.max(60, ...tick.filter(p=>dataNumber(p.value)).map(p=>p.value));
    const ramMax = Math.max(gib/4, cap ?? 0, ...ram.filter(p=>dataNumber(p.value)).map(p=>p.value));
    chart(tickChart, tick, end, windowMs, interval, Math.ceil(tickMax/20)*20, 50, n=>n+" ms");
    chart(ramChart, ram, end, windowMs, interval, Math.ceil(ramMax/(gib/4))*(gib/4), cap, n=>Number((n/gib).toFixed(2))+" GiB");
    id("tickSummary").textContent = summarize(tick, n=>n.toFixed(1)+" ms");
    id("ramSummary").textContent = summarize(ram, n=>(n/gib).toFixed(2)+" GiB");
    id("ramHistoryHint").textContent = cap
        ? "Dashed line: " + Number((cap/gib).toFixed(2)) + " GiB service limit."
        : "Total service memory, not just the Java heap.";
}

async function refresh() {
    clearTimeout(timer);
    if (!dialog.open || document.hidden || request || stopped) return;
    const controller = new AbortController();
    request = controller;
    const timeout = setTimeout(() => controller.abort(), 4500);
    try {
        const data = await fetchJson("/api/health/history", {cache:"no-store",signal:controller.signal});
        if (request === controller) {
            snapshot = data;
            render(data);
        }
    } catch (error) {
        if (request !== controller || !dialog.open) return;
        stopped = error.message === "Unauthorized.";
        if (stopped) {
            snapshot = null;
            tickChart.replaceChildren();
            ramChart.replaceChildren();
            ["tickSummary","ramSummary"].forEach(key=>{id(key).textContent="";});
        }
        status.textContent = stopped ? "Sign in again to view history" : "History refresh failed · retrying";
    } finally {
        clearTimeout(timeout);
        if (request === controller) {
            request = null;
            if (dialog.open && !document.hidden && !stopped) timer = setTimeout(refresh, 5000);
        }
    }
}
