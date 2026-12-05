//! One validated, hot-reloadable legacy dataset shared by catalog and rendering.
use std::{path::{Path, PathBuf}, sync::{Arc, Mutex, OnceLock}, time::{Duration, Instant}};
use sha2::{Digest, Sha256};
use axum::{http::{HeaderMap, HeaderValue, StatusCode, header}, response::{IntoResponse, Response}};
use crate::{error::AppError, startup::chart_loader::{ChartConstantsMap, parse_chart_constants}};

const BUNDLED: &str = include_str!(concat!(env!("CARGO_MANIFEST_DIR"), "/resources/difficulty_20250214.csv"));
const MAX_BYTES: u64 = 2 * 1024 * 1024;

pub(crate) struct Snapshot {
    pub constants: Arc<ChartConstantsMap>,
    pub revision: String,
    csv: String,
}

fn parse(csv: String) -> Result<Arc<Snapshot>, AppError> {
    let mut reader = csv::ReaderBuilder::new().flexible(false).from_reader(csv.as_bytes());
    let headers = reader.headers().map_err(|e| AppError::Validation(e.to_string()))?;
    if headers.iter().collect::<Vec<_>>() != ["id", "EZ", "HD", "IN", "AT"] {
        return Err(AppError::Validation("旧定数表头无效".into()));
    }
    let mut ids = std::collections::HashSet::new();
    for row in reader.records() {
        let row = row.map_err(|e| AppError::Validation(e.to_string()))?;
        if row[0].trim().is_empty() || !ids.insert(row[0].to_string()) || row.iter().skip(1).all(|v| v.trim().is_empty()) {
            return Err(AppError::Validation("旧定数包含空曲目或重复曲目".into()));
        }
        for value in row.iter().skip(1).filter(|v| !v.trim().is_empty()) {
            if !value.parse::<f32>().is_ok_and(|v| v.is_finite() && v > 0.0 && v <= 20.0) {
                return Err(AppError::Validation("旧定数包含无效数值".into()));
            }
        }
    }
    if ids.is_empty() { return Err(AppError::Validation("旧定数为空".into())); }
    let constants = Arc::new(parse_chart_constants(csv.as_bytes())?);
    Ok(Arc::new(Snapshot { revision: hex::encode(Sha256::digest(csv.as_bytes())), constants, csv }))
}

struct Store { current: Arc<Snapshot>, checked: Option<Instant> }
impl Store {
    fn reload(&mut self, path: &Path) {
        self.checked = Some(Instant::now());
        let result = (|| {
            let metadata = std::fs::metadata(path).map_err(|e| AppError::Internal(e.to_string()))?;
            if metadata.len() > MAX_BYTES { return Err(AppError::Validation("旧定数文件过大".into())); }
            let csv = std::fs::read_to_string(path).map_err(|e| AppError::Internal(e.to_string()))?;
            if csv == self.current.csv { return Ok(None); }
            let next = parse(csv)?;
            let complete = self.current.constants.iter().all(|(id, old)| next.constants.get(id).is_some_and(|new|
                [old.ez, old.hd, old.in_level, old.at].iter().zip([new.ez, new.hd, new.in_level, new.at]).all(|(old, new)| old.is_none() || new.is_some())));
            if !complete { return Err(AppError::Validation("旧定数文件不完整，保留最近有效数据".into())); }
            Ok(Some(next))
        })();
        match result {
            Ok(Some(next)) => { tracing::info!(revision=%next.revision, "旧定数已热更新"); self.current = next; }
            Ok(None) => (),
            Err(error) => tracing::warn!(%error, "旧定数更新未通过校验，保留最近有效数据"),
        }
    }
}

pub(crate) fn snapshot() -> Arc<Snapshot> {
    static STORE: OnceLock<Mutex<Store>> = OnceLock::new();
    let store = STORE.get_or_init(|| Mutex::new(Store { current: parse(BUNDLED.into()).expect("valid bundled legacy constants"), checked: None }));
    let mut store = store.lock().unwrap_or_else(std::sync::PoisonError::into_inner);
    if store.checked.is_none_or(|at| at.elapsed() >= Duration::from_secs(1)) {
        let path = std::env::var_os("APP_TIME_REWIND_CONSTANTS_FILE").map(PathBuf::from).unwrap_or_else(|| {
            crate::config::AppConfig::try_global().map_or_else(|| PathBuf::from("resources"), |c| PathBuf::from(&c.resources.base_path)).join("difficulty_20250214.csv")
        });
        store.reload(&path);
    }
    store.current.clone()
}

pub(crate) async fn catalog(headers: HeaderMap) -> Response {
    match tokio::task::spawn_blocking(snapshot).await {
        Ok(data) => catalog_response(data, &headers),
        Err(error) => AppError::Internal(error.to_string()).into_response(),
    }
}

fn catalog_response(data: Arc<Snapshot>, headers: &HeaderMap) -> Response {
    let etag = format!("\"{}\"", data.revision);
    let unchanged = headers.get(header::IF_NONE_MATCH).and_then(|h| h.to_str().ok())
        .is_some_and(|value| value.split(',').any(|v| v.trim().trim_start_matches("W/") == etag || v.trim() == "*"));
    let mut response = if unchanged { StatusCode::NOT_MODIFIED.into_response() }
        else { data.csv.clone().into_response() };
    let headers = response.headers_mut();
    headers.insert(header::ETAG, HeaderValue::from_str(&etag).unwrap());
    headers.insert(header::CACHE_CONTROL, HeaderValue::from_static("no-cache"));
    headers.insert(header::CONTENT_TYPE, HeaderValue::from_static("text/csv; charset=utf-8"));
    headers.insert("X-PSQ-Time-Rewind", HeaderValue::from_static("20250214"));
    headers.insert("X-PSQ-Time-Rewind-Revision", HeaderValue::from_str(&data.revision).unwrap());
    response
}

#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn reload_is_atomic_rejects_invalid_data_and_changes_etag() {
        let path = std::env::temp_dir().join(format!("legacy-{}.csv", uuid::Uuid::new_v4()));
        let mut store = Store { current: parse(BUNDLED.into()).unwrap(), checked: None };
        let before = store.current.clone();
        std::fs::write(&path, BUNDLED.replace("Verruckt.Raimukun,7.0,12.2,16.1,", "Verruckt.Raimukun,7.0,12.2,16.0,")).unwrap();
        store.reload(&path);
        let after = store.current.clone();
        assert_ne!(before.revision, after.revision);
        assert_eq!(before.constants["Verruckt.Raimukun"].in_level, Some(16.1));
        assert_eq!(after.constants["Verruckt.Raimukun"].in_level, Some(16.0));
        let mut headers = HeaderMap::new();
        headers.insert(header::IF_NONE_MATCH, format!("\"{}\"", after.revision).parse().unwrap());
        assert_eq!(catalog_response(after.clone(), &headers).status(), StatusCode::NOT_MODIFIED);
        assert_eq!(catalog_response(before, &headers).status(), StatusCode::OK);
        for invalid in ["id,EZ,HD,IN,AT\n", "id,EZ,HD,IN,AT\na,1,,oops,\n", "id,EZ,HD,IN,AT\na,1,,,\na,2,,,\n", "id,EZ,HD,IN,AT\na,1,,,\n"] {
            std::fs::write(&path, invalid).unwrap(); store.reload(&path);
            assert_eq!(store.current.revision, after.revision);
        }
        std::fs::remove_file(path).unwrap();
    }
}
