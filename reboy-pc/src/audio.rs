//! Son du jeu. Le débit est ajusté en continu (± 1 %) d'après la réserve restante : l'image peut
//! suivre l'écran exactement sans que le son ne craque ni ne prenne de retard.

use cpal::traits::{DeviceTrait, HostTrait, StreamTrait};
use cpal::{FromSample, SizedSample};
use std::collections::VecDeque;
use std::sync::{Arc, Mutex};

/// Réserve visée, en secondes.
const TARGET: f64 = 0.055;
const MAX: f64 = 0.16;

struct Ring {
    samples: VecDeque<[f32; 2]>,
    /// Le son attend que la réserve soit pleine avant de (re)partir.
    primed: bool,
}

/// Change la fréquence d'un son reçu par morceaux.
#[derive(Default)]
pub struct Resampler {
    /// ∈ [-1, longueur - 1) : -1 = dernier échantillon du morceau précédent
    pos: f64,
    last: [f32; 2],
}

impl Resampler {
    /// `data` : stéréo entrelacée ; `step` : échantillons lus pour un échantillon écrit.
    pub fn run(&mut self, data: &[i16], step: f64, mut out: impl FnMut([f32; 2])) {
        let frames = data.len() / 2;
        if frames == 0 {
            return;
        }
        let at = |i: usize| [data[i * 2] as f32 / 32768.0, data[i * 2 + 1] as f32 / 32768.0];
        while self.pos < frames as f64 - 1.0 {
            let i = self.pos.floor();
            let t = (self.pos - i) as f32;
            let a = if i < 0.0 { self.last } else { at(i as usize) };
            let b = at((i + 1.0) as usize);
            out([a[0] + (b[0] - a[0]) * t, a[1] + (b[1] - a[1]) * t]);
            self.pos += step;
        }
        self.last = at(frames - 1);
        self.pos = (self.pos - frames as f64).max(-1.0);
    }
}

pub struct Audio {
    ring: Arc<Mutex<Ring>>,
    rate: f64,
    resampler: Resampler,
    pub volume: f32,
    stream: Option<cpal::Stream>,
}

impl Audio {
    pub fn open() -> Audio {
        let ring = Arc::new(Mutex::new(Ring { samples: VecDeque::new(), primed: false }));
        let mut audio = Audio { ring: ring.clone(), rate: 48_000.0, resampler: Resampler::default(), volume: 1.0, stream: None };
        let Some(device) = cpal::default_host().default_output_device() else { return audio };
        let Ok(config) = device.default_output_config() else { return audio };
        let format = config.sample_format();
        let config: cpal::StreamConfig = config.into();
        audio.rate = config.sample_rate.0 as f64;
        let stream = match format {
            cpal::SampleFormat::F32 => build::<f32>(&device, &config, ring),
            cpal::SampleFormat::I16 => build::<i16>(&device, &config, ring),
            cpal::SampleFormat::U16 => build::<u16>(&device, &config, ring),
            cpal::SampleFormat::I32 => build::<i32>(&device, &config, ring),
            _ => None,
        };
        audio.stream = stream.filter(|s| s.play().is_ok());
        audio
    }

    /// Ajoute du son stéréo entrelacé, à la fréquence `src_rate` du moteur.
    pub fn push(&mut self, data: &[i16], src_rate: f64) {
        if data.len() < 2 || src_rate <= 0.0 {
            return;
        }
        let mut ring = self.ring.lock().unwrap();
        let fill = ring.samples.len() as f64 / self.rate;
        let adjust = ((fill - TARGET) / TARGET * 0.01).clamp(-0.01, 0.01);
        let step = src_rate / self.rate * (1.0 + adjust);
        let vol = self.volume;
        self.resampler.run(data, step, |s| ring.samples.push_back(s.map(|v| v * vol)));
        let max = (self.rate * MAX) as usize;
        if ring.samples.len() > max {
            let drop = ring.samples.len() - (self.rate * TARGET) as usize;
            ring.samples.drain(..drop);
        }
    }

    pub fn clear(&mut self) {
        let mut ring = self.ring.lock().unwrap();
        ring.samples.clear();
        ring.primed = false;
        self.resampler = Resampler::default();
    }
}

fn build<T: SizedSample + FromSample<f32>>(device: &cpal::Device, config: &cpal::StreamConfig, ring: Arc<Mutex<Ring>>) -> Option<cpal::Stream> {
    let ch = config.channels as usize;
    let need = (config.sample_rate.0 as f64 * TARGET * 0.8) as usize;
    device
        .build_output_stream(
            config,
            move |out: &mut [T], _| {
                let mut ring = ring.lock().unwrap();
                if !ring.primed && ring.samples.len() >= need {
                    ring.primed = true;
                }
                for frame in out.chunks_mut(ch) {
                    let s = if ring.primed { ring.samples.pop_front() } else { None };
                    if s.is_none() {
                        ring.primed = false;
                    }
                    let s = s.unwrap_or_default();
                    for (c, v) in frame.iter_mut().enumerate() {
                        *v = T::from_sample(match (ch, c) {
                            (1, _) => (s[0] + s[1]) * 0.5,
                            (_, 0 | 1) => s[c],
                            _ => 0.0,
                        });
                    }
                }
            },
            |e| eprintln!("Erreur son : {e}"),
            None,
        )
        .ok()
}

#[cfg(test)]
mod tests {
    use super::*;

    fn silent(rate: f64) -> Audio {
        Audio { ring: Arc::new(Mutex::new(Ring { samples: VecDeque::new(), primed: false })), rate, resampler: Resampler::default(), volume: 1.0, stream: None }
    }

    #[test]
    fn resamples_to_output_rate() {
        let mut a = silent(48_000.0);
        // 1/60 s à 32 768 Hz → ≈ 800 échantillons à 48 kHz
        a.push(&vec![500i16; 546 * 2], 32_768.0);
        let n = a.ring.lock().unwrap().samples.len();
        assert!((790..=815).contains(&n), "{n}");
    }

    #[test]
    fn delay_stays_bounded() {
        let mut a = silent(48_000.0);
        for _ in 0..200 {
            a.push(&vec![0i16; 1600], 48_000.0);
        }
        assert!(a.ring.lock().unwrap().samples.len() as f64 <= 48_000.0 * MAX);
    }
}
