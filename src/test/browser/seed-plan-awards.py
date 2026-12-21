"""Seed only a stopped, loopback-only synthetic Paper fixture initialized by Plan.

Usage: cd DISPOSABLE_FIXTURE && python3 PAPER_WEB_CONSOLE/src/test/browser/seed-plan-awards.py
The fixture must have .fixture-password and a Plan config with its webserver disabled.
"""
from pathlib import Path
import re
import sqlite3
import time

p = Path.cwd()
assert (p / ".fixture-password").is_file(), "Refusing to seed a server without the test marker."
props = (p / "server.properties").read_text()
assert re.search(r"(?m)^server-ip=(127\.0\.0\.1|localhost)$", props), "Refusing to seed a non-loopback server."
config = (p / "plugins/Plan/config.yml").read_text()
assert re.search(r"(?mi)^\s*Disable_Webserver:\s*true\s*$", config), "Plan web server must be disabled."
assert (p / "plugins/Plan/database.db").is_file(), "Boot Plan once to initialize its schema."

day = 86_400_000
h = day // 24
today = int(time.time() * 1000) // day * day
started = today - 5 * day
people = {
    "AwardBirch": ("7bef444d-b971-42b5-9aa0-388d50c02851", 48*h, 0, 42, 3),
    "AwardFir": ("7bef444d-b971-42b5-9aa0-388d50c02852", 50*h, 2*h, 73, 5),
    "AwardMoss": ("7bef444d-b971-42b5-9aa0-388d50c02853", 58*h, 51*h, 4096, 23),
}
with sqlite3.connect(p / "plugins/Plan/database.db") as db:
    servers = db.execute("SELECT id,uuid FROM plan_servers WHERE is_installed=1 AND is_proxy=0").fetchall()
    assert len(servers) == 1, "Fixture should have one installed local Plan server."
    server, server_uuid = servers[0]
    for name,(uid,played,afk,mobs,deaths) in people.items():
        db.execute("INSERT OR IGNORE INTO plan_users(uuid,name,registered) VALUES(?,?,?)", (uid,name,started))
        row = db.execute("SELECT id,name FROM plan_users WHERE uuid=?", (uid,)).fetchone()
        assert row[1] == name, "A synthetic UUID matched a different name."
        user = row[0]
        known = db.execute("SELECT id FROM plan_sessions WHERE user_id=? AND server_id=?", (user,server)).fetchone()
        if known:
            continue
        db.execute("""
            INSERT INTO plan_sessions(user_id,server_id,session_start,session_end,afk_time,mob_kills,deaths)
            VALUES(?,?,?,?,?,?,?)
        """,(user,server,started,started+played,afk,mobs,deaths))
        session = db.execute("SELECT last_insert_rowid()").fetchone()[0]
        if name=="AwardMoss":
            for i in range(4):
                db.execute("""
                    INSERT INTO plan_kills(killer_uuid,victim_uuid,server_uuid,date,session_id,weapon) VALUES(?,?,?,?,?,?)
                """,(uid,people["AwardBirch"][0],server_uuid,started+h+i,session,"STONE_SWORD"))
print("Seeded three synthetic leaderboard profiles on the marked disposable server.")
