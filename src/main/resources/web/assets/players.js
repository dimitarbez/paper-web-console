import { renderArchivedLogins } from "/assets/archived-logins.js?v=0.10.0";
import { fetchJson } from "/assets/shared.js?v=0.10.0";

const id = name => document.getElementById(name);
const profileDialog = id("playerDetail");
const searchInput = id("playerSearch");
const filterInput = id("playerFilter");
const views = document.querySelectorAll("[data-view]");
const dateFormat = new Intl.DateTimeFormat(undefined, { dateStyle: "medium", timeStyle: "short" });
id("playerTimeZone").textContent = "Times in " + dateFormat.resolvedOptions().timeZone.replaceAll("_", " ") + ".";
const coverageMessages = {
    LOADING: "Reading saved Paper player records…",
    PARTIAL: "Some saved Paper player records could not be read.",
    UNAVAILABLE: "Saved Paper player records are unavailable."
};

let view = "played";
let listPage = 1;
let snapshot = null;
let listRequest = null;
let searchTimer;
let selected = null;
let detail = null;
let detailRequest = null;
let changing = false;
let leaving = false;

id("accessSettings").open = window.matchMedia("(min-width: 821px)").matches;
id("refreshPlayers").addEventListener("click", () => loadPlayers({ announce: true }));
id("playerLogout").addEventListener("click", logOut);
for (const button of views) {
    button.addEventListener("click", () => {
        view = button.dataset.view;
        for (const item of views) {
            item.setAttribute("aria-pressed", String(item === button));
        }
        id("playerFilterField").hidden = view !== "played";
        reloadResults();
    });
}

id("playerSearchForm").addEventListener("submit", event => {
    event.preventDefault();
    reloadResults();
});
searchInput.addEventListener("input", () => {
    clearTimeout(searchTimer);
    searchTimer = window.setTimeout(reloadResults, 200);
});
filterInput.addEventListener("change", reloadResults);
id("previousPlayers").addEventListener("click", () => loadPlayers({ page: listPage - 1, moveToResults: true }));
id("nextPlayers").addEventListener("click", () => loadPlayers({ page: listPage + 1, moveToResults: true }));

id("setWhitelist").addEventListener("click", () => {
    if (!snapshot) return;
    const enabled = !snapshot.whitelistEnabled;
    const prompt = enabled
        ? "Turn on the server whitelist and restrict who can join?"
        : "Turn off the server whitelist? Players who pass Paper’s other admission checks can join.";
    if (window.confirm(prompt)) applyChange({ action: "whitelist-set", enabled });
});
id("playerForm").addEventListener("submit", event => {
    event.preventDefault();
    const name = id("playerName").value;
    submitAction({ action: event.submitter?.value ?? "whitelist-add", name }, name);
});

id("previousSessions").addEventListener("click", () => loadProfile(detail.sessions.page - 1));
id("nextSessions").addEventListener("click", () => loadProfile(detail.sessions.page + 1));
profileDialog.addEventListener("close", () => {
    detailRequest?.abort();
    const uuid = selected;
    selected = null;
    detail = null;
    if (uuid) (findRow(uuid) ?? id("refreshPlayers")).focus({ preventScroll: true });
});

// A restored browser page must recheck its session before displaying player data.
window.addEventListener("pagehide", () => {
    leaving = true;
    clearTimeout(searchTimer);
    listRequest?.abort();
    detailRequest?.abort();
    if (profileDialog.open) profileDialog.close();
    id("sessionRows").replaceChildren();
    id("paperDates").replaceChildren();
    renderArchivedLogins(null);
    id("profileName").textContent = "Player profile";
    id("profileUuid").textContent = "";
    id("profileActions").replaceChildren();
    id("playerName").value = "";
    searchInput.value = "";
    snapshot = null;
    playerFeedback("playerFeedback", "");
    playerFeedback("profileFeedback", "");
    renderPlayers("Loading players…");
});
window.addEventListener("pageshow", event => {
    if (event.persisted) {
        leaving = false;
        reloadResults();
    }
});
document.addEventListener("visibilitychange", refreshWhenIdle);
window.setInterval(refreshWhenIdle, 15000);
loadPlayers();

function refreshWhenIdle() {
    if (!document.hidden && !changing && !listRequest && !profileDialog.open
        && !id("directoryResults").contains(document.activeElement)) {
        loadPlayers();
    }
}

function reloadResults() {
    clearTimeout(searchTimer);
    loadPlayers({ page: 1 });
}

async function loadPlayers({ page = listPage, announce = false, moveToResults = false } = {}) {
    if (leaving) return;
    listRequest?.abort();
    const request = new AbortController();
    listRequest = request;
    listPage = page;
    id("directoryResults").setAttribute("aria-busy", "true");
    updateControls();
    const query = new URLSearchParams({
        page,
        filter: view === "played" ? filterInput.value : view,
        q: searchInput.value.trim()
    });
    try {
        const result = await fetchJson(`/api/players?${query}`, { signal: request.signal, cache: "no-store" });
        if (listRequest !== request || leaving) return;
        snapshot = result;
        listPage = result.directory.page;
        renderPlayers();
        if (announce) playerFeedback("playerFeedback", "Players updated.");
        if (moveToResults) id("directoryResults").scrollIntoView({ block: "start" });
    } catch (error) {
        if (request.signal.aborted || leaving) return;
        snapshot = null;
        renderPlayers(`Player directory unavailable. ${error.message}`);
        if (error.status === 403) redirectToLogin();
    } finally {
        if (listRequest === request) {
            listRequest = null;
            id("directoryResults").setAttribute("aria-busy", "false");
            updateControls();
        }
    }
}

function renderPlayers(unavailable = "Player directory unavailable.") {
    const page = snapshot?.directory;
    const online = snapshot?.online.total;
    const enabled = snapshot?.whitelistEnabled;
    const overview = id("onlineOverview");
    overview.textContent = online == null ? "Connection count unavailable" : `${online} online`;
    overview.dataset.tone = online > 0 ? "live" : "unknown";
    id("whitelistState").textContent = enabled == null ? "Unavailable" : enabled ? "On" : "Off";
    id("whitelistState").dataset.tone = enabled ? "live" : "";
    id("setWhitelist").textContent = enabled == null ? "Set whitelist" : enabled ? "Turn off" : "Turn on";
    id("playerNameHint").textContent = snapshot?.onlineMode === false
        ? "Enter the exact in-game username, including capitalization."
        : "Use a username to manage access before a player's first join.";

    const coverage = [coverageMessages[snapshot?.paperRecords]];
    if (snapshot?.tracking === "PARTIAL") coverage.push("Some tracked history is unavailable.");
    if (snapshot?.tracking === "UNAVAILABLE") coverage.push("Session tracking is unavailable.");
    if (snapshot?.tracking === "LOADING") coverage.push("Reading tracked sessions…");
    id("playerCoverage").textContent = coverage.filter(Boolean).join(" ");
    id("playerCoverage").hidden = !id("playerCoverage").textContent;

    const rows = id("playerRows");
    const focusedUuid = rows.contains(document.activeElement) ? document.activeElement.dataset.uuid : null;
    rows.replaceChildren(...(page?.items ?? []).map(playerRow));
    if (focusedUuid && !profileDialog.open) (findRow(focusedUuid) ?? searchInput).focus({ preventScroll: true });
    const empty = id("playerEmpty");
    empty.hidden = !!page?.items.length;
    empty.textContent = page ? emptyPlayers() : unavailable;
    id("directoryColumns").hidden = !empty.hidden;
    id("playerPager").hidden = !page?.total;
    id("playerPage").textContent = page?.total ? `${page.page} / ${page.pageCount} · ${page.total}` : "";
    id("playerPage").setAttribute("aria-label", page ? `Page ${page.page} of ${page.pageCount}, ${page.total} profiles` : "");
}

function emptyPlayers() {
    if (searchInput.value.trim()) return "No profiles match your search.";
    if (view === "whitelist") return "The whitelist is empty.";
    if (view === "banned") return "No active profile bans.";
    if (filterInput.value === "online") return "No players online.";
    if (snapshot.paperRecords === "LOADING" || snapshot.tracking === "LOADING") return "Reading player records…";
    if (snapshot.paperRecords !== "READY" || snapshot.tracking !== "READY") return "No players in the available records.";
    return filterInput.value === "offline" ? "No offline players recorded." : "No player joins recorded yet.";
}

function playerRow(player) {
    const row = document.createElement("li");
    const button = element("button", "directory-row");
    button.type = "button";
    button.dataset.uuid = player.uuid;
    button.setAttribute("aria-label", `Open profile for ${player.name ?? player.uuid}`);
    button.setAttribute("aria-haspopup", "dialog");
    button.addEventListener("click", () => openProfile(player));

    const identity = element("span", "directory-identity");
    identity.append(element("span", "directory-name", player.name ?? "Unknown username"), element("span", "directory-uuid", player.uuid));
    const status = element("span", "directory-state", presence(player));
    status.dataset.tone = player.online ? "live" : "";
    const joined = player.lastJoin;
    const joinedNote = joined?.source === "PAPER_LOGIN" ? "Paper sign-in"
        : joined?.source === "ARCHIVED_LOGIN" ? "Archived sign-in" : "";
    const previousQuit = player.lastDisconnectedAt != null && (player.online || (joined && player.lastDisconnectedAt < joined.at));
    const lastJoin = directoryEvent("Last join", "join", joined?.at, joinedNote);
    const lastQuit = directoryEvent("Last disconnect", "quit", player.lastDisconnectedAt, previousQuit ? "Previous session" : "");
    for (const [key, node] of [["status", status], ["join", lastJoin], ["quit", lastQuit]]) {
        node.id = "player-" + player.uuid + "-" + key;
    }
    button.setAttribute("aria-describedby", [status.id, lastJoin.id, lastQuit.id].join(" "));
    const arrow = element("span", "directory-next", "›");
    arrow.setAttribute("aria-hidden", "true");
    button.append(identity, status, lastJoin, lastQuit, arrow);
    row.append(button);
    return row;
}

function directoryEvent(label, kind, timestamp, note) {
    const cell = element("span", "directory-event directory-" + kind);
    cell.append(element("span", "directory-event-label", label));
    cell.append(timestamp == null ? element("span", "player-note", "Not recorded") : dateNode(timestamp));
    if (note) cell.append(element("span", "player-note", note));
    return cell;
}

function findRow(uuid) {
    return [...id("playerRows").querySelectorAll("[data-uuid]")].find(row => row.dataset.uuid === uuid);
}

function presence(player) {
    if (player.online) return "Online";
    return player.played ? "Offline" : "No play record";
}

function openProfile(player) {
    selected = player.uuid;
    detail = null;
    id("profileName").textContent = player.name ?? "Unknown username";
    id("profileUuid").textContent = player.uuid;
    playerFeedback("profileFeedback", "");
    renderProfile("Loading sessions…");
    profileDialog.showModal();
    loadProfile();
}

async function loadProfile(page = 1) {
    if (!selected || leaving) return;
    detailRequest?.abort();
    const request = new AbortController();
    detailRequest = request;
    updateControls();
    try {
        const result = await fetchJson(`/api/players/${encodeURIComponent(selected)}?page=${page}`, {
            signal: request.signal, cache: "no-store"
        });
        if (detailRequest !== request || !profileDialog.open || leaving) return;
        detail = result;
        renderProfile();
    } catch (error) {
        if (request.signal.aborted || leaving) return;
        detail = null;
        renderProfile(`Profile unavailable. ${error.message}`);
        if (error.status === 403) redirectToLogin();
    } finally {
        if (detailRequest === request) {
            detailRequest = null;
            updateControls();
        }
    }
}

function renderProfile(unavailable = "Session history unavailable.") {
    renderArchivedLogins(detail);
    const player = detail?.player;
    id("profileControls").hidden = !player;
    id("paperActivity").hidden = !player;
    if (player) {
        id("profileName").textContent = player.name ?? "Unknown username";
        id("profileUuid").textContent = player.uuid;
        id("profileState").textContent = [presence(player), player.whitelisted && "Whitelisted", player.banned && "Banned"].filter(Boolean).join(" · ");
        renderProfileActions(player);
        renderPaperActivity();
    }
    const page = detail?.sessions;
    id("sessionRows").replaceChildren(...(page?.items ?? []).map(session => sessionRow(session, player.online)));
    id("sessionNote").textContent = detail ? sessionNote(detail) : unavailable;
    id("sessionPager").hidden = !page || page.pageCount <= 1;
    id("sessionPage").textContent = page ? `${page.page} / ${page.pageCount} · ${page.total}` : "";
    id("sessionPage").setAttribute("aria-label", page ? `Page ${page.page} of ${page.pageCount}, ${page.total} sessions` : "");
}

function renderProfileActions(player) {
    const actions = id("profileActions");
    const focus = actions.contains(document.activeElement) ? document.activeElement.dataset.action : null;
    const buttons = [
        player.whitelisted ? ["whitelist-remove", "Remove from whitelist"] : ["whitelist-add", "Add to whitelist"],
        player.banned ? ["unban", "Unban"] : ["ban", "Ban"]
    ];
    if (player.online) buttons.push(["kick", "Kick"]);
    actions.replaceChildren(...buttons.map(([action, label]) => {
        const button = element("button", "secondary-button", label);
        button.type = "button";
        button.dataset.action = action;
        if (action === "ban" || action === "kick") button.dataset.tone = "danger";
        button.addEventListener("click", () => submitAction({ action, uuid: player.uuid }, player.name ?? player.uuid, true));
        return button;
    }));
    if (focus) (actions.querySelector(`[data-action="${focus}"]`) ?? id("profileName")).focus({ preventScroll: true });
}

function renderPaperActivity() {
    const paper = detail.paper;
    const dates = [];
    if (paper?.firstJoinedAt) dates.push(["First join · Paper record", paper.firstJoinedAt]);
    if (paper?.lastLoginAt) dates.push(["Last login · Paper record", paper.lastLoginAt]);
    if (paper?.savedAt) dates.push(["Last save · Paper metadata", paper.savedAt]);
    if (!paper?.savedAt && paper?.fileModifiedAt) dates.push(["File modified · approximate", paper.fileModifiedAt]);
    id("paperDates").replaceChildren(...dates.map(([label, timestamp]) => {
        const row = document.createElement("div");
        const value = document.createElement("dd");
        value.append(dateNode(timestamp));
        row.append(element("dt", "", label), value);
        return row;
    }));
    const empty = id("paperDatesEmpty");
    empty.hidden = dates.length > 0;
    empty.textContent = coverageMessages[detail.paperRecords] ?? "No saved Paper dates for this UUID.";
}

function sessionNote(profile) {
    const parts = [];
    if (profile.tracking === "UNAVAILABLE") return "Session history unavailable.";
    if (profile.tracking === "LOADING" && !profile.sessions.total) return "Reading tracked sessions…";
    if (profile.tracking === "PARTIAL") parts.push("Some tracked history is unavailable.");
    if (profile.firstTrackedJoinAt) parts.push(`First tracked join ${dateFormat.format(profile.firstTrackedJoinAt)}.`);
    if (profile.truncated) parts.push("Showing the 100 most recent sessions.");
    if (!profile.sessions.total) parts.push("No tracked sessions for this UUID yet.");
    return parts.join(" ");
}

function sessionRow(session, online) {
    const row = element("li", "");
    row.dataset.active = String(session.end === "ACTIVE" && online);
    const start = element("p", "", session.start === "JOIN" ? "Joined " : "First observed online ");
    start.append(dateNode(session.at));
    const end = element("p", "session-ended");
    if (session.end === "QUIT") {
        end.append("Left ", dateNode(session.endedAt));
        if (session.start === "JOIN" && session.endedAt >= session.at) {
            end.append(` · ${formatDuration(session.endedAt - session.at)}`);
        }
    } else if (session.end === "SERVER_STOP" || session.end === "TRACKING_STOPPED") {
        end.append(session.end === "SERVER_STOP" ? "Server stopped tracking " : "Plugin stopped tracking ", dateNode(session.endedAt));
    } else {
        end.textContent = session.end === "ACTIVE" && online ? "Connected" : "Interrupted · end time unknown";
    }
    row.append(start, end);
    return row;
}

function formatDuration(millis) {
    const minutes = Math.floor(millis / 60000);
    if (minutes < 1) return "Under 1 min";
    if (minutes < 60) return `${minutes} min`;
    return `${Math.floor(minutes / 60)} hr ${minutes % 60} min`;
}

function dateNode(timestamp) {
    const time = new Date(timestamp);
    const elementNode = element("time", "", dateFormat.format(time));
    elementNode.dateTime = time.toISOString();
    return elementNode;
}

function submitAction(request, name, fromProfile = false) {
    const prompts = {
        ban: `Ban ${name}? Paper will request a disconnect if they are online.`,
        kick: `Kick ${name} from the server?`,
        "whitelist-remove": snapshot?.whitelistEnabled ? `Remove ${name} from the whitelist? Paper may prevent them from rejoining.` : null
    };
    if (prompts[request.action] && !window.confirm(prompts[request.action])) return;
    applyChange(request, fromProfile);
}

async function applyChange(request, fromProfile = false) {
    if (changing || leaving) return;
    changing = true;
    const feedback = fromProfile ? "profileFeedback" : "playerFeedback";
    const focus = document.activeElement;
    const profileAction = focus?.dataset.action;
    playerFeedback(feedback, "Applying player change…");
    updateControls();
    try {
        const result = await fetchJson("/api/players", { method: "POST", body: JSON.stringify(request) });
        if (request.name) id("playerName").value = "";
        await Promise.all([loadPlayers(), fromProfile && profileDialog.open ? loadProfile(detail?.sessions.page ?? 1) : null]);
        playerFeedback(fromProfile && !profileDialog.open ? "playerFeedback" : feedback, result.message);
    } catch (error) {
        if (error.status === 403 && /session expired|unauthorized/i.test(error.message)) redirectToLogin();
        else playerFeedback(fromProfile && !profileDialog.open ? "playerFeedback" : feedback, error.message, true);
    } finally {
        changing = false;
        updateControls();
        if (document.activeElement === document.body || document.activeElement === profileDialog) {
            const replacement = profileAction && profileDialog.open
                ? id("profileActions").querySelector(`[data-action="${profileAction}"]`) ?? id("profileName")
                : focus;
            if (replacement?.isConnected && !replacement.matches(":disabled")) replacement.focus({ preventScroll: true });
        }
    }
}

async function logOut() {
    if (changing || leaving) return;
    changing = true;
    updateControls();
    try {
        await fetchJson("/api/auth/logout", { method: "POST" });
        redirectToLogin();
    } catch (error) {
        playerFeedback("playerFeedback", error.message, true);
        changing = false;
        updateControls();
    }
}

function redirectToLogin() {
    leaving = true;
    window.location.replace("/login");
}

function updateControls() {
    const directoryPage = snapshot?.directory;
    const timeline = detail?.sessions;
    id("refreshPlayers").disabled = !!listRequest || changing;
    id("playerLogout").disabled = changing;
    id("playerFormFields").disabled = changing || !snapshot;
    id("setWhitelist").disabled = changing || !snapshot;
    id("previousPlayers").disabled = !!listRequest || !directoryPage || directoryPage.page <= 1;
    id("nextPlayers").disabled = !!listRequest || !directoryPage || directoryPage.page >= directoryPage.pageCount;
    id("previousSessions").disabled = !!detailRequest || changing || !timeline || timeline.page <= 1;
    id("nextSessions").disabled = !!detailRequest || changing || !timeline || timeline.page >= timeline.pageCount;
    for (const button of id("profileActions").querySelectorAll("button")) {
        button.disabled = !!detailRequest || changing;
    }
}

function playerFeedback(target, message, error = false) {
    const feedback = id(target);
    feedback.textContent = message;
    feedback.dataset.tone = error ? "error" : "info";
    feedback.hidden = !message;
}

function element(tag, className, text) {
    const node = document.createElement(tag);
    if (className) node.className = className;
    if (text) node.textContent = text;
    return node;
}
