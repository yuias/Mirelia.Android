//! What dropping an output stream does with the audio still buffered in the device.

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

#[cfg(test)]
mod tests {
    use super::*;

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
