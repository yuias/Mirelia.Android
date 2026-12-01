//! The pinned engine with `R8brainFactory`: a fixed output rate lets a track at another
//! rate join gaplessly, a follow-the-source engine still refuses it.

use std::f64::consts::TAU;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, AtomicUsize, Ordering};
use std::sync::{Arc, Mutex};
use std::thread::JoinHandle;
use std::time::{Duration, Instant};

use mirelia_audio::engine::{Engine, EngineError, LoadParams, Slot};
use mirelia_audio::events::{EngineEvent, EventKind, EventSink};
use mirelia_audio::output::{
    DeviceInfo, OutputBackend, OutputError, OutputStream, RenderCallback, RenderInfo, ShareMode,
    StreamFormat, StreamOptions,
};
use mirelia_audio::resample::{ResamplerError, ResamplerFactory, StreamResampler};
use mirelia_audio::{DitherMode, EngineConfig};
use mirelia_r8brain::R8brainFactory;

const OUT_RATE: u32 = 48_000;
const BLOCK_FRAMES: usize = 480;
const BLOCK_PERIOD: Duration = Duration::from_millis(10);

/// What the fake backend saw, shared with the test.
#[derive(Default)]
struct BackendLog {
    opened: Mutex<Vec<StreamFormat>>,
    rendered: Mutex<Vec<f32>>,
}

struct FakeBackend(Arc<BackendLog>);

/// Pulls the render callback in 480-frame blocks, one per 10 ms of wall time. The decode
/// worker's refill waits assume a sound card that drains in real time, and its flush
/// handshake needs a running render thread, so the stream pulls on its own thread like a
/// device would.
struct FakeStream {
    format: StreamFormat,
    stop: Arc<AtomicBool>,
    join: Option<JoinHandle<()>>,
}

impl OutputStream for FakeStream {
    fn format(&self) -> StreamFormat {
        self.format
    }
}

impl Drop for FakeStream {
    fn drop(&mut self) {
        self.stop.store(true, Ordering::Release);
        if let Some(join) = self.join.take() {
            let _ = join.join();
        }
    }
}

impl OutputBackend for FakeBackend {
    fn name(&self) -> &'static str {
        "fake"
    }

    fn enumerate(&mut self) -> Result<Vec<DeviceInfo>, OutputError> {
        Ok(vec![self.probe_device(None)?])
    }

    fn probe_device(&mut self, _device_id: Option<&str>) -> Result<DeviceInfo, OutputError> {
        Ok(DeviceInfo {
            id: "fake".into(),
            name: "fake".into(),
            is_default: true,
            native_rate: OUT_RATE,
            native_channels: 2,
        })
    }

    fn open_stream(
        &mut self,
        _device_id: Option<&str>,
        format: StreamFormat,
        _options: StreamOptions,
        mut callback: RenderCallback,
        _events: EventSink,
    ) -> Result<Box<dyn OutputStream>, OutputError> {
        self.0.opened.lock().unwrap().push(format);
        let log = self.0.clone();
        let stop = Arc::new(AtomicBool::new(false));
        let stop_thread = stop.clone();
        let join = std::thread::spawn(move || {
            let mut block = vec![0.0f32; BLOCK_FRAMES * usize::from(format.channels)];
            let mut next = Instant::now();
            while !stop_thread.load(Ordering::Acquire) {
                callback(&mut block, &RenderInfo::default());
                log.rendered.lock().unwrap().extend_from_slice(&block);
                next += BLOCK_PERIOD;
                if let Some(wait) = next.checked_duration_since(Instant::now()) {
                    std::thread::sleep(wait);
                }
            }
        });
        Ok(Box::new(FakeStream {
            format,
            stop,
            join: Some(join),
        }))
    }
}

/// Records every `create` request and delegates to r8brain.
#[derive(Default)]
struct CountingFactory {
    requests: Mutex<Vec<(u32, u32, usize)>>,
}

impl ResamplerFactory for CountingFactory {
    fn create(
        &self,
        in_rate: u32,
        out_rate: u32,
        channels: usize,
    ) -> Result<Box<dyn StreamResampler>, ResamplerError> {
        self.requests
            .lock()
            .unwrap()
            .push((in_rate, out_rate, channels));
        R8brainFactory.create(in_rate, out_rate, channels)
    }
}

struct TempWav(PathBuf);

impl Drop for TempWav {
    fn drop(&mut self) {
        let _ = std::fs::remove_file(&self.0);
    }
}

/// Writes `seconds` of a 16-bit stereo 440 Hz sine that starts `start_seconds` into the
/// tone, so a second file can continue the phase of the first.
fn write_sine_wav(rate: u32, start_seconds: f64, seconds: f64) -> TempWav {
    static COUNTER: AtomicUsize = AtomicUsize::new(0);

    let frames = (f64::from(rate) * seconds) as usize;
    let data_len = (frames * 4) as u32;
    let mut bytes = Vec::with_capacity(44 + frames * 4);
    bytes.extend_from_slice(b"RIFF");
    bytes.extend_from_slice(&(36 + data_len).to_le_bytes());
    bytes.extend_from_slice(b"WAVEfmt ");
    bytes.extend_from_slice(&16u32.to_le_bytes());
    bytes.extend_from_slice(&1u16.to_le_bytes()); // PCM
    bytes.extend_from_slice(&2u16.to_le_bytes());
    bytes.extend_from_slice(&rate.to_le_bytes());
    bytes.extend_from_slice(&(rate * 4).to_le_bytes());
    bytes.extend_from_slice(&4u16.to_le_bytes());
    bytes.extend_from_slice(&16u16.to_le_bytes());
    bytes.extend_from_slice(b"data");
    bytes.extend_from_slice(&data_len.to_le_bytes());
    for n in 0..frames {
        let t = start_seconds + n as f64 / f64::from(rate);
        let sample = ((TAU * 440.0 * t).sin() * 0.5 * f64::from(i16::MAX)).round() as i16;
        for _ in 0..2 {
            bytes.extend_from_slice(&sample.to_le_bytes());
        }
    }

    let path = std::env::temp_dir().join(format!(
        "mirelia-r8brain-join-{}-{}.wav",
        std::process::id(),
        COUNTER.fetch_add(1, Ordering::Relaxed)
    ));
    std::fs::write(&path, bytes).unwrap();
    TempWav(path)
}

fn params(path: &Path, token: u64) -> LoadParams {
    LoadParams {
        path: path.to_path_buf(),
        start_frame: 0,
        end_frame: -1,
        gain_db: 0.0,
        user_token: token,
    }
}

fn engine(log: &Arc<BackendLog>) -> Engine {
    Engine::new(
        EngineConfig {
            target_latency_ms: 0,
            decode_ahead_ms: 2000,
            allow_resample: true,
            dither: DitherMode::Off,
        },
        Box::new(FakeBackend(log.clone())),
    )
}

/// Waits until the render side reports that the track with `token` has been played to its
/// end (the decode side's `QueueEmpty` comes earlier, once everything is in the ring) and
/// returns everything rendered so far.
fn wait_for_track_end(e: &mut Engine, log: &BackendLog, token: u64) -> Vec<f32> {
    let deadline = Instant::now() + Duration::from_secs(10);
    let mut events = [EngineEvent::default(); 16];
    loop {
        let n = e.poll_events(&mut events);
        assert!(
            events[..n].iter().all(|ev| ev.kind != EventKind::Error),
            "engine reported an error: {:?}",
            &events[..n]
        );
        if events[..n]
            .iter()
            .any(|ev| ev.kind == EventKind::TrackEnded && ev.token == token)
        {
            return log.rendered.lock().unwrap().clone();
        }
        assert!(
            Instant::now() < deadline,
            "track {token} did not end within 10 s"
        );
        std::thread::sleep(Duration::from_millis(5));
    }
}

#[test]
fn fixed_rate_engine_joins_other_rate_next_gaplessly() {
    let first = write_sine_wav(44_100, 0.0, 1.0);
    let second = write_sine_wav(48_000, 1.0, 1.0);
    let log = Arc::new(BackendLog::default());
    let factory = Arc::new(CountingFactory::default());
    let mut e = engine(&log);
    e.set_resampler(Some(factory.clone()));
    e.open_device(
        None,
        Some(StreamFormat {
            sample_rate: OUT_RATE,
            channels: 0,
        }),
        ShareMode::Shared,
    )
    .unwrap();

    e.load(Slot::Current, params(&first.0, 1)).unwrap();
    e.load(Slot::Next, params(&second.0, 2)).unwrap();
    e.play().unwrap();
    let out = wait_for_track_end(&mut e, &log, 2);

    assert_eq!(
        *log.opened.lock().unwrap(),
        [StreamFormat {
            sample_rate: OUT_RATE,
            channels: 2
        }]
    );
    // Only the 44.1 kHz track needs conversion; the 48 kHz one passes through.
    assert_eq!(*factory.requests.lock().unwrap(), [(44_100, OUT_RATE, 2)]);

    let (frames, _) = out.as_chunks::<2>();
    let audible: Vec<usize> = frames
        .iter()
        .enumerate()
        .filter(|(_, frame)| frame.iter().any(|s| s.abs() > 1e-3))
        .map(|(i, _)| i)
        .collect();
    let (&start, &end) = (audible.first().unwrap(), audible.last().unwrap());
    let span = end - start + 1;
    let tolerance = OUT_RATE as usize / 50;
    assert!(
        span.abs_diff(2 * OUT_RATE as usize) <= tolerance,
        "audible span is {span} frames, want {} +- {tolerance}",
        2 * OUT_RATE
    );

    // A 440 Hz sine at this level leaves a frame below 1e-6 for one frame at most, so a
    // longer run means the stream went silent at the join.
    let mut run = 0;
    for (i, frame) in frames[start..=end].iter().enumerate() {
        if frame.iter().all(|s| s.abs() < 1e-6) {
            run += 1;
            assert!(
                run < 16,
                "silent run of {run} frames ending at audible frame {i}"
            );
        } else {
            run = 0;
        }
    }
}

#[test]
fn follow_source_engine_rejects_other_rate_next() {
    let first = write_sine_wav(44_100, 0.0, 1.0);
    let second = write_sine_wav(48_000, 1.0, 1.0);
    let log = Arc::new(BackendLog::default());
    let mut e = engine(&log);
    e.set_resampler(Some(Arc::new(CountingFactory::default())));
    e.open_device(None, None, ShareMode::Shared).unwrap();

    e.load(Slot::Current, params(&first.0, 1)).unwrap();
    let err = e.load(Slot::Next, params(&second.0, 2)).unwrap_err();
    assert!(matches!(err, EngineError::Unsupported(_)), "{err:?}");
}
