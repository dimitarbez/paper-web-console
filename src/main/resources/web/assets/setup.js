import { fetchJson } from "/assets/shared.js";

const form = document.getElementById("setupForm");
const tokenInput = document.getElementById("tokenInput");
const passwordInput = document.getElementById("passwordInput");
const statusNode = document.getElementById("setupStatus");
const submitButton = form.querySelector("button[type=submit]");

const tokenFromQuery = new URL(window.location.href).searchParams.get("token");
if (tokenFromQuery) {
    tokenInput.value = tokenFromQuery;
    statusNode.textContent = "Setup token loaded from the link.";
}

form.addEventListener("submit", async event => {
    event.preventDefault();
    if (submitButton.disabled) return;
    submitButton.disabled = true;
    statusNode.dataset.tone = "";
    statusNode.textContent = "Creating admin password…";

    try {
        await fetchJson("/api/setup", {
            method: "POST",
            body: JSON.stringify({
                token: tokenInput.value.trim(),
                password: passwordInput.value
            })
        });

        statusNode.textContent = "Setup complete. Opening console…";
        window.location.replace("/");
    } catch (error) {
        statusNode.textContent = error.message;
        statusNode.dataset.tone = "error";
        submitButton.disabled = false;
    }
});
