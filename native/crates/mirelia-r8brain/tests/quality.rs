//! `R8brainResampler` against the engine's built-in `Converter` on the same input.
//!
//! Each test prints one table line per rate pair (`--nocapture`) and asserts only that
//! r8brain is not worse than the built-in, plus the start-up latency bound. A sine of known
//! frequency is fitted to the output by least squares (`a*sin + b*cos + c`), and what the
//! fit leaves is the distortion plus noise, so no FFT is needed.

use std::f64::consts::TAU;
use std::sync::RwLock;
use std::time::{Duration, Instant};

use mirelia_audio::resample::{Converter, ResamplerFactory, StreamResampler};
use mirelia_r8brain::R8brainFactory;

// Pairs of the contract tests.
const PAIRS: [(u32, u32); 7] = [
    (44100, 48000),
    (48000, 44100),
    (88200, 48000),
    (96000, 48000),
    (192000, 48000),
    (22050, 48000),
    (44100, 96000),
];

const SECONDS: u32 = 3;
const AMPLITUDE: f64 = 0.5;
// "Not worse" allows this much over the built-in, or over the floor by the second margin.
const MARGIN_DB: f64 = 1.0;
const FLOOR_MARGIN_DB: f64 = 3.0;
const FLATNESS_MARGIN_DB: f64 = 0.01;

// The timing test takes this exclusively, so no other test thread competes for the CPU
// while it measures.
static CPU: RwLock<()> = RwLock::new(());

fn shared() -> std::sync::RwLockReadGuard<'static, ()> {
    CPU.read().unwrap_or_else(|e| e.into_inner())
}

type Engine = Box<dyn StreamResampler>;

// Both resamplers for one pair, mono, r8brain first.
fn engines(in_rate: u32, out_rate: u32, channels: usize) -> [(&'static str, Engine); 2] {
    [
        (
            "r8brain",
            R8brainFactory
                .create(in_rate, out_rate, channels)
                .expect("r8brain create"),
        ),
        (
            "builtin",
            Box::new(Converter::new(in_rate, out_rate, channels)),
        ),
    ]
}

// A sine of `freq` Hz at `rate`, generated in f64 and rounded once to f32.
fn sine(freq: f64, rate: u32, frames: usize) -> Vec<f32> {
    (0..frames)
        .map(|n| (AMPLITUDE * (TAU * freq * n as f64 / f64::from(rate)).sin()) as f32)
        .collect()
}

// The block size a decoder hands over; any value gives the same output.
fn convert(conv: &mut dyn StreamResampler, signal: &[f32]) -> Vec<f32> {
    let mut out = Vec::new();
    for block in signal.chunks(4096) {
        conv.process(block, &mut out).expect("process");
    }
    conv.flush(&mut out).expect("flush");
    out
}

// The signal without its first and last 0.25 s, where the filters have settled.
fn trimmed(samples: &[f32], rate: u32) -> &[f32] {
    let edge = (rate / 4) as usize;
    &samples[edge..samples.len() - edge]
}

fn rms(samples: &[f32]) -> f64 {
    (samples.iter().map(|&s| f64::from(s).powi(2)).sum::<f64>() / samples.len() as f64).sqrt()
}

fn db(ratio: f64) -> f64 {
    20.0 * ratio.log10()
}

struct Fit {
    // Amplitude of the fitted sine.
    amplitude: f64,
    // Residual RMS over the fitted sine's RMS, in dB.
    residual_db: f64,
}

// Least-squares fit of `a*sin + b*cos + c` at the known frequency over the trimmed output.
fn fit(samples: &[f32], freq: f64, rate: u32) -> Fit {
    let edge = (rate / 4) as usize;
    let end = samples.len() - edge;
    let basis = |n: usize| {
        let phase = TAU * freq * n as f64 / f64::from(rate);
        [phase.sin(), phase.cos(), 1.0]
    };

    // Normal equations A x = y for x = (a, b, c).
    let mut a = [[0.0_f64; 3]; 3];
    let mut y = [0.0_f64; 3];
    for (n, &s) in samples.iter().enumerate().take(end).skip(edge) {
        let v = basis(n);
        for i in 0..3 {
            for j in 0..3 {
                a[i][j] += v[i] * v[j];
            }
            y[i] += v[i] * f64::from(s);
        }
    }
    // Gaussian elimination with partial pivoting.
    for col in 0..3 {
        let pivot = (col..3)
            .max_by(|&i, &j| a[i][col].abs().total_cmp(&a[j][col].abs()))
            .unwrap();
        a.swap(col, pivot);
        y.swap(col, pivot);
        for row in col + 1..3 {
            let k = a[row][col] / a[col][col];
            for j in col..3 {
                a[row][j] -= k * a[col][j];
            }
            y[row] -= k * y[col];
        }
    }
    let mut x = [0.0_f64; 3];
    for row in (0..3).rev() {
        let tail: f64 = (row + 1..3).map(|j| a[row][j] * x[j]).sum();
        x[row] = (y[row] - tail) / a[row][row];
    }

    let mut square = 0.0;
    for (n, &s) in samples.iter().enumerate().take(end).skip(edge) {
        let v = basis(n);
        let model = x[0] * v[0] + x[1] * v[1] + x[2];
        square += (f64::from(s) - model).powi(2);
    }
    let residual = (square / (end - edge) as f64).sqrt();
    let amplitude = x[0].hypot(x[1]);
    Fit {
        amplitude,
        residual_db: db(residual / (amplitude / 2.0_f64.sqrt())),
    }
}

// The fit of an ideal f32 sine generated at the output rate: what rounding to f32 and
// the fit itself leave.
fn floor_db(freq: f64, out_rate: u32) -> f64 {
    let ideal = sine(freq, out_rate, (SECONDS * out_rate) as usize);
    fit(&ideal, freq, out_rate).residual_db
}

fn pair_name(in_rate: u32, out_rate: u32) -> String {
    format!("{in_rate}->{out_rate}")
}

fn report(test: &str, pair: &str, detail: &str, ok: bool) {
    println!(
        "quality | {test:<24} | {pair:<13} | {detail} | {}",
        if ok { "ok" } else { "WORSE" }
    );
}

// Converts `freq` Hz at `in_rate` with both resamplers and returns the outputs
// (r8brain, built-in), each exactly `SECONDS` long.
fn convert_tone(freq: f64, in_rate: u32, out_rate: u32) -> [Vec<f32>; 2] {
    let signal = sine(freq, in_rate, (SECONDS * in_rate) as usize);
    engines(in_rate, out_rate, 1).map(|(name, mut conv)| {
        let out = convert(&mut *conv, &signal);
        assert_eq!(out.len(), (SECONDS * out_rate) as usize, "{name} length");
        out
    })
}

// r8brain <= max(built-in + 1 dB, floor + 3 dB)
fn not_worse(r8brain: f64, builtin: f64, floor: f64) -> (f64, bool) {
    let limit = (builtin + MARGIN_DB).max(floor + FLOOR_MARGIN_DB);
    (limit, r8brain <= limit)
}

// Residual of `freq` Hz through each pair, not worse than the built-in. Returns the failed
// pairs.
fn residual_table(test: &str, freq: f64, pairs: &[(u32, u32)]) -> Vec<String> {
    let mut failed = Vec::new();
    for &(in_rate, out_rate) in pairs {
        let [r8b, built] = convert_tone(freq, in_rate, out_rate);
        let r8b = fit(&r8b, freq, out_rate).residual_db;
        let built = fit(&built, freq, out_rate).residual_db;
        let floor = floor_db(freq, out_rate);
        let (limit, ok) = not_worse(r8b, built, floor);
        let pair = pair_name(in_rate, out_rate);
        report(
            test,
            &pair,
            &format!(
                "{freq:>7.0} Hz r8brain {r8b:8.2} dB builtin {built:8.2} dB floor {floor:8.2} dB limit {limit:8.2} dB"
            ),
            ok,
        );
        if !ok {
            failed.push(format!("{pair}: {r8b:.2} dB > {limit:.2} dB"));
        }
    }
    failed
}

#[test]
fn thd_n_not_worse_than_builtin() {
    let _shared = shared();
    let failed = residual_table("thd_n", 997.0, &PAIRS);
    assert!(failed.is_empty(), "{failed:?}");
}

#[test]
fn high_tone_images_not_worse_than_builtin() {
    let _shared = shared();
    let failed = residual_table(
        "high_tone_images",
        19_000.0,
        &[(44100, 48000), (44100, 96000)],
    );
    assert!(failed.is_empty(), "{failed:?}");
}

#[test]
fn alias_rejection_not_worse_than_builtin() {
    let _shared = shared();
    let mut failed = Vec::new();
    for (freq, in_rate, out_rate) in [(23_000.0, 48000, 44100), (26_000.0, 96000, 48000)] {
        let signal = sine(freq, in_rate, (SECONDS * in_rate) as usize);
        let input = rms(trimmed(&signal, in_rate));
        let [r8b, built] = convert_tone(freq, in_rate, out_rate);
        let r8b = db(rms(trimmed(&r8b, out_rate)) / input);
        let built = db(rms(trimmed(&built, out_rate)) / input);
        // The tone is above the output's Nyquist, so the floor is that of a sine at the
        // output rate in the audible range.
        let floor = floor_db(997.0, out_rate);
        let (limit, ok) = not_worse(r8b, built, floor);
        let pair = pair_name(in_rate, out_rate);
        report(
            "alias_rejection",
            &pair,
            &format!(
                "{freq:>7.0} Hz r8brain {r8b:8.2} dB builtin {built:8.2} dB floor {floor:8.2} dB limit {limit:8.2} dB"
            ),
            ok,
        );
        if !ok {
            failed.push(format!("{pair}: {r8b:.2} dB > {limit:.2} dB"));
        }
    }
    assert!(failed.is_empty(), "{failed:?}");
}

#[test]
fn passband_flatness_not_worse_than_builtin() {
    let _shared = shared();
    const TONES: [f64; 8] = [
        20.0, 100.0, 1_000.0, 5_000.0, 10_000.0, 15_000.0, 18_000.0, 20_000.0,
    ];
    let mut failed = Vec::new();
    for (in_rate, out_rate) in [(44100, 48000), (48000, 44100)] {
        // Gain per tone in dB, per resampler.
        let mut gains = [Vec::new(), Vec::new()];
        for freq in TONES {
            let outputs = convert_tone(freq, in_rate, out_rate);
            for (gain, out) in gains.iter_mut().zip(&outputs) {
                gain.push(db(fit(out, freq, out_rate).amplitude / AMPLITUDE));
            }
        }
        let worst = |gain: &[f64]| gain.iter().fold(0.0_f64, |m, g| m.max(g.abs()));
        let (r8b, built) = (worst(&gains[0]), worst(&gains[1]));
        let limit = built + FLATNESS_MARGIN_DB;
        let ok = r8b <= limit;
        let pair = pair_name(in_rate, out_rate);
        let per_tone = TONES
            .iter()
            .zip(gains[0].iter().zip(&gains[1]))
            .map(|(f, (r, b))| format!("{f:.0}Hz {r:+.6}/{b:+.6}"))
            .collect::<Vec<_>>()
            .join(", ");
        report(
            "passband_flatness",
            &pair,
            &format!(
                "max |gain| r8brain {r8b:.6} dB builtin {built:.6} dB limit {limit:.6} dB ({per_tone})"
            ),
            ok,
        );
        if !ok {
            failed.push(format!("{pair}: {r8b:.4} dB > {limit:.4} dB"));
        }
    }
    assert!(failed.is_empty(), "{failed:?}");
}

// Input frames fed, one at a time, before the first output frame appears.
fn frames_before_first_output(conv: &mut dyn StreamResampler, in_rate: u32) -> u64 {
    let mut out = Vec::new();
    let mut fed = 0_u64;
    while out.is_empty() {
        // A cap keeps a resampler that never answers from looping forever.
        assert!(fed < u64::from(in_rate) * 4, "no output after {fed} frames");
        let phase = TAU * 997.0 * fed as f64 / f64::from(in_rate);
        conv.process(&[(AMPLITUDE * phase.sin()) as f32], &mut out)
            .expect("process");
        fed += 1;
    }
    fed
}

#[test]
fn startup_latency_fits_the_decode_ahead() {
    let _shared = shared();
    let mut failed = Vec::new();
    for (in_rate, out_rate) in PAIRS {
        let [(_, mut r8b), (_, mut built)] = engines(in_rate, out_rate, 1);
        let r8b = frames_before_first_output(&mut *r8b, in_rate);
        let built = frames_before_first_output(&mut *built, in_rate);
        // Below one second of input; the engine keeps 2 s buffered ahead.
        let limit = u64::from(in_rate);
        let ok = r8b < limit;
        let ms = |frames: u64| frames as f64 * 1000.0 / f64::from(in_rate);
        let pair = pair_name(in_rate, out_rate);
        report(
            "startup_latency",
            &pair,
            &format!(
                "input frames r8brain {r8b:>6} ({:7.1} ms) builtin {built:>6} ({:7.1} ms) limit {limit:>6}",
                ms(r8b),
                ms(built)
            ),
            ok,
        );
        if !ok {
            failed.push(format!("{pair}: {r8b} frames >= {limit}"));
        }
    }
    assert!(failed.is_empty(), "{failed:?}");
}

fn noise(frames: usize, channels: usize) -> Vec<f32> {
    let mut state = 0x2545_f491_u32;
    (0..frames * channels)
        .map(|_| {
            state = state.wrapping_mul(1_664_525).wrapping_add(1_013_904_223);
            (state >> 8) as f32 / (1 << 24) as f32 - 0.5
        })
        .collect()
}

#[test]
#[ignore = "timing; run with --include-ignored on a release build"]
fn realtime_factor() {
    // Waits for the other tests to finish and holds them back while it measures.
    let _exclusive = CPU.write().unwrap_or_else(|e| e.into_inner());
    const CHANNELS: usize = 2;
    const SECONDS_OF_AUDIO: u32 = 60;
    const RUNS: usize = 3;
    let (in_rate, out_rate) = (44100, 48000);
    let signal = noise((SECONDS_OF_AUDIO * in_rate) as usize, CHANNELS);

    // One thread does all the work here, so wall time is CPU time as long as nothing
    // else competes for the core.
    let timed = |make: &dyn Fn() -> Engine| -> (Duration, Duration) {
        let mut creates = Vec::new();
        let mut runs = Vec::new();
        let mut out = Vec::with_capacity(8192 * CHANNELS);
        for _ in 0..RUNS {
            let start = Instant::now();
            let mut conv = make();
            creates.push(start.elapsed());
            let start = Instant::now();
            for block in signal.chunks(4096 * CHANNELS) {
                out.clear();
                conv.process(block, &mut out).expect("process");
            }
            out.clear();
            conv.flush(&mut out).expect("flush");
            runs.push(start.elapsed());
        }
        creates.sort();
        runs.sort();
        (creates[RUNS / 2], runs[RUNS / 2])
    };

    let r8b_make = || -> Engine {
        R8brainFactory
            .create(in_rate, out_rate, CHANNELS)
            .expect("r8brain create")
    };
    let built_make = || -> Engine { Box::new(Converter::new(in_rate, out_rate, CHANNELS)) };

    // The first r8brain create in this process, before any run could have warmed r8brain's
    // shared filter cache (other tests may have, when they ran earlier in the process).
    let start = Instant::now();
    let first = r8b_make();
    let first_create = start.elapsed();
    drop(first);

    let (r8b_create, r8b_run) = timed(&r8b_make);
    let (built_create, built_run) = timed(&built_make);
    let audio = f64::from(SECONDS_OF_AUDIO);
    println!(
        "quality | realtime_factor          | {}  | stereo {SECONDS_OF_AUDIO} s: r8brain {:7.1} s audio per CPU s ({:.3} s) builtin {:7.1} s audio per CPU s ({:.3} s) | create r8brain first {:.1} us, median {:.1} us; builtin median {:.1} us",
        pair_name(in_rate, out_rate),
        audio / r8b_run.as_secs_f64(),
        r8b_run.as_secs_f64(),
        audio / built_run.as_secs_f64(),
        built_run.as_secs_f64(),
        first_create.as_secs_f64() * 1e6,
        r8b_create.as_secs_f64() * 1e6,
        built_create.as_secs_f64() * 1e6,
    );
}
