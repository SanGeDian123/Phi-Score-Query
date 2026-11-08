//! Participant identities come from authenticated save/profile data, never request display fields.
use crate::{AppConfig, features::{auth::bearer::BearerAuthState, save::{handler::{load_parsed_save_for_feature, official_avatar_name}, provider::ParsedSave}}, state::AppState};
use std::time::Duration;

pub(crate) fn save_avatar(parsed: &ParsedSave) -> Option<String> {
    parsed.user.as_ref().and_then(|u| official_avatar_name(&u.avatar))
        .or_else(|| parsed.summary_parsed.as_ref().and_then(|s| official_avatar_name(&s.avatar)))
}

pub(crate) async fn nickname(state: &AppState, bearer: &BearerAuthState, uid: &str) -> String {
    if let Some(storage) = &state.stats_storage {
        if let Ok(Some(name)) = storage.player_display_name(uid).await {
            if !name.trim().is_empty() { return name; }
        }
    }
    if AppConfig::try_global().is_some() {
        if let BearerAuthState::Valid(context) = bearer {
            if let Ok(auth) = crate::features::auth::bearer::decode_embedded_auth_with_claims(&context.token, &context.claims) {
                if let Some(token) = auth.session_token.as_deref() {
                    if let Ok(Some(name)) = tokio::time::timeout(Duration::from_secs(3), crate::features::image::handler::nickname::fetch_nickname(token, auth.taptap_version.as_deref())).await {
                        if !name.trim().is_empty() { return name.trim().to_string(); }
                    }
                }
            }
        }
    }
    "Phigros Player".into()
}

pub(crate) async fn resolve(state: &AppState, bearer: &BearerAuthState, uid: &str) -> (String, Option<String>) {
    let stored = if let Some(storage) = &state.stats_storage { storage.game_player_profile(uid).await.ok().flatten() } else { None };
    let name = match stored.as_ref().and_then(|p| p.0.clone()) {
        Some(name) if !name.trim().is_empty() => name,
        _ => nickname(state, bearer, uid).await,
    };
    let avatar = stored.and_then(|p| p.1).and_then(|a| official_avatar_name(&a));
    if avatar.is_some() { return (name, avatar); }
    if AppConfig::try_global().is_some() {
        // The shared save loader retains cache/single-flight and owner checks.
        if let Ok(Ok(parsed)) = tokio::time::timeout(Duration::from_secs(3), load_parsed_save_for_feature(state, bearer, "cn")).await {
            return (name, save_avatar(&parsed));
        }
    }
    (name, None)
}
