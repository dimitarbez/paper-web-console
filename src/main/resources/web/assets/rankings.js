const awards = {
    active: {name:"Just Five More Minutes", metric:"Most active time",
        detail:"Time played in completed sessions, minus tracked AFK.", empty:"No active time recorded."},
    pvp: {name:"Duel Club", metric:"Most PvP kills",
        detail:"Player defeats that Plan recorded. Mobs don’t count.", empty:"No player-versus-player kills recorded."},
    mob: {name:"Monster Cleanup Crew", metric:"Most mob kills",
        detail:"Mob defeats recorded in completed sessions.", empty:"No mob kills recorded."},
    visits: {name:"Back Already?", metric:"Most completed visits",
        detail:"Completed sessions. A reconnect can count as another visit.", empty:"No completed visits recorded."},
    deaths: {name:"Respawn Regulars", metric:"Most deaths",
        detail:"Player deaths recorded in completed sessions, regardless of cause.", empty:"No deaths recorded."}
};
const count = new Intl.NumberFormat();
function el(tag, cls, text) {
    const node = document.createElement(tag);
    if (cls) node.className = cls;
    if (text !== undefined) node.textContent = text;
    return node;
}
function playtime(s) {
    const hours=Math.floor(s/3600), min=Math.floor(s/60)%60, secs=s%60;
    return [hours?count.format(hours)+"h":"",min?min+"m":"",secs?secs+"s":""].filter(Boolean).join(" ");
}
function rankRow(rank, metric) {
    const row=el("li","rank-row");
    const span=el("span","rank-place"),place=el("span",null,"#"+rank.place);
    place.setAttribute("aria-hidden","true");
    span.append(place,el("span","visually-hidden","Rank "+rank.place));
    row.dataset.place=String(rank.place);
    const player=el("span","rank-player",rank.name);
    if(rank.tiedPlayers>1){
        const tied=el("span","rank-tie"),symbol=el("span",null,"Tie");
        symbol.setAttribute("aria-hidden","true");
        tied.append(symbol,el("span","visually-hidden","Shared rank with "+(rank.tiedPlayers-1)
            +" other player"+(rank.tiedPlayers===2?"":"s")));
        player.append(" ",tied);
    }
    const score=el("span","rank-score",metric==="active"?playtime(rank.value):count.format(rank.value));
    row.append(span,player,score);
    return row;
}
function rankingCard(board) {
    const spec=awards[board.metric],card=el("section","report-card ranking-card");
    card.append(el("p","ranking-metric",spec.metric),el("h3",null,spec.name),el("p","ranking-description",spec.detail));
    if (!board.entries.length) {
        card.append(el("p","rank-empty",spec.empty));
        return card;
    }
    const rows=el("ol","rank-rows");
    rows.setAttribute("role","list");
    rows.setAttribute("aria-label",spec.metric+" rankings");
    for(const rank of board.entries.slice(0,5)) rows.append(rankRow(rank,board.metric));
    card.append(rows);
    if (board.entries.length>5) {
        const details=el("details","report-details rank-more"),more=el("ol","rank-rows");
        more.setAttribute("role","list");
        more.setAttribute("aria-label",spec.metric+" continued");
        for(const rank of board.entries.slice(5)) more.append(rankRow(rank,board.metric));
        const hidden=board.entries.length-5;
        details.append(el("summary",null,"Show "+hidden+" more"),more);
        card.append(details);
    }
    if(board.omittedAtCutoff){
        card.append(el("p","rank-foot",count.format(board.omittedAtCutoff)
            +" more "+(board.omittedAtCutoff===1?"player shares":"players share")+" the last displayed rank."));
    }
    if(board.scoredPlayers>board.entries.length+board.omittedAtCutoff)
        card.append(el("p","rank-foot",count.format(board.scoredPlayers)+" players scored in this period."));
    return card;
}
export function rankingView(report) {
    const view=el("section","rankings-view");
    const header=el("div","rankings-heading");
    header.append(el("p","eyebrow","Server awards"),el("h2",null,"Who made the leaderboard?"),
        el("p","ranking-coverage",report.completedSessions
            ? count.format(report.completedSessions)+" completed sessions across "+report.daysWithSessions
                +" of "+report.days+" days · UTC"
            : "No completed sessions recorded in this period. PvP uses its own event history."));
    const boards=el("div","ranking-grid");
    for(const board of report.boards) if(awards[board.metric]) boards.append(rankingCard(board));
    const note=el("details","report-details");
    note.append(el("summary",null,"How rankings work"),
        el("p",null,"Rankings use the selected complete UTC days. Today and open sessions are not included. Plan records active time, mob kills, visits and deaths against the session’s start date; PvP uses the date each kill occurred. Equal scores share a place. Only positive recorded scores are ranked. Top 10 places are shown, with up to 20 names per board."));
    view.append(header,boards,note);
    return view;
}
