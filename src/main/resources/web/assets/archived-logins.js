const dateTime = new Intl.DateTimeFormat(undefined, { dateStyle: "medium", timeStyle: "short" });
const pageSize = 25;

export function renderArchivedLogins(detail) {
    const section = document.getElementById("archiveActivity");
    const label = document.getElementById("archiveTitle");
    const note = document.getElementById("archiveNote");
    const list = document.getElementById("archiveRows");
    const more = document.getElementById("archiveMore");
    const times = Array.isArray(detail?.archivedLogins)
        ? detail.archivedLogins.filter(time => Number.isFinite(time) && time > 0 && time < 8.64e15)
        : [];
    section.hidden = times.length === 0;
    list.replaceChildren();
    more.hidden = true;
    more.onclick = null;
    if (!times.length) { section.open = false; return; }
    label.textContent = `Archived sign-ins (${times.length})`;
    note.textContent = "Matched to the player's UUID in retained Paper logs. End times and duration are not known."
        + (detail.archivesPartial ? " Some archive files could not be read." : "");
    let displayed = 0;
    function appendPage() {
        for (const value of times.slice(displayed, displayed + pageSize)) {
            const date = new Date(value);
            const row = document.createElement("li");
            const time = document.createElement("time");
            time.dateTime = date.toISOString();
            time.textContent = dateTime.format(date);
            row.append(time);
            list.append(row);
        }
        displayed = Math.min(times.length, displayed + pageSize);
        more.hidden = displayed >= times.length;
    }
    more.onclick = appendPage;
    appendPage();
}
