//! Son du jeu sur les haut-parleurs du PC, avec une petite réserve (≈ 50 ms) pour rester réactif.

use cpal::traits::{DeviceTrait, HostTrait, StreamTrait};
use cpal::{FromSample, SizedSample};
use std::collections::VecDeque;
use std::sync::{Arc, Mutex};

/// Réserve visée et maximum, en secondes : au-delà, on jette le plus ancien pour ne pas prendre de retard.
const TARGET_DELAY: f32 = 0.05;
const MAX_DELAY: f32 = 0.12;

struct Ring {
    samples: VecDeque<f32>,
    out_rate: u32,
    out_channels: usize,
    // Rééchantillonnage (linéaire) d'un morceau à l'autre
    pos: f64,
    last: [f32; 2],
}

#[derive(Clone)]
pub struct AudioSink {
    ring: Arc<Mutex<Ring>>,
}

/// Le flux cpal doit rester vivant (et sur le fil qui l'a créé) : à garder dans main.
pub struct AudioDevice {
    _stream: cpal::Stream,
}

impl AudioSink {
    /// Ajoute du son reçu du téléphone (16 bits, entrelacé, `channels` = 1 ou 2).
    pub fn push(&self, data: &[i16], rate: u32, channels: u8) {
        if rate == 0 || channels == 0 {
            return;
        }
        let ch = channels.min(2) as usize;
        let src_ch = channels as usize;
        let frames = data.len() / src_ch;
        let mut ring = self.ring.lock().unwrap();
        let step = rate as f64 / ring.out_rate as f64;
        let out_ch = ring.out_channels;
        let mut pos = ring.pos;
        let mut last = ring.last;
        let sample = |i: usize, c: usize| -> f32 { data[i * src_ch + c.min(ch - 1)] as f32 / 32768.0 };
        let mut out = Vec::with_capacity(((frames as f64 / step) as usize + 2) * out_ch);
        // pos ∈ [-1, frames - 1) : -1 = dernier échantillon du morceau précédent
        while pos < frames as f64 - 1.0 {
            let i = pos.floor();
            let t = (pos - i) as f32;
            let i = i as isize;
            let mut lr = [0f32; 2];
            for (c, v) in lr.iter_mut().enumerate() {
                let a = if i < 0 { last[c] } else { sample(i as usize, c) };
                let b = sample((i + 1) as usize, c);
                *v = a + (b - a) * t;
            }
            match out_ch {
                1 => out.push((lr[0] + lr[1]) * 0.5),
                n => {
                    out.push(lr[0]);
                    out.push(lr[1]);
                    out.extend(std::iter::repeat(0.0).take(n - 2));
                }
            }
            pos += step;
        }
        if frames > 0 {
            last = [sample(frames - 1, 0), sample(frames - 1, 1)];
            pos -= frames as f64;
        }
        ring.pos = pos.max(-1.0);
        ring.last = last;
        ring.samples.extend(out);
        let max = (ring.out_rate as f32 * MAX_DELAY) as usize * out_ch;
        if ring.samples.len() > max {
            let keep = (ring.out_rate as f32 * TARGET_DELAY) as usize * out_ch;
            let drop = ring.samples.len() - keep;
            ring.samples.drain(..drop);
        }
    }

    /// Fin de partie : on vide la réserve.
    pub fn clear(&self) {
        let mut ring = self.ring.lock().unwrap();
        ring.samples.clear();
        ring.pos = 0.0;
    }
}

/// Ouvre la sortie son par défaut du PC. `None` si aucune n'est disponible (le jeu s'affiche quand même).
pub fn open() -> (AudioSink, Option<AudioDevice>) {
    let fallback = || AudioSink {
        ring: Arc::new(Mutex::new(Ring { samples: VecDeque::new(), out_rate: 48_000, out_channels: 2, pos: 0.0, last: [0.0; 2] })),
    };
    let host = cpal::default_host();
    let Some(device) = host.default_output_device() else {
        eprintln!("ReBoy Remote : aucune sortie son");
        return (fallback(), None);
    };
    let Ok(config) = device.default_output_config() else {
        return (fallback(), None);
    };
    let format = config.sample_format();
    let config: cpal::StreamConfig = config.into();
    let sink = AudioSink {
        ring: Arc::new(Mutex::new(Ring {
            samples: VecDeque::new(),
            out_rate: config.sample_rate.0,
            out_channels: config.channels as usize,
            pos: 0.0,
            last: [0.0; 2],
        })),
    };
    let stream = match format {
        cpal::SampleFormat::F32 => build::<f32>(&device, &config, sink.clone()),
        cpal::SampleFormat::I16 => build::<i16>(&device, &config, sink.clone()),
        cpal::SampleFormat::U16 => build::<u16>(&device, &config, sink.clone()),
        cpal::SampleFormat::I32 => build::<i32>(&device, &config, sink.clone()),
        _ => None,
    };
    match stream {
        Some(s) => {
            let _ = s.play();
            (sink, Some(AudioDevice { _stream: s }))
        }
        None => (sink, None),
    }
}

fn build<T: SizedSample + FromSample<f32>>(device: &cpal::Device, config: &cpal::StreamConfig, sink: AudioSink) -> Option<cpal::Stream> {
    device
        .build_output_stream(
            config,
            move |out: &mut [T], _| {
                let mut ring = sink.ring.lock().unwrap();
                for s in out.iter_mut() {
                    *s = T::from_sample(ring.samples.pop_front().unwrap_or(0.0));
                }
            },
            |e| eprintln!("ReBoy Remote : erreur son : {e}"),
            None,
        )
        .ok()
}

#[cfg(test)]
mod tests {
    use super::*;

    fn sink(rate: u32, ch: usize) -> AudioSink {
        AudioSink { ring: Arc::new(Mutex::new(Ring { samples: VecDeque::new(), out_rate: rate, out_channels: ch, pos: 0.0, last: [0.0; 2] })) }
    }

    #[test]
    fn same_rate_keeps_length() {
        let s = sink(48_000, 2);
        let data = vec![1000i16; 800 * 2];
        for _ in 0..5 {
            s.push(&data, 48_000, 2);
        }
        let n = s.ring.lock().unwrap().samples.len();
        assert!((n as i64 - 8_000).abs() <= 20, "{n}");
    }

    #[test]
    fn upsample_mono_to_stereo() {
        let s = sink(48_000, 2);
        let data = vec![1000i16; 400];
        for _ in 0..5 {
            s.push(&data, 24_000, 1);
        }
        let n = s.ring.lock().unwrap().samples.len();
        assert!((n as i64 - 8_000).abs() <= 40, "{n}");
    }

    #[test]
    fn caps_delay() {
        let s = sink(48_000, 2);
        let data = vec![0i16; 48_000 * 2];
        s.push(&data, 48_000, 2);
        let n = s.ring.lock().unwrap().samples.len();
        assert!(n <= (48_000.0 * MAX_DELAY) as usize * 2);
    }
}
