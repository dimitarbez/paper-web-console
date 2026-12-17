import { fetchJson } from "/assets/shared.js";

const form = document.getElementById("loginForm");
const passwordInput = document.getElementById("passwordInput");
const statusNode = document.getElementById("loginStatus");
const submitButton = form.querySelector("button[type=submit]");
let submitted = false;

boot();

async function boot() {
    try {
        const status = await fetchJson("/api/status", { method: "GET" });
        if (!status.configured) {
            window.location.replace("/setup");
            return;
        }
        if (status.authenticated) {
            window.location.replace("/");
            return;
        }
        if (!submitted) {
            statusNode.textContent = `${status.serverName} · Minecraft ${status.minecraftVersion}`;
        }
    } catch (error) {
        if (!submitted) {
            statusNode.textContent = error.message;
            statusNode.dataset.tone = "error";
        }
    }
}

form.addEventListener("submit", async event => {
    event.preventDefault();
    if (submitButton.disabled) return;
    submitted = true;
    submitButton.disabled = true;
    statusNode.dataset.tone = "";
    statusNode.textContent = "Verifying password…";

    try {
        await fetchJson("/api/auth/login", {
            method: "POST",
            body: JSON.stringify({ password: passwordInput.value })
        });

        statusNode.textContent = "Authenticated. Opening console…";
        window.location.replace("/");
    } catch (error) {
        statusNode.textContent = error.message;
        statusNode.dataset.tone = "error";
        submitButton.disabled = false;
        passwordInput.focus();
        passwordInput.select();
    }
});
