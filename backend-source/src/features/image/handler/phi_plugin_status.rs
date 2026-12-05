use sha2::{Digest, Sha256};

use crate::startup::chart_loader::ChartConstantsMap;

// The PSQ 4.1.0 catalog documented in SERVER-Phigros-4.1.0-20261120.md.
const CATALOG_VERSION_CODE: u8 = 161;
const CATALOG_VERSION_LABEL: &str = "4.1.0";
const CATALOG_CHARTS_SHA256: [&str; 2] = [
    "2b623dae7b0efa9e50386012f11927f552dd393c9900c1ee2bf619b97ef6c5fe",
    // The production 4.1.0 catalog also carries Leave All Behind AT 15.0.
    "270a12eae0efe4f3c47c7b9206657f798c19eb36c783b397fdcaf816ef8457ca",
];
// Version codes and labels from Phi-Plugin f1f9c7c, resources/info/taptap-updates.json.
const VERSION_LABELS: &str =
    include_str!("../../../../resources/phi_plugin_version_labels.csv");

pub(super) fn is_verified_catalog(constants: &ChartConstantsMap) -> bool {
    // Hash the in-memory snapshot used for RKS so a local or remote chart update
    // cannot accidentally inherit the version label from the bundled catalog.
    let mut songs: Vec<_> = constants.iter().collect();
    songs.sort_unstable_by_key(|(id, _)| *id);
    let mut hash = Sha256::new();
    for (id, chart) in songs {
        hash.update(id.as_bytes());
        hash.update([0]);
        for constant in [chart.ez, chart.hd, chart.in_level, chart.at] {
            if let Some(value) = constant {
                hash.update([1]);
                hash.update(value.to_le_bytes());
            } else {
                hash.update([0]);
            }
        }
    }
    CATALOG_CHARTS_SHA256.contains(&hex::encode(hash.finalize()).as_str())
}

pub(super) fn save_status(save_version: u8, exact_rks: f64) -> Vec<String> {
    if save_version == 0 || save_version == CATALOG_VERSION_CODE {
        return Vec::new();
    }
    let code = save_version.to_string();
    let label = VERSION_LABELS
        .lines()
        .filter_map(|line| line.split_once(','))
        .find_map(|(version, label)| (version == code).then_some(label))
        .unwrap_or(&code);
    if save_version < CATALOG_VERSION_CODE {
        vec![
            format!("{label} Update to {CATALOG_VERSION_LABEL}"),
            format!("Real RKS: {exact_rks:.4}"),
        ]
    } else {
        vec![format!("{label} later than {CATALOG_VERSION_LABEL}")]
    }
}
