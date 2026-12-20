use axum::{
    Json,
    extract::{Query, State},
    http::HeaderMap,
    response::{IntoResponse, Response},
};
use serde::{Deserialize, Serialize};

use crate::{
    error::AppError, features::leaderboard::handler::admin::require_admin, state::AppState,
};

use super::{
    DailyDauRow, DailyHttpTotalRow,
    queries::{query_daily_dau, query_daily_http},
    time::{
        fixed_offset_minutes_for_range, parse_date_bound_utc, parse_ymd, resolve_timezone,
        sqlite_minutes_modifier, validate_date_range,
    },
};

#[derive(Debug, Deserialize, utoipa::IntoParams)]
pub struct AdminDashboardQuery {
    start: String,
    end: String,
    /// 可选时区（IANA 名称，如 Asia/Shanghai），覆盖配置
    timezone: Option<String>,
    /// Web overview only: omit extra per-day ratios that are not displayed.
    summary: Option<bool>,
    /// Separate history-only operation on the existing public dashboard route.
    records: Option<bool>,
}

#[derive(Serialize, utoipa::ToSchema)]
#[serde(rename_all = "camelCase")]
pub struct AdminDashboardResponse {
    checkin_trend: Vec<serde_json::Value>,
    timezone: String,
    start: String,
    end: String,
    total_users: i64,
    user_count_trend: Vec<AdminUserCountTrendRow>,
    dau: Vec<DailyDauRow>,
    http_totals: Vec<DailyHttpTotalRow>,
    #[serde(skip_serializing_if = "Option::is_none")]
    same_time: Option<SameTimeComparison>,
}

#[derive(Debug, Serialize, utoipa::ToSchema)]
#[serde(rename_all = "camelCase")]
pub struct AdminUserCountTrendRow {
    date: String,
    total_users: i64,
}

#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
pub(crate) struct AdminDashboardRecordsResponse {
    timezone: &'static str,
    records_only: bool,
    checkin_trend: Vec<RecordCheckinRow>,
    user_count_trend: Vec<AdminUserCountTrendRow>,
    dau: Vec<DailyDauRow>,
    http_totals: Vec<RecordHttpRow>,
}

#[derive(Serialize)]
struct RecordCheckinRow {
    date: String,
    count: i64,
}

#[derive(Serialize)]
struct RecordHttpRow {
    date: String,
    total: i64,
}

async fn get_admin_dashboard_records(
    state: AppState,
    query: AdminDashboardQuery,
) -> Result<Json<AdminDashboardRecordsResponse>, AppError> {
    let start = parse_ymd(&query.start, "start")?;
    let end = parse_ymd(&query.end, "end")?;
    validate_date_range(start, end)?;
    if query
        .timezone
        .as_deref()
        .is_some_and(|tz| tz != "Asia/Shanghai")
    {
        return Err(AppError::Validation("纪录统计统一使用北京时间".into()));
    }
    let tz = chrono_tz::Asia::Shanghai;
    let storage = state
        .stats_storage
        .as_ref()
        .ok_or_else(|| AppError::Internal("统计存储未初始化".into()))?;
    let offset = fixed_offset_minutes_for_range(tz, start, end)
        .ok_or_else(|| AppError::Validation("该日期范围包含时区偏移变化".into()))?;
    let modifier = sqlite_minutes_modifier(offset);
    let lo = parse_date_bound_utc(&query.start, tz, false)?;
    let hi = parse_date_bound_utc(&query.end, tz, true)?;
    // Only read the metrics used for records. No ranking of HTTP routes,
    // check-in ratios, or current total query.
    let checkin_rows = storage
        .daily_checkin_counts(&query.start, &query.end)
        .await?;
    let checkins: std::collections::BTreeMap<_, _> = checkin_rows.into_iter().collect();
    let mut checkin_trend = Vec::new();
    let mut date = start;
    while date <= end {
        let key = date.to_string();
        checkin_trend.push(RecordCheckinRow {
            count: checkins.get(&key).copied().unwrap_or(0),
            date: key,
        });
        date += chrono::Duration::days(1);
    }
    let user_count_trend = storage
        .query_leaderboard_user_count_trend(start, end, tz)
        .await?
        .into_iter()
        .map(|(date, total_users)| AdminUserCountTrendRow { date, total_users })
        .collect();
    let dau = query_daily_dau(storage, tz, start, end).await?;
    let http_totals = storage
        .query_daily_http_totals_with_offset(&modifier, &lo, &hi, None, None)
        .await?
        .into_iter()
        .map(|row| RecordHttpRow {
            date: row.date,
            total: row.total,
        })
        .collect();
    Ok(Json(AdminDashboardRecordsResponse {
        timezone: "Asia/Shanghai",
        records_only: true,
        checkin_trend,
        user_count_trend,
        dau,
        http_totals,
    }))
}

#[derive(Serialize, utoipa::ToSchema)]
#[serde(rename_all = "camelCase")]
struct SameTimeComparison {
    as_of: String,
    current: IntradayCounts,
    previous: IntradayCounts,
}

#[derive(Serialize, utoipa::ToSchema)]
#[serde(rename_all = "camelCase")]
struct IntradayCounts {
    dau: i64,
    requests: i64,
    checkins: Option<i64>,
    new_users: i64,
}

const INTRADAY_TRAFFIC_SQL: &str = "
    SELECT COUNT(DISTINCT user_hash),
           COUNT(CASE WHEN route IS NOT NULL AND status IS NOT NULL THEN 1 END)
    FROM events WHERE ts_utc >= ? AND ts_utc < ?
";

fn intraday_window(cutoff: chrono::DateTime<chrono::Utc>) -> (chrono::NaiveDate, String, String) {
    use chrono::TimeZone;
    let tz = chrono_tz::Asia::Shanghai;
    let date = cutoff.with_timezone(&tz).date_naive();
    let midnight = tz.from_local_datetime(&date.and_hms_opt(0, 0, 0).unwrap()).unwrap();
    // Whole-second prefixes work for both stored +00:00 and Z timestamp forms,
    // and exclude every event in the cutoff second.
    let key = |at: chrono::DateTime<chrono::Utc>| at.format("%Y-%m-%dT%H:%M:%S").to_string();
    (date, key(midnight.with_timezone(&chrono::Utc)), key(cutoff))
}

async fn read_intraday(
    pool: &sqlx::SqlitePool,
    cutoff: chrono::DateTime<chrono::Utc>,
) -> Result<IntradayCounts, sqlx::Error> {
    let (date, start, end) = intraday_window(cutoff);
    let (dau, requests) = sqlx::query_as::<_, (i64, i64)>(INTRADAY_TRAFFIC_SQL)
        .bind(&start).bind(&end).fetch_one(pool).await?;
    let new_users = sqlx::query_scalar::<_, i64>(
        "SELECT COUNT(*) FROM leaderboard_rks WHERE created_at >= ? AND created_at < ?",
    ).bind(start).bind(end).fetch_one(pool).await?;
    let checkins = sqlx::query_scalar::<_, Option<i64>>(
        "SELECT CASE WHEN COUNT(*) = COUNT(checked_in_at)
            THEN COUNT(CASE WHEN checked_in_at < ? THEN 1 END) ELSE NULL END
         FROM daily_checkins WHERE date = ?",
    ).bind(cutoff.timestamp()).bind(date.to_string()).fetch_one(pool).await?;
    Ok(IntradayCounts { dau, requests, checkins, new_users })
}

async fn read_same_time(
    pool: &sqlx::SqlitePool,
    as_of: chrono::DateTime<chrono::Utc>,
) -> Result<Option<SameTimeComparison>, sqlx::Error> {
    let previous_cutoff = as_of - chrono::Duration::days(1);
    let (_, yesterday_start, _) = intraday_window(previous_cutoff);
    let has_prior_raw_data = sqlx::query_scalar::<_, bool>(
        "SELECT EXISTS(SELECT 1 FROM events WHERE ts_utc < ? LIMIT 1)",
    ).bind(yesterday_start).fetch_one(pool).await?;
    if !has_prior_raw_data { return Ok(None); }
    let (current, previous) = tokio::try_join!(
        read_intraday(pool, as_of),
        read_intraday(pool, previous_cutoff),
    )?;
    Ok(Some(SameTimeComparison {
        as_of: as_of.to_rfc3339_opts(chrono::SecondsFormat::Secs, true),
        current, previous,
    }))
}

#[cfg(test)]
mod same_time_tests {
    use super::*;

    #[tokio::test]
    async fn same_time_dedupes_users_and_excludes_both_cutoff_seconds() {
        let pool = sqlx::sqlite::SqlitePoolOptions::new().max_connections(1)
            .connect("sqlite::memory:").await.unwrap();
        for statement in [
            "CREATE TABLE events (ts_utc TEXT, user_hash TEXT, route TEXT, status INTEGER)",
            "CREATE TABLE leaderboard_rks (created_at TEXT)",
            "CREATE TABLE daily_checkins (date TEXT, checked_in_at INTEGER)",
            "INSERT INTO events VALUES
                ('2026-12-30T15:59:59.9Z', 'before', '/save', 200),
                ('2026-12-30T16:00:00+00:00', 'a', '/save', 200),
                ('2026-12-31T03:23:59.999Z', 'a', '/save', 200),
                ('2026-12-31T03:24:00.000Z', 'late_old', '/save', 200),
                ('2026-12-31T16:00:00Z', 'b', '/save', 200),
                ('2027-01-01T03:23:59.999+00:00', 'c', NULL, NULL),
                ('2027-01-01T03:24:00Z', 'late_new', '/save', 200)",
            "INSERT INTO leaderboard_rks VALUES
                ('2026-12-31T16:00:00Z'), ('2027-01-01T03:24:00Z')",
            "INSERT INTO daily_checkins VALUES ('2026-12-31', NULL)",
        ] {
            sqlx::query(statement).execute(&pool).await.unwrap();
        }
        let as_of = "2027-01-01T03:24:00Z".parse::<chrono::DateTime<chrono::Utc>>().unwrap();
        let pair = read_same_time(&pool, as_of).await.unwrap().unwrap();
        assert_eq!((pair.current.dau, pair.current.requests, pair.current.new_users, pair.current.checkins), (2, 1, 1, Some(0)));
        assert_eq!((pair.previous.dau, pair.previous.requests, pair.previous.new_users, pair.previous.checkins), (1, 2, 0, None));
    }

    #[test]
    fn same_beijing_clock_on_both_sides_of_year_boundary() {
        let now = "2027-01-01T03:24:00Z".parse::<chrono::DateTime<chrono::Utc>>().unwrap();
        let (date, start, end) = intraday_window(now);
        let (old_date, old_start, old_end) = intraday_window(now - chrono::Duration::days(1));
        assert_eq!((date.to_string(), start, end), ("2027-01-01".to_string(), "2026-12-31T16:00:00".to_string(), "2027-01-01T03:24:00".to_string()));
        assert_eq!((old_date.to_string(), old_start, old_end), ("2026-12-31".to_string(), "2026-12-30T16:00:00".to_string(), "2026-12-31T03:24:00".to_string()));
    }
}

#[utoipa::path(
    get,
    path = "/admin/dashboard",
    summary = "读取管理后台汇总数据",
    description = "使用管理员令牌一次读取排行榜总用户数、DAU 与 HTTP 请求统计。",
    params(AdminDashboardQuery),
    security(("AdminToken" = [])),
    responses(
        (status = 200, description = "管理后台汇总数据", body = AdminDashboardResponse),
        (status = 401, description = "管理员令牌缺失或无效", body = crate::error::ProblemDetails),
        (status = 422, description = "参数校验失败", body = crate::error::ProblemDetails),
        (status = 500, description = "统计查询失败", body = crate::error::ProblemDetails)
    ),
    tag = "Stats"
)]
pub async fn get_admin_dashboard(
    State(state): State<AppState>,
    headers: HeaderMap,
    Query(query): Query<AdminDashboardQuery>,
) -> Result<Response, AppError> {
    require_admin(&headers)?;
    if query.records.unwrap_or(false) {
        return get_admin_dashboard_records(state, query).await.map(IntoResponse::into_response);
    }
    let config = crate::config::AppConfig::global();

    let start = parse_ymd(&query.start, "start")?;
    let end = parse_ymd(&query.end, "end")?;
    validate_date_range(start, end)?;
    let (timezone, tz) =
        resolve_timezone(config.stats.timezone.as_str(), query.timezone.as_deref())?;
    let storage = state
        .stats_storage
        .as_ref()
        .ok_or_else(|| AppError::Internal("统计存储未初始化".into()))?;

    let (total_users, user_count_trend) = tokio::try_join!(
        storage.query_admin_leaderboard_users_count(None, None),
        storage.query_leaderboard_user_count_trend(start, end, tz),
    )?;
    let user_count_trend = user_count_trend
        .into_iter()
        .map(|(date, total_users)| AdminUserCountTrendRow { date, total_users })
        .collect();
    let (dau, (http_totals, _)) = tokio::try_join!(
        query_daily_dau(storage, tz, start, end),
        query_daily_http(storage, tz, start, end, None, None, None),
    )?;

    let checkin_trend = if query.summary.unwrap_or(false) {
        let counts: std::collections::BTreeMap<_, _> = storage
            .daily_checkin_counts(&query.start, &query.end)
            .await?
            .into_iter()
            .collect();
        start.iter_days().take_while(|date| *date <= end).map(|date| {
            let date = date.to_string();
            let count = counts.get(&date).copied().unwrap_or(0);
            serde_json::json!({ "date": date, "count": count })
        }).collect()
    } else {
        storage.checkin_trend(&query.start, &query.end).await?
    };
    // Optional and separately bounded: comparison failure must not hide the overview.
    let as_of = chrono::Utc::now();
    let same_time = if query.summary == Some(true)
        && tz == chrono_tz::Asia::Shanghai
        && end == as_of.with_timezone(&tz).date_naive()
    {
        match tokio::time::timeout(
            std::time::Duration::from_millis(1200),
            read_same_time(&storage.pool, as_of),
        ).await {
            Ok(Ok(comparison)) => comparison,
            Ok(Err(error)) => {
                tracing::warn!(%error, "dashboard same-time comparison unavailable");
                None
            }
            Err(_) => None,
        }
    } else { None };
    Ok(Json(AdminDashboardResponse {
        checkin_trend,
        timezone,
        start: query.start,
        end: query.end,
        total_users,
        user_count_trend,
        dau,
        http_totals,
        same_time,
    }).into_response())
}
