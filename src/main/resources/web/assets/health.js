import { fetchJson } from "/assets/shared.js";

const el = id => document.getElementById(id);
const state = el("healthState");
const meter = el("healthRamMeter");
const metrics = ["healthTps", "healthMspt", "healthPlayers", "healthService", "healthHeap", "healthUptime"];
const missing = "–";
let timer = null;
let busy = false;
let expired = false;

function bytes(value) {
    if (!Number.isFinite(value)) return missing;
    if (value >= 1024 ** 3) return (value / 1024 ** 3).toFixed(2).replace(/\.?0+$/, "") + " GiB";
    return Math.round(value / 1024 ** 2) + " MiB";
}

function memory(used, limit) {
    return Number.isFinite(limit) ? bytes(used) + " / " + bytes(limit) : bytes(used);
}

function uptime(milliseconds) {
    if (!Number.isFinite(milliseconds)) return missing;
    const minutes = Math.floor(milliseconds / 60_000);
    const days = Math.floor(minutes / 1440);
    if (days > 0) return days + "d " + Math.floor(minutes / 60) % 24 + "h";
    if (minutes >= 60) return Math.floor(minutes / 60) + "h " + minutes % 60 + "m";
    return minutes > 0 ? minutes + "m" : "< 1m";
}

function setHealthState(message, tone) {
    if (state.textContent !== message) state.textContent = message;
    state.dataset.tone = tone;
}

function render(data) {
    const tick = data.ticks;
    const tps = tick?.tps1m;
    const mspt = tick?.averageMspt;
    const pressure = data.serviceMemory;
    const percent = pressure?.limitBytes > 0 ? 100 * pressure.usedBytes / pressure.limitBytes : null;
    el("healthTps").textContent = Number.isFinite(tps) ? tps.toFixed(1) : missing;
    el("healthMspt").textContent = Number.isFinite(mspt) ? mspt.toFixed(1) + " ms" : missing;
    el("healthPlayers").textContent = tick ? tick.playersOnline + " / " + tick.playerLimit : missing;
    el("healthService").textContent = pressure ? memory(pressure.usedBytes, pressure.limitBytes) : "Unavailable";
    meter.hidden = percent === null;
    if (percent !== null) meter.value = Math.min(100, percent);
    el("healthHeap").textContent = memory(data.heapUsedBytes, data.heapMaxBytes);
    el("healthUptime").textContent = uptime(data.uptimeMillis);
    if (!tick) setHealthState("Waiting for first tick sample", "muted");
    else if (data.ticksStale) setHealthState("Tick data delayed · " + Math.floor(data.tickAgeMillis / 1000) + "s old", "warning");
    else if (tps < 19 || mspt >= 50) setHealthState("Ticks running slowly", "warning");
    else if (percent >= 90) setHealthState("Service RAM near limit", "warning");
    else setHealthState("Live · refreshes every 5s", "live");
}

async function poll() {
    clearTimeout(timer);
    if (busy || expired || document.hidden) return;
    busy = true;
    const controller = new AbortController();
    const timeout = setTimeout(() => controller.abort(), 4500);
    try {
        render(await fetchJson("/api/health", { cache: "no-store", signal: controller.signal }));
    } catch (error) {
        metrics.forEach(id => { el(id).textContent = missing; });
        meter.hidden = true;
        expired = error.message === "Unauthorized.";
        setHealthState(expired ? "Sign in again to view health" : "Metrics unavailable · retrying", "warning");
    } finally {
        clearTimeout(timeout);
        busy = false;
        if (!expired && !document.hidden) timer = setTimeout(poll, 5000);
    }
}

document.addEventListener("visibilitychange", poll);
poll();
