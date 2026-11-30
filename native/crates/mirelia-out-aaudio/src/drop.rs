//! What dropping an output stream does with the audio still buffered in the device.

use std::time::Duration;

/// Longest a play-out drop waits, whatever the buffer holds.
const PLAY_OUT_MAX: Duration = Duration::from_secs(2);
/// Margin after the computed tail, for the last block to leave the device.
const PLAY_OUT_MARGIN: Duration = Duration::from_millis(20);

/// How a stream drop treats the device buffer.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum DropAction {
    /// Stop the stream and let the buffered tail finish playing (bounded wait).
    PlayOut,
    /// Pause and flush: the buffered tail is discarded at once.
    Cut,
    /// Close without any state change; used when the stream is already dead.
    CloseOnly,
}

/// `device_lost` wins over everything, because a dead stream never finishes a wait; then
/// `play_out` picks [`DropAction::PlayOut`], and everything else is a [`DropAction::Cut`].
pub fn drop_action(play_out: bool, device_lost: bool) -> DropAction {
    if device_lost {
        DropAction::CloseOnly
    } else if play_out {
        DropAction::PlayOut
    } else {
        DropAction::Cut
    }
}

/// Time the device still needs to play `written - read` queued frames at `rate`. A negative
/// count is an AAudio error result and `read > written` is nonsense; both give no tail.
pub fn tail_duration(written: i64, read: i64, rate: u32) -> Duration {
    if written < 0 || read < 0 || written <= read {
        return Duration::ZERO;
    }
    let nanos = u128::from((written - read) as u64) * 1_000_000_000 / u128::from(rate.max(1));
    Duration::from_nanos(u64::try_from(nanos).unwrap_or(u64::MAX))
}

/// Upper bound for the whole play-out step: the time the buffer's full capacity takes to
/// play plus 100 ms, but at most [`PLAY_OUT_MAX`].
pub fn play_out_budget(capacity_frames: i32, rate: u32) -> Duration {
    let capacity = u64::try_from(capacity_frames).unwrap_or(0);
    (Duration::from_millis(capacity * 1000 / u64::from(rate.max(1))) + Duration::from_millis(100))
        .min(PLAY_OUT_MAX)
}

/// How much longer to sleep, `elapsed` after the stop request, so that the queued `tail` plus a
/// margin has played. The step as a whole never exceeds `budget`.
pub fn play_out_sleep(tail: Duration, elapsed: Duration, budget: Duration) -> Duration {
    (tail + PLAY_OUT_MARGIN).min(budget).saturating_sub(elapsed)
}

#[cfg(test)]
mod tests {
    use super::*;

    const MS: fn(u64) -> Duration = Duration::from_millis;

    #[test]
    fn tail_is_queued_frames_over_rate() {
        assert_eq!(tail_duration(48_000 + 2_400, 48_000, 48_000), MS(50));
        assert_eq!(
            tail_duration(4_012, 0, 44_100),
            Duration::from_nanos(90_975_056)
        );
    }

    #[test]
    fn tail_is_zero_for_drained_or_garbage_counts() {
        assert_eq!(tail_duration(100, 100, 48_000), Duration::ZERO);
        assert_eq!(tail_duration(100, 200, 48_000), Duration::ZERO);
        assert_eq!(tail_duration(-1, 0, 48_000), Duration::ZERO);
        assert_eq!(tail_duration(100, -1, 48_000), Duration::ZERO);
        assert_eq!(tail_duration(-4, -9, 48_000), Duration::ZERO);
    }

    #[test]
    fn tail_survives_extreme_counts_and_zero_rate() {
        assert!(tail_duration(i64::MAX, 0, 1) > Duration::from_secs(1 << 30));
        assert_eq!(tail_duration(1, 0, 0), Duration::from_secs(1));
    }

    #[test]
    fn budget_follows_capacity_and_is_capped() {
        assert_eq!(play_out_budget(4_800, 48_000), MS(200));
        assert_eq!(play_out_budget(0, 48_000), MS(100));
        assert_eq!(play_out_budget(-5, 48_000), MS(100));
        assert_eq!(play_out_budget(480_000, 48_000), PLAY_OUT_MAX);
    }

    #[test]
    fn sleep_is_the_tail_and_margin_minus_time_already_spent() {
        assert_eq!(play_out_sleep(MS(50), MS(0), MS(200)), MS(70));
        assert_eq!(play_out_sleep(MS(50), MS(30), MS(200)), MS(40));
    }

    #[test]
    fn sleep_is_zero_once_the_tail_has_passed() {
        assert_eq!(play_out_sleep(MS(50), MS(70), MS(200)), Duration::ZERO);
        assert_eq!(play_out_sleep(MS(50), MS(500), MS(200)), Duration::ZERO);
        assert_eq!(
            play_out_sleep(Duration::ZERO, MS(20), MS(200)),
            Duration::ZERO
        );
    }

    #[test]
    fn sleep_never_passes_the_budget() {
        assert_eq!(play_out_sleep(MS(900), MS(0), MS(200)), MS(200));
        assert_eq!(play_out_sleep(MS(900), MS(150), MS(200)), MS(50));
    }

    #[test]
    fn drop_action_device_lost_closes_only() {
        assert_eq!(drop_action(false, true), DropAction::CloseOnly);
        assert_eq!(drop_action(true, true), DropAction::CloseOnly);
    }

    #[test]
    fn drop_action_play_out_when_requested() {
        assert_eq!(drop_action(true, false), DropAction::PlayOut);
    }

    #[test]
    fn drop_action_cuts_by_default() {
        assert_eq!(drop_action(false, false), DropAction::Cut);
    }
}
