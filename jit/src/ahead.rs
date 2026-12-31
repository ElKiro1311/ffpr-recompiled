//! How much force `translate_ahead` may use. Pure arithmetic, no `libc`, so it
//! can be tested on a PC with `rustc --test` without the Android crate.

/// Factory pause between batches, in ms (applied by `parse_ahead_pause` in `w64_jit.c`).
#[allow(dead_code)]
pub(crate) const FACTORY_PAUSE_MS: u32 = 100;

/// Highest pause between batches that `W64_AHEAD_PAUSE` may ask for, in ms.
pub(crate) const MAX_PAUSE_MS: u32 = 1000;

/// Factory thread count: 1 (kept low for heat; capped by `available - 2`, at least 1).
pub(crate) fn factory_threads(available: usize) -> usize {
    let cap = available.saturating_sub(2).max(1);
    1.min(cap)
}

/// `requested` is the `W64_AHEAD` value parsed by the C side: 0 means "factory"
/// (unset, empty or anything invalid), 1..=12 is an explicit count. Anything
/// else also falls back to the factory count. An explicit count is honoured
/// as-is, even above `available - 2`, so other values can be tried on device.
pub(crate) fn resolve_threads(requested: i32, available: usize) -> usize {
    if (1..=12).contains(&requested) {
        requested as usize
    } else {
        factory_threads(available)
    }
}

/// Clamp `W64_AHEAD_PAUSE` to the reasonable top.
pub(crate) fn clamp_pause(pause_ms: u32) -> u32 {
    pause_ms.min(MAX_PAUSE_MS)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn factory_is_one() {
        assert_eq!(factory_threads(8), 1);
        assert_eq!(factory_threads(16), 1);
        assert_eq!(factory_threads(4), 1);
        assert_eq!(factory_threads(3), 1);
        assert_eq!(factory_threads(2), 1);
        assert_eq!(factory_threads(1), 1);
        assert_eq!(factory_threads(0), 1);
    }

    #[test]
    fn explicit_counts_are_honoured() {
        assert_eq!(resolve_threads(1, 8), 1);
        assert_eq!(resolve_threads(2, 8), 2);
        assert_eq!(resolve_threads(12, 8), 12);
        assert_eq!(resolve_threads(6, 4), 6);
    }

    #[test]
    fn anything_else_is_the_factory_count() {
        for requested in [0, -1, 13, 999] {
            assert_eq!(resolve_threads(requested, 8), 1, "requested={requested}");
            assert_eq!(resolve_threads(requested, 3), 1, "requested={requested}");
        }
    }

    #[test]
    fn pause_is_clamped() {
        assert_eq!(clamp_pause(0), 0);
        assert_eq!(clamp_pause(50), 50);
        assert_eq!(clamp_pause(FACTORY_PAUSE_MS), 100);
        assert_eq!(clamp_pause(1000), 1000);
        assert_eq!(clamp_pause(60_000), 1000);
    }
}
