//! Byte progress reported by verified model installers. Kept in a standalone
//! module so proof examples can include the asset modules via `#[path]`.

// Bytes are actual bytes received or hashed; the UI shows them with the
// pinned total and never needs file names or URLs.
#[allow(dead_code)]
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub(crate) enum ModelProgress {
    Download { bytes_done: u64, bytes_total: u64 },
    Verify { bytes_done: u64, bytes_total: u64 },
}
