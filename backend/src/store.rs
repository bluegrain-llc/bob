use rusqlite::{Connection, params};
use serde_json::{Value, json};
use std::{path::Path, sync::Mutex};
use uuid::Uuid;

pub(crate) struct Store(pub Mutex<Connection>);
impl Store {
    pub fn open(path: &Path, token_hash: &[u8]) -> anyhow::Result<Self> {
        if let Some(parent) = path.parent() {
            std::fs::create_dir_all(parent)?;
        }
        let db = Connection::open(path)?;
        #[cfg(unix)]
        {
            use std::os::unix::fs::PermissionsExt;
            std::fs::set_permissions(path, std::fs::Permissions::from_mode(0o600))?;
        }
        db.execute_batch("PRAGMA journal_mode=WAL; PRAGMA foreign_keys=ON;
          CREATE TABLE IF NOT EXISTS users(id TEXT PRIMARY KEY, token_hash BLOB UNIQUE NOT NULL);
          CREATE TABLE IF NOT EXISTS vehicles(owner TEXT NOT NULL, id TEXT NOT NULL, name TEXT NOT NULL, dataset TEXT NOT NULL, year INTEGER NOT NULL, PRIMARY KEY(owner,id));
          CREATE TABLE IF NOT EXISTS capture_uploads(owner TEXT NOT NULL, id TEXT NOT NULL, fingerprint TEXT NOT NULL, receipt TEXT, PRIMARY KEY(owner,id));
          CREATE TABLE IF NOT EXISTS devices(owner TEXT NOT NULL, id TEXT NOT NULL, revision INTEGER NOT NULL DEFAULT 0, selected TEXT, PRIMARY KEY(owner,id));
          CREATE TABLE IF NOT EXISTS sessions(owner TEXT NOT NULL, id TEXT NOT NULL, title TEXT NOT NULL, created INTEGER NOT NULL, closed INTEGER, configuration INTEGER NOT NULL DEFAULT 0, PRIMARY KEY(owner,id));
          CREATE TABLE IF NOT EXISTS messages(owner TEXT NOT NULL, id TEXT NOT NULL, session TEXT NOT NULL, role TEXT NOT NULL, text TEXT NOT NULL, created INTEGER NOT NULL, PRIMARY KEY(owner,id));
          CREATE VIRTUAL TABLE IF NOT EXISTS search USING fts5(owner UNINDEXED, session UNINDEXED, text, tokenize='unicode61');
          CREATE TABLE IF NOT EXISTS turns(owner TEXT NOT NULL, id TEXT NOT NULL, device TEXT NOT NULL, session TEXT NOT NULL, revision INTEGER NOT NULL, fingerprint TEXT NOT NULL, status TEXT NOT NULL, response TEXT, PRIMARY KEY(owner,id));
          CREATE TABLE IF NOT EXISTS tools(owner TEXT NOT NULL, id TEXT NOT NULL, turn_id TEXT NOT NULL, name TEXT NOT NULL, arguments TEXT NOT NULL, result TEXT NOT NULL, PRIMARY KEY(owner,id));
          CREATE TABLE IF NOT EXISTS confirmations(owner TEXT NOT NULL, id TEXT NOT NULL, device TEXT NOT NULL, revision INTEGER NOT NULL, targets TEXT NOT NULL, expires INTEGER NOT NULL, PRIMARY KEY(owner,id));
          CREATE TABLE IF NOT EXISTS attachments(owner TEXT NOT NULL, id TEXT NOT NULL, session TEXT NOT NULL, turn_id TEXT NOT NULL, metadata TEXT NOT NULL, PRIMARY KEY(owner,id,turn_id));
          CREATE TABLE IF NOT EXISTS configuration(owner TEXT PRIMARY KEY, revision INTEGER NOT NULL, settings TEXT NOT NULL);
          CREATE TABLE IF NOT EXISTS proposals(owner TEXT NOT NULL, id TEXT NOT NULL, revision INTEGER NOT NULL, settings TEXT NOT NULL, expires INTEGER NOT NULL, device TEXT NOT NULL, selection_revision INTEGER NOT NULL, session TEXT NOT NULL, PRIMARY KEY(owner,id));
          CREATE TABLE IF NOT EXISTS events(owner TEXT NOT NULL, id TEXT NOT NULL, fingerprint TEXT NOT NULL, result TEXT NOT NULL, PRIMARY KEY(owner,id));
          UPDATE turns SET status='cancelled' WHERE status='running';
          DELETE FROM confirmations;")?;
        // Add profile columns to existing installations without rewriting car or capture IDs.
        let columns = {
            let mut statement = db.prepare("PRAGMA table_info(vehicles)")?;
            statement
                .query_map([], |row| row.get::<_, String>(1))?
                .collect::<Result<Vec<_>, _>>()?
        };
        for column in ["make", "model", "vin", "notes"] {
            if !columns.iter().any(|name| name == column) {
                db.execute_batch(&format!("ALTER TABLE vehicles ADD COLUMN {column} TEXT"))?;
            }
        }
        db.execute_batch("CREATE TABLE IF NOT EXISTS vehicle_versions(owner TEXT NOT NULL,id TEXT NOT NULL,dataset TEXT NOT NULL,year INTEGER NOT NULL,PRIMARY KEY(owner,id,dataset,year));
          INSERT OR IGNORE INTO vehicle_versions SELECT owner,id,dataset,year FROM vehicles;")?;
        db.execute(
            "INSERT OR IGNORE INTO users(id,token_hash) VALUES(?1,?2)",
            params![Uuid::new_v4().to_string(), token_hash],
        )?;
        db.execute_batch("CREATE TABLE IF NOT EXISTS account_access(owner TEXT PRIMARY KEY, ai INTEGER NOT NULL DEFAULT 0 CHECK(ai IN (0,1)));")?;
        // The existing configured deployment account keeps AI; new identities default to free.
        // Operators can revoke/grant access in this table without a client-controlled upgrade.
        db.execute("INSERT OR IGNORE INTO account_access(owner,ai) SELECT id,1 FROM users WHERE token_hash=?1", [token_hash])?;
        Ok(Self(Mutex::new(db)))
    }
    pub fn identity(&self, hash: &[u8]) -> Option<String> {
        self.0
            .lock()
            .ok()?
            .query_row("SELECT id FROM users WHERE token_hash=?1", [hash], |r| {
                r.get(0)
            })
            .ok()
    }
    pub fn ai_enabled(&self, owner: &str) -> bool {
        self.0
            .lock()
            .ok()
            .and_then(|db| {
                db.query_row(
                    "SELECT ai FROM account_access WHERE owner=?1",
                    [owner],
                    |r| r.get::<_, bool>(0),
                )
                .ok()
            })
            .unwrap_or(false)
    }
    pub fn sessions(&self, owner: &str, query: &str) -> anyhow::Result<Value> {
        let db = self.0.lock().unwrap();
        let sql = if query.trim().is_empty() {
            "SELECT id,title,created,closed,configuration FROM sessions WHERE owner=?1 ORDER BY created DESC,id LIMIT 100"
        } else {
            "SELECT id,title,created,closed,configuration FROM sessions WHERE owner=?1 AND id IN (SELECT session FROM search WHERE owner=?1 AND search MATCH ?2) ORDER BY created DESC,id LIMIT 100"
        };
        let mut statement = db.prepare(sql)?;
        // Quote each token. User text is never interpreted as FTS operators.
        let phrase = query
            .split_whitespace()
            .map(|w| format!("\"{}\"*", w.replace('"', "\"\"")))
            .collect::<Vec<_>>()
            .join(" AND ");
        let values: Vec<Value> = if query.trim().is_empty() {
            statement
                .query_map([owner], session_row)?
                .collect::<Result<_, _>>()?
        } else {
            statement
                .query_map(params![owner, phrase], session_row)?
                .collect::<Result<_, _>>()?
        };
        Ok(json!(values))
    }
    pub fn create(
        &self,
        owner: &str,
        id: &str,
        title: &str,
        configuration: bool,
    ) -> anyhow::Result<Value> {
        anyhow::ensure!(
            Uuid::parse_str(id).is_ok() && !title.trim().is_empty() && title.len() <= 400,
            "invalid session"
        );
        let mut db = self.0.lock().unwrap();
        let tx = db.transaction()?;
        let inserted = tx.execute(
            "INSERT OR IGNORE INTO sessions VALUES(?1,?2,?3,?4,NULL,?5)",
            params![owner, id, title, now(), configuration],
        )?;
        if inserted == 1 {
            tx.execute(
                "INSERT INTO search VALUES(?1,?2,?3)",
                params![owner, id, title],
            )?;
        }
        let saved: (String, bool) = tx.query_row(
            "SELECT title,configuration FROM sessions WHERE owner=?1 AND id=?2",
            params![owner, id],
            |r| Ok((r.get(0)?, r.get(1)?)),
        )?;
        anyhow::ensure!(saved.1 == configuration, "session kind conflict");
        tx.commit()?;
        Ok(json!({"id":id,"title":saved.0,"configuration":configuration}))
    }
    pub fn history(&self, owner: &str, session: &str, budget: usize) -> anyhow::Result<Value> {
        let db = self.0.lock().unwrap();
        db.query_row(
            "SELECT id FROM sessions WHERE owner=?1 AND id=?2",
            params![owner, session],
            |r| r.get::<_, String>(0),
        )?;
        let mut statement = db.prepare("SELECT id,role,text,created FROM messages WHERE owner=?1 AND session=?2 ORDER BY created DESC,rowid DESC LIMIT 100")?;
        let mut remaining = budget;
        let mut rows = Vec::new();
        for row in statement.query_map(params![owner,session], |r| Ok(json!({"id":r.get::<_,String>(0)?,"role":r.get::<_,String>(1)?,"text":r.get::<_,String>(2)?,"created":r.get::<_,i64>(3)?})))? {
            let row = row?; let size = row["text"].as_str().unwrap_or_default().len();
            if size > remaining { break; } remaining -= size; rows.push(row);
        }
        rows.reverse();
        Ok(json!(rows))
    }
}
fn session_row(r: &rusqlite::Row<'_>) -> rusqlite::Result<Value> {
    Ok(
        json!({"id":r.get::<_,String>(0)?,"title":r.get::<_,String>(1)?,"created":r.get::<_,i64>(2)?,"closed":r.get::<_,Option<i64>>(3)?,"configuration":r.get::<_,bool>(4)?}),
    )
}
pub(crate) fn now() -> i64 {
    std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .unwrap_or_default()
        .as_secs() as i64
}
