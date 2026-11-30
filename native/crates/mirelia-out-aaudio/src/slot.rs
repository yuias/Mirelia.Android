//! Single-owner hand-off of the engine's render callback.
//!
//! The callback normally runs on the AAudio data thread. When the device disconnects, that
//! thread stops being called, yet the engine's worker still waits for the callback to
//! acknowledge a flush. A pump thread then takes the callback over and keeps calling it at
//! real-time pace. This module owns the state machine that keeps the two from ever running
//! the callback at the same time.

use std::cell::UnsafeCell;
use std::sync::Arc;
use std::sync::atomic::{AtomicU8, Ordering};
use std::time::Duration;

/// Nobody is running the callback.
const IDLE: u8 = 0;
/// The data path is inside the callback.
const BUSY: u8 = 1;
/// The pump owns the callback. Terminal: nothing ever leaves this state.
const PUMP: u8 = 2;

/// A callback with exactly one owner at a time: the data path while the state is `BUSY`,
/// the pump once it is `PUMP`.
pub struct RenderSlot<C> {
    state: AtomicU8,
    callback: UnsafeCell<C>,
}

// SAFETY: `callback` is only dereferenced by the holder of exclusive ownership. `run` gets it
// through an `IDLE -> BUSY` compare-exchange and gives it back by storing `IDLE`;
// `PumpAccess` gets it through the single `IDLE -> PUMP` compare-exchange, after which no
// transition out of `PUMP` exists. So two threads never hold `&mut C` at once, and `C` only
// has to be `Send` to move between those owners.
unsafe impl<C: Send> Sync for RenderSlot<C> {}

impl<C> RenderSlot<C> {
    pub fn new(callback: C) -> Self {
        Self {
            state: AtomicU8::new(IDLE),
            callback: UnsafeCell::new(callback),
        }
    }

    /// Data path: runs `f` on the callback unless the pump owns it. Never blocks. `None`
    /// means the caller must produce silence and stop.
    pub fn run<R>(&self, f: impl FnOnce(&mut C) -> R) -> Option<R> {
        self.state
            .compare_exchange(IDLE, BUSY, Ordering::Acquire, Ordering::Relaxed)
            .ok()?;

        // Gives the callback back even if `f` unwinds.
        struct Release<'a>(&'a AtomicU8);
        impl Drop for Release<'_> {
            fn drop(&mut self) {
                self.0.store(IDLE, Ordering::Release);
            }
        }
        let _release = Release(&self.state);

        // SAFETY: the successful `IDLE -> BUSY` exchange above makes this thread the only
        // owner until `_release` stores `IDLE`.
        Some(f(unsafe { &mut *self.callback.get() }))
    }

    /// Pump side: waits for the data path to leave the callback (retrying every 1 ms while it
    /// is busy), then takes the callback over for good. `None` when `give_up` says so while
    /// waiting, or when the pump already owns it.
    pub fn take_over(self: &Arc<Self>, give_up: impl Fn() -> bool) -> Option<PumpAccess<C>> {
        loop {
            match self
                .state
                .compare_exchange(IDLE, PUMP, Ordering::Acquire, Ordering::Relaxed)
            {
                Ok(_) => return Some(PumpAccess { slot: self.clone() }),
                Err(PUMP) => return None,
                Err(_) if give_up() => return None,
                Err(_) => std::thread::sleep(Duration::from_millis(1)),
            }
        }
    }
}

/// Proof that the pump owns the callback. Only [`RenderSlot::take_over`] creates one, and
/// only once per slot.
pub struct PumpAccess<C> {
    slot: Arc<RenderSlot<C>>,
}

impl<C> PumpAccess<C> {
    pub fn call<R>(&mut self, f: impl FnOnce(&mut C) -> R) -> R {
        // SAFETY: a `PumpAccess` exists only after the `IDLE -> PUMP` exchange succeeded, and
        // `PUMP` is terminal, so this is the only owner; `&mut self` keeps the borrow unique.
        f(unsafe { &mut *self.slot.callback.get() })
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::sync::atomic::AtomicBool;
    use std::sync::mpsc;

    #[test]
    fn slot_data_path_calls_callback() {
        let slot = RenderSlot::new(0u32);
        assert_eq!(
            slot.run(|calls| {
                *calls += 1;
                *calls
            }),
            Some(1)
        );
        assert_eq!(slot.run(|calls| *calls), Some(1));
    }

    #[test]
    fn slot_pump_takeover_waits_for_busy() {
        let slot = Arc::new(RenderSlot::new(()));
        let finished = Arc::new(AtomicBool::new(false));
        let (entered_tx, entered_rx) = mpsc::channel();
        let (release_tx, release_rx) = mpsc::channel::<()>();
        let (busy_tx, busy_rx) = mpsc::channel();

        let data = {
            let (slot, finished) = (slot.clone(), finished.clone());
            std::thread::spawn(move || {
                slot.run(|_| {
                    entered_tx.send(()).unwrap();
                    release_rx.recv().unwrap();
                    finished.store(true, Ordering::SeqCst);
                })
                .unwrap();
            })
        };
        entered_rx.recv().unwrap();

        let pump = {
            let (slot, finished) = (slot.clone(), finished.clone());
            std::thread::spawn(move || {
                // take_over asks give_up after each refused attempt, so the first call proves
                // the pump saw the slot busy before the data path is released.
                let saw_busy = AtomicBool::new(false);
                let access = slot.take_over(|| {
                    if !saw_busy.swap(true, Ordering::SeqCst) {
                        busy_tx.send(()).unwrap();
                    }
                    false
                });
                // The takeover can only succeed after the data path left the callback.
                (access.is_some(), finished.load(Ordering::SeqCst))
            })
        };
        busy_rx.recv().unwrap();
        release_tx.send(()).unwrap();

        data.join().unwrap();
        assert_eq!(pump.join().unwrap(), (true, true));
    }

    #[test]
    fn slot_pump_takeover_gives_up_while_busy() {
        let slot = Arc::new(RenderSlot::new(()));
        slot.run(|_| assert!(slot.take_over(|| true).is_none()))
            .unwrap();
    }

    #[test]
    fn slot_data_path_silences_after_takeover() {
        let slot = Arc::new(RenderSlot::new(5u32));
        let mut pump = slot.take_over(|| false).expect("idle slot is taken over");
        assert!(slot.run(|calls| *calls += 1).is_none());
        // Ownership never comes back, and a second takeover is refused.
        assert!(slot.run(|calls| *calls += 1).is_none());
        assert!(slot.take_over(|| false).is_none());
        assert_eq!(pump.call(|calls| *calls), 5);
    }

    #[test]
    fn slot_never_calls_concurrently() {
        const CALLS: usize = 20_000;
        let slot = Arc::new(RenderSlot::new(0usize));
        let in_call = Arc::new(AtomicBool::new(false));
        let enter = |in_call: &AtomicBool, calls: &mut usize| {
            assert!(!in_call.swap(true, Ordering::SeqCst), "callback re-entered");
            *calls += 1;
            std::hint::spin_loop();
            in_call.store(false, Ordering::SeqCst);
        };

        let data: Vec<_> = (0..2)
            .map(|_| {
                let (slot, in_call) = (slot.clone(), in_call.clone());
                std::thread::spawn(move || {
                    (0..CALLS)
                        .filter(|_| slot.run(|calls| enter(&in_call, calls)).is_some())
                        .count()
                })
            })
            .collect();
        let pump = {
            let (slot, in_call) = (slot.clone(), in_call.clone());
            std::thread::spawn(move || {
                let mut access = slot.take_over(|| false).expect("pump takes over");
                for _ in 0..CALLS {
                    access.call(|calls| enter(&in_call, calls));
                }
                access.call(|calls| *calls)
            })
        };

        let data_calls: usize = data.into_iter().map(|t| t.join().unwrap()).sum();
        let pump_total = pump.join().unwrap();
        // The pump saw every call the data threads completed before the takeover, plus its own.
        assert_eq!(pump_total, data_calls + CALLS);
    }
}
