import { fetchJson, formatRelativeTime, showToast } from "/assets/shared.js";

const id = name => document.getElementById(name);
const output = id("consoleOutput");
const placeholder = id("consolePlaceholder");
const commandForm = id("commandForm");
const commandInput = id("commandInput");
const sendButton = id("sendButton");
const inlineStatus = id("inlineStatus");
const connectionBadge = id("connectionBadge");
const resumeButton = id("scrollBadge");
const reconnectButton = id("reconnectButton");
const clearButton = id("clearButton");
const wrapButton = id("wrapButton");
const logoutButton = id("logoutButton");
const panelToggle = id("panelToggle");
const drawer = id("healthDrawer");
const statusRail = id("statusRail");
const compactLayout = window.matchMedia("(max-width: 980px)");

let socket = null;
let reconnectTimer = null;
let activeStatus = null;
let autoScroll = true;
const commandHistory = [];
let historyCursor = -1;
let commandDraft = "";

syncRail();
compactLayout.addEventListener("change", syncRail);
boot();

async function boot() {
    try {
        activeStatus = await fetchJson("/api/status", { method: "GET" });
        if (!activeStatus.configured) {
            window.location.replace("/setup");
            return;
        }
        if (!activeStatus.authenticated) {
            window.location.replace("/login");
            return;
        }

        hydrateStatus(activeStatus);
        setWrap(activeStatus.ui.defaultWrapMode);
        if (!socket) connectSocket();
    } catch (error) {
        setStatus(error.message, "error");
        setConnectionState("Unavailable", "warning");
    }
}

function hydrateStatus(status) {
    id("endpointValue").textContent = `${status.bindAddress}:${status.port}`;
    id("serverValue").textContent = `${status.serverName} ${status.minecraftVersion}`;
    id("sessionValue").textContent = formatRelativeTime(status.sessionExpiresAtEpochMillis);
    id("bufferValue").textContent = `${status.ui.maxBufferedLines} lines`;
}

function syncRail() {
    const focused = document.activeElement;
    if (compactLayout.matches) {
        id("drawerBody").append(statusRail);
        if (statusRail.contains(focused)) panelToggle.focus({ preventScroll: true });
    } else {
        const wasOpen = drawer.open;
        drawer.close();
        panelToggle.setAttribute("aria-expanded", "false");
        id("railSlot").append(statusRail);
        if (wasOpen && !id("healthHistoryDialog").open) {
            const target = statusRail.contains(focused) ? focused : id("openHealthHistory");
            target.focus({ preventScroll: true });
        }
    }
}

function connectSocket() {
    window.clearTimeout(reconnectTimer);
    const previous = socket;
    setConnectionState("Connecting");
    setStatus("Connecting to the console…");
    const protocol = window.location.protocol === "https:" ? "wss" : "ws";
    const connection = new WebSocket(`${protocol}://${window.location.host}/ws/console`);
    socket = connection;
    previous?.close();
    updateRunButton();

    connection.addEventListener("open", () => {
        if (socket !== connection) return;
        setStatus("Ready for commands.");
        setConnectionState("Live", "live");
        updateRunButton();
    });

    connection.addEventListener("message", event => {
        if (socket === connection) handleSocketMessage(JSON.parse(event.data));
    });

    connection.addEventListener("close", () => {
        if (socket !== connection) return;
        setConnectionState("Offline", "warning");
        setStatus("Disconnected. Reconnecting shortly…");
        updateRunButton();
        reconnectTimer = window.setTimeout(connectSocket, 1500);
    });

    connection.addEventListener("error", () => {
        if (socket !== connection) return;
        setConnectionState("Offline", "warning");
        setStatus("Connection lost. Waiting to reconnect…", "error");
        updateRunButton();
    });
}

function handleSocketMessage(message) {
    switch (message.type) {
        case "history":
            output.replaceChildren(...message.payload.slice(-activeStatus.ui.maxBufferedLines).map(renderLine));
            setPlaceholder("Waiting for console output…");
            resumeLive();
            break;
        case "log":
            output.append(renderLine(message.payload));
            if (output.childElementCount > activeStatus.ui.maxBufferedLines) {
                const oldest = output.firstElementChild;
                const scrollTop = output.scrollTop - oldest.getBoundingClientRect().height;
                oldest.remove();
                if (!autoScroll) output.scrollTop = Math.max(0, scrollTop);
            }
            placeholder.hidden = true;
            if (autoScroll) stickToBottom();
            break;
        case "status":
            setStatus(message.payload.state === "alive" ? "Connection healthy." : "Ready for commands.");
            break;
        case "error":
            setStatus(message.payload.message, "error");
            break;
        default:
            break;
    }
}

function renderLine(entry) {
    const row = document.createElement("article");
    row.className = "console-line";
    row.dataset.source = entry.source;
    row.dataset.level = entry.level.toUpperCase();

    const metadata = document.createElement("div");
    metadata.className = "console-line-meta";
    if (activeStatus?.ui.showTimestamps && entry.timestamp) {
        const timestamp = document.createElement("span");
        timestamp.className = "console-line-timestamp";
        timestamp.textContent = entry.timestamp;
        metadata.append(timestamp);
    }
    const level = document.createElement("span");
    level.className = "console-line-level";
    level.textContent = entry.level;
    metadata.append(level);

    const text = document.createElement("div");
    text.className = "console-line-text";
    text.textContent = entry.text;

    const copyButton = document.createElement("button");
    copyButton.className = "console-line-copy";
    copyButton.type = "button";
    copyButton.textContent = "Copy";
    copyButton.setAttribute("aria-label", "Copy log line");
    copyButton.addEventListener("click", () => copyLine(entry.text));

    row.append(metadata, text, copyButton);
    return row;
}

async function copyLine(text) {
    try {
        if (navigator.clipboard?.writeText) {
            await navigator.clipboard.writeText(text);
        } else {
            // A plain HTTP LAN origin may only allow copying from a selected field.
            const selection = document.createElement("textarea");
            selection.className = "visually-hidden";
            selection.readOnly = true;
            selection.value = text;
            const focused = document.activeElement;
            document.body.append(selection);
            try {
                selection.select();
                if (!document.execCommand("copy")) throw new Error("Copy failed");
            } finally {
                selection.remove();
                focused?.focus({ preventScroll: true });
            }
        }
        showToast("Log line copied.");
    } catch {
        showToast("Couldn’t copy the log line.", "error");
    }
}

function setConnectionState(label, tone = "") {
    connectionBadge.textContent = label;
    connectionBadge.dataset.tone = tone;
}

function setStatus(message, tone = "") {
    inlineStatus.textContent = message;
    inlineStatus.dataset.tone = tone;
}

function setPlaceholder(message) {
    placeholder.textContent = message;
    placeholder.hidden = output.childElementCount > 0;
}

function stickToBottom() {
    output.scrollTop = output.scrollHeight;
}

function resumeLive() {
    autoScroll = true;
    resumeButton.hidden = true;
    stickToBottom();
}

function setWrap(enabled) {
    output.classList.toggle("wrap-enabled", enabled);
    wrapButton.setAttribute("aria-pressed", String(enabled));
    if (autoScroll) stickToBottom();
}

function updateRunButton() {
    sendButton.disabled = socket?.readyState !== WebSocket.OPEN || !commandInput.value.trim();
}

function updateComposer() {
    commandInput.style.height = "auto";
    commandInput.style.height = `${commandInput.scrollHeight}px`;
    updateRunButton();
}

commandInput.addEventListener("input", () => {
    historyCursor = -1;
    updateComposer();
});

commandInput.addEventListener("keydown", event => {
    if (event.isComposing) return;

    if (event.key === "Enter" && !event.shiftKey) {
        event.preventDefault();
        commandForm.requestSubmit();
        return;
    }

    if (event.key === "ArrowUp" && commandHistory.length > 0 && commandInput.selectionStart === 0 && commandInput.selectionEnd === 0) {
        event.preventDefault();
        if (historyCursor === -1) commandDraft = commandInput.value;
        historyCursor = Math.min(commandHistory.length - 1, historyCursor + 1);
        commandInput.value = commandHistory[commandHistory.length - 1 - historyCursor];
        commandInput.setSelectionRange(0, 0);
        updateComposer();
    }

    if (event.key === "ArrowDown" && historyCursor >= 0) {
        event.preventDefault();
        historyCursor -= 1;
        commandInput.value = historyCursor >= 0 ? commandHistory[commandHistory.length - 1 - historyCursor] : commandDraft;
        const cursor = historyCursor >= 0 ? 0 : commandDraft.length;
        commandInput.setSelectionRange(cursor, cursor);
        updateComposer();
    }
});

commandForm.addEventListener("submit", event => {
    event.preventDefault();

    const command = commandInput.value.trimEnd();
    if (!command) return;
    if (!socket || socket.readyState !== WebSocket.OPEN) {
        setStatus("The command is still in the field. Wait for the console to reconnect.", "error");
        return;
    }

    commandHistory.push(command);
    if (commandHistory.length > 100) commandHistory.shift();
    historyCursor = -1;
    commandDraft = "";

    socket.send(JSON.stringify({ type: "command", command }));
    commandInput.value = "";
    updateComposer();
    setStatus("Command sent.");
});

output.addEventListener("scroll", () => {
    const distanceFromBottom = output.scrollHeight - output.scrollTop - output.clientHeight;
    autoScroll = distanceFromBottom < 24;
    resumeButton.hidden = autoScroll;
});

new ResizeObserver(() => {
    if (autoScroll) stickToBottom();
}).observe(output);

resumeButton.addEventListener("click", () => {
    resumeLive();
    output.focus({ preventScroll: true });
});

reconnectButton.addEventListener("click", () => {
    drawer.close();
    if (activeStatus) connectSocket();
    else boot();
});

clearButton.addEventListener("click", () => {
    output.replaceChildren();
    setPlaceholder("Local view cleared. Waiting for new output…");
    resumeLive();
    setStatus("Local view cleared.");
});

wrapButton.addEventListener("click", () => {
    setWrap(!output.classList.contains("wrap-enabled"));
});

logoutButton.addEventListener("click", async () => {
    logoutButton.disabled = true;
    try {
        await fetchJson("/api/auth/logout", { method: "POST", body: JSON.stringify({}) });
        window.location.replace("/login");
    } catch (error) {
        drawer.close();
        setStatus(error.message, "error");
        logoutButton.disabled = false;
    }
});

panelToggle.addEventListener("click", () => {
    drawer.showModal();
    panelToggle.setAttribute("aria-expanded", "true");
});

drawer.addEventListener("close", () => {
    if (drawer.open) return;
    panelToggle.setAttribute("aria-expanded", "false");
    if (compactLayout.matches) panelToggle.focus({ preventScroll: true });
});

drawer.addEventListener("click", event => {
    if (event.target === drawer) drawer.close();
});

// On mobile browsers where the keyboard overlays the layout, size the workspace to the visible area.
const viewport = window.visualViewport;
viewport?.addEventListener("resize", () => {
    const keyboardOverlays = compactLayout.matches && viewport.scale === 1 && window.innerHeight - viewport.height > 64;
    if (keyboardOverlays) {
        document.body.style.setProperty("--app-height", `${viewport.height}px`);
    } else {
        document.body.style.removeProperty("--app-height");
    }
});
