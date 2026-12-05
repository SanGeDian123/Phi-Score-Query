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
    Ok(Json(AdminDashboardResponse {
        checkin_trend,
        timezone,
        start: query.start,
        end: query.end,
        total_users,
        user_count_trend,
        dau,
        http_totals,
    }).into_response())
}
