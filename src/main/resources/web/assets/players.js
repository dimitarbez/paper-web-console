import { fetchJson } from "/assets/shared.js";

const dialog = document.getElementById("playerDialog");
const openButton = document.getElementById("openPlayers");
const refreshButton = document.getElementById("refreshPlayers");
const whitelistState = document.getElementById("whitelistState");
const whitelistButton = document.getElementById("setWhitelist");
const form = document.getElementById("playerForm");
const formFields = document.getElementById("playerFormFields");
const nameInput = document.getElementById("playerName");
const profileHint = document.getElementById("playerProfileHint");
const feedback = document.getElementById("playerFeedback");
const closeButton = dialog.querySelector("button[autofocus]");
const lists = {
    online: { title: "Online players", empty: "No players online.", actions: [["whitelist-add", "Whitelist"], ["ban", "Ban"]] },
    whitelist: { title: "Whitelisted players", empty: "The whitelist is empty.", actions: [["whitelist-remove", "Remove"]] },
    bans: { title: "Profile bans", empty: "No active profile bans.", actions: [["unban", "Unban"]] }
};

let snapshot = null;
let busy = false;

openButton.addEventListener("click", () => {
    dialog.showModal();
    refresh();
});

dialog.addEventListener("close", () => {
    if (!dialog.open) openButton.focus({ preventScroll: true });
});

refreshButton.addEventListener("click", () => refresh());
whitelistButton.addEventListener("click", () => {
    const enabled = !snapshot.whitelistEnabled;
    const prompt = enabled
        ? "Turn the server whitelist on? Paper will restrict who can join."
        : "Turn the server whitelist off? Anyone who passes Paper's other login checks can join.";
    if (window.confirm(prompt)) {
        change({ action: "whitelist-set", enabled });
    }
});

form.addEventListener("submit", event => {
    event.preventDefault();
    const action = event.submitter?.value ?? "whitelist-add";
    const name = nameInput.value;
    submitPlayerAction({ action, name }, name);
});

function submitPlayerAction(request, name) {
    if (request.action === "ban" && !window.confirm(`Ban ${name}? This can disconnect their current session.`)) {
        return;
    }
    if (request.action === "whitelist-remove" && snapshot.whitelistEnabled
        && !window.confirm(`Remove ${name} from the whitelist? Paper may prevent them from rejoining.`)) {
        return;
    }
    change(request);
}

function refresh(overrides) {
    run("Loading player lists…", async () => {
        await loadPlayers(overrides);
        showFeedback("Player lists updated.");
    });
}

function change(request) {
    run("Applying player change…", async () => {
        const result = await fetchJson("/api/players", { method: "POST", body: JSON.stringify(request) });
        if (request.name) {
            nameInput.value = "";
        }
        try {
            await loadPlayers();
            showFeedback(result.message);
        } catch (error) {
            showFeedback(`${result.message} Refresh failed. ${error.message}`, true);
        }
    });
}

async function run(message, work) {
    if (busy) {
        return;
    }
    const focused = dialog.contains(document.activeElement) ? document.activeElement : null;
    const controlLabel = focused?.getAttribute("aria-label");
    const section = focused?.closest("[data-player-list]");
    busy = true;
    updateControls();
    showFeedback(message);
    try {
        await work();
    } catch (error) {
        showFeedback(error.message, true);
    } finally {
        busy = false;
        updateControls();
        if (dialog.open && focused && document.activeElement === document.body) {
            const replacement = controlLabel && section
                ? [...section.querySelectorAll("button:enabled")].find(button => button.getAttribute("aria-label") === controlLabel)
                : null;
            const target = focused.isConnected && !focused.matches(":disabled")
                ? focused
                : replacement ?? section?.querySelector("h3") ?? closeButton;
            target.focus({ preventScroll: true });
        }
    }
}

async function loadPlayers(overrides = {}) {
    const query = new URLSearchParams(Object.keys(lists).map(key => [
        `${key}Page`, overrides[key] ?? snapshot?.[key].page ?? 1
    ]));
    try {
        snapshot = await fetchJson(`/api/players?${query}`);
    } catch (error) {
        snapshot = null;
        throw error;
    } finally {
        render();
    }
}

function showFeedback(message, error = false) {
    feedback.textContent = message;
    feedback.dataset.tone = error ? "error" : "info";
}

function updateControls() {
    refreshButton.disabled = busy;
    whitelistButton.disabled = busy || !snapshot;
    formFields.disabled = busy || !snapshot;
    for (const button of dialog.querySelectorAll("[data-player-control]")) {
        button.disabled = busy || !snapshot || button.hasAttribute("data-page-boundary");
    }
}

function render() {
    const enabled = snapshot?.whitelistEnabled;
    whitelistState.textContent = enabled == null ? "Unknown" : enabled ? "On" : "Off";
    whitelistState.dataset.tone = enabled === true ? "live" : "";
    whitelistButton.textContent = enabled == null ? "Set whitelist" : enabled ? "Turn off" : "Turn on";
    profileHint.textContent = snapshot?.onlineMode === false
        ? "In offline mode, enter the exact in-game username, including capitalization."
        : "";

    for (const [key, config] of Object.entries(lists)) {
        const section = dialog.querySelector(`[data-player-list="${key}"]`);
        const page = snapshot?.[key];
        const count = section.querySelector(".player-count");
        count.hidden = !page;
        count.textContent = page?.total ?? "";
        const list = section.querySelector("ul");
        const pager = section.querySelector(".player-pager");
        list.replaceChildren();
        pager.replaceChildren();
        pager.hidden = !page || page.pageCount === 1;
        if (!page || page.items.length === 0) {
            const empty = document.createElement("li");
            empty.className = "player-hint";
            empty.textContent = page ? config.empty : "List unavailable.";
            list.append(empty);
            continue;
        }
        for (const player of page.items) {
            list.append(renderPlayer(player, config.actions));
        }
        if (!pager.hidden) {
            const previous = playerButton("Prev", `Previous page of ${config.title}`, () => refresh({ [key]: page.page - 1 }));
            previous.toggleAttribute("data-page-boundary", page.page <= 1);
            const indicator = document.createElement("span");
            indicator.textContent = `${page.page} / ${page.pageCount}`;
            indicator.setAttribute("aria-label", `Page ${page.page} of ${page.pageCount}`);
            const next = playerButton("Next", `Next page of ${config.title}`, () => refresh({ [key]: page.page + 1 }));
            next.toggleAttribute("data-page-boundary", page.page >= page.pageCount);
            pager.append(previous, indicator, next);
        }
    }
}

function renderPlayer(player, actions) {
    const row = document.createElement("li");
    row.className = "player-row";
    const name = document.createElement("span");
    name.textContent = player.name ?? player.uuid;
    name.title = player.uuid;
    const buttons = document.createElement("div");
    buttons.className = "player-buttons";
    for (const [action, label] of actions) {
        buttons.append(playerButton(label, `${label} ${name.textContent}`, () => {
            submitPlayerAction({ action, uuid: player.uuid }, name.textContent);
        }));
    }
    row.append(name, buttons);
    return row;
}

function playerButton(label, accessibleLabel, click) {
    const button = document.createElement("button");
    button.type = "button";
    button.className = "secondary-button";
    button.dataset.playerControl = "";
    button.disabled = busy;
    button.textContent = label;
    button.setAttribute("aria-label", accessibleLabel);
    button.addEventListener("click", click);
    return button;
}
