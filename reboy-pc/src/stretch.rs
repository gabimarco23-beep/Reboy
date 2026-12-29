//! Accélère ou ralentit le son sans changer sa hauteur, pour la vitesse du jeu.
//! Le son est découpé en petits morceaux remis bout à bout, chacun choisi là où il prolonge
//! le mieux le précédent (WSOLA). Même calcul que `TimeStretch.kt` sur le téléphone.

#[derive(Default)]
pub struct Stretch {
    input: Vec<[f32; 2]>,
    /// Début du prochain morceau dans `input`.
    pos: f64,
    /// Ce qui suit naturellement le dernier morceau : le prochain s'y fond.
    tail: Vec<[f32; 2]>,
}

impl Stretch {
    /// `data` : stéréo entrelacée à `rate` Hz ; `speed` : 1,5 = une fois et demie plus vite.
    pub fn run(&mut self, data: &[i16], rate: f64, speed: f64) -> Vec<i16> {
        // Morceaux de 12 ms, cherchés à 8 ms près
        let (half, search) = ((rate * 0.012) as usize, (rate * 0.008) as usize);
        if half == 0 || speed <= 0.0 {
            return data.to_vec();
        }
        if self.tail.len() != half {
            *self = Stretch { tail: vec![[0.0; 2]; half], ..Default::default() };
        }
        self.input.extend(data.chunks_exact(2).map(|s| [s[0] as f32, s[1] as f32]));
        let mut out = Vec::with_capacity((data.len() as f64 / speed) as usize + half * 2);
        while self.pos as usize + search + half * 2 <= self.input.len() {
            let start = self.best(self.pos as usize, search);
            for i in 0..half {
                let t = i as f32 / half as f32;
                for c in 0..2 {
                    out.push((self.tail[i][c] * (1.0 - t) + self.input[start + i][c] * t) as i16);
                }
            }
            self.tail.copy_from_slice(&self.input[start + half..start + half * 2]);
            self.pos += half as f64 * speed;
        }
        let done = (self.pos as usize).saturating_sub(search).min(self.input.len());
        self.input.drain(..done);
        self.pos -= done as f64;
        out
    }

    /// Le début, autour de `at`, dont le son ressemble le plus à la suite du morceau précédent.
    fn best(&self, at: usize, search: usize) -> usize {
        let step = (self.tail.len() / 96).max(1);
        let score = |start: usize| {
            let (mut dot, mut energy) = (0.0f32, 1.0f32);
            for i in (0..self.tail.len()).step_by(step) {
                let (a, b) = (self.tail[i][0] + self.tail[i][1], self.input[start + i][0] + self.input[start + i][1]);
                dot += a * b;
                energy += b * b;
            }
            dot / energy.sqrt()
        };
        let mut best = (at, score(at));
        for start in (at.saturating_sub(search)..=at + search).step_by(step) {
            let s = score(start);
            if s > best.1 {
                best = (start, s);
            }
        }
        best.0
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    /// La de 440 Hz, envoyé image par image, accéléré ou ralenti : bonne durée, même note, pas de trou.
    #[test]
    fn keeps_the_pitch() {
        for (rate, speed) in [(32_768.0, 1.5), (48_000.0, 0.5), (48_000.0, 2.0), (32_728.0, 1.1)] {
            let mut s = Stretch::default();
            let input: Vec<i16> = (0..(rate * 2.0) as usize).flat_map(|i| [((i as f64 / rate * 440.0 * std::f64::consts::TAU).sin() * 10_000.0) as i16; 2]).collect();
            let out: Vec<i16> = input.chunks((rate / 60.0) as usize * 2).flat_map(|c| s.run(c, rate, speed)).collect();
            let seconds = out.len() as f64 / 2.0 / rate;
            assert!((seconds - 2.0 / speed).abs() < 0.06, "{speed} : {seconds} s");
            let left: Vec<i16> = out.iter().step_by(2).copied().collect();
            let mid = &left[left.len() / 4..left.len() * 3 / 4];
            let note = mid.windows(2).filter(|w| w[0] < 0 && w[1] >= 0).count() as f64 / (mid.len() as f64 / rate);
            assert!((note - 440.0).abs() < 10.0, "{speed} : {note} Hz");
            let period = (rate / 440.0) as usize + 1;
            assert!(mid.chunks_exact(period).all(|c| c.iter().any(|v| *v > 7_000)), "{speed} : trou dans le son");
        }
    }
}
