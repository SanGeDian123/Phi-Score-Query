use std::collections::HashSet;

use crate::features::image::renderer::{AvgAcc, RenderRecord};
use crate::stats_contract::StatsStorage;

pub(super) async fn load_avg_acc(
    storage: Option<&StatsStorage>,
    player_rks: f64,
    scores: &[RenderRecord],
) -> Vec<Option<AvgAcc>> {
    const BAND_STEP: f64 = 0.05;
    const CORE_SCORES: usize = 27;
    let Some(storage) = storage else {
        return Vec::new();
    };
    let song_ids: HashSet<_> = scores
        .iter()
        .filter(|record| matches!(record.difficulty.as_str(), "EZ" | "HD" | "IN" | "AT"))
        .map(|record| record.song_id.as_str())
        .collect();
    if song_ids.is_empty() {
        return Vec::new();
    }

    // Match Phi-Plugin's default "all" mode using PSQ's own save samples.
    let low = ((player_rks - BAND_STEP) / BAND_STEP).floor();
    let high = (player_rks + BAND_STEP) / BAND_STEP;
    let averages = match storage
        .chart_avg_acc_by_rks(&song_ids, low * BAND_STEP, high.floor() * BAND_STEP)
        .await
    {
        Ok(averages) => averages,
        Err(error) => {
            tracing::warn!(%error, "skipped B30 Avg Acc");
            return Vec::new();
        }
    };
    let mut show_overflow = false;
    let mut has_core_comparison = false;
    let mut badges = vec![None; scores.len()];
    for (i, (record, badge)) in scores.iter().zip(&mut badges).enumerate() {
        if i >= CORE_SCORES && !show_overflow {
            break;
        }
        if let Some(&acc) = averages
            .get(&record.song_id)
            .and_then(|ranks| ranks.get(&record.difficulty))
        {
            has_core_comparison = true;
            show_overflow |= record.acc < acc;
            *badge = Some(AvgAcc {
                acc,
                stronger_band: false,
            });
        }
    }
    if !has_core_comparison || show_overflow {
        return badges;
    }

    match storage
        .chart_avg_acc_by_rks(
            &song_ids,
            (low + 2.0) * BAND_STEP,
            (high.ceil() + 2.0) * BAND_STEP,
        )
        .await
    {
        Ok(averages) => {
            for (record, badge) in scores.iter().zip(&mut badges) {
                if let Some(&acc) = averages
                    .get(&record.song_id)
                    .and_then(|ranks| ranks.get(&record.difficulty))
                {
                    *badge = Some(AvgAcc {
                        acc,
                        stronger_band: true,
                    });
                }
            }
        }
        Err(error) => tracing::warn!(%error, "skipped stronger B30 Avg Acc band"),
    }
    badges
}
