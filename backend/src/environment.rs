//! GarageAid settings take precedence over the former deployment names.
use std::{env, ffi::OsString, path::PathBuf};

fn lookup(name: &str, mut read: impl FnMut(&str) -> Option<OsString>) -> Option<OsString> {
    read(name).or_else(|| {
        name.strip_prefix("GARAGEAID_")
            .and_then(|suffix| read(&format!("BOB_{suffix}")))
    })
}

pub(crate) fn var_os(name: &str) -> Option<OsString> {
    lookup(name, |key| env::var_os(key))
}

pub(crate) fn var(name: &str) -> Result<String, env::VarError> {
    var_os(name)
        .ok_or(env::VarError::NotPresent)?
        .into_string()
        .map_err(env::VarError::NotUnicode)
}

pub(crate) fn default_work_root(data_home: PathBuf) -> PathBuf {
    let legacy = data_home.join("bob/requests");
    if legacy.is_dir() || legacy.with_extension("sqlite3").exists() {
        legacy
    } else {
        data_home.join("garageaid/requests")
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn new_setting_takes_precedence_including_an_explicit_empty_value() {
        let value = lookup("GARAGEAID_BEARER_TOKEN", |name| match name {
            "GARAGEAID_BEARER_TOKEN" => Some(OsString::new()),
            "BOB_BEARER_TOKEN" => Some("legacy-secret".into()),
            _ => None,
        });
        assert_eq!(value, Some(OsString::new()));
    }

    #[test]
    fn legacy_settings_remain_readable_without_mutating_the_environment() {
        let value = lookup("GARAGEAID_MODEL", |name| {
            (name == "BOB_MODEL").then(|| "legacy-model".into())
        });
        assert_eq!(value, Some("legacy-model".into()));
        assert_eq!(lookup("OPENAI_API_KEY", |_| None), None);
    }

    #[test]
    fn default_storage_reuses_existing_history_but_new_installs_use_garageaid() {
        let directory = tempfile::tempdir().unwrap();
        let root = directory.path().to_path_buf();
        assert_eq!(
            default_work_root(root.clone()),
            root.join("garageaid/requests")
        );
        std::fs::create_dir(root.join("bob")).unwrap();
        std::fs::write(root.join("bob/requests.sqlite3"), []).unwrap();
        assert_eq!(default_work_root(root.clone()), root.join("bob/requests"));
    }
}
