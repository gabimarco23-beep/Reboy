//! Texte en police 8×8 (font8x8, domaine public), accents compris, pour l'écran d'accueil.

use font8x8::{UnicodeFonts, BASIC_FONTS, LATIN_FONTS};

pub struct Canvas<'a> {
    pub buf: &'a mut [u32],
    pub width: usize,
    pub height: usize,
}

impl Canvas<'_> {
    pub fn rect(&mut self, x: usize, y: usize, w: usize, h: usize, color: u32) {
        for yy in y..(y + h).min(self.height) {
            for xx in x..(x + w).min(self.width) {
                self.buf[yy * self.width + xx] = color;
            }
        }
    }

    pub fn text(&mut self, x: usize, y: usize, s: &str, color: u32) {
        self.text_scaled(x, y, s, color, 1);
    }

    pub fn text_scaled(&mut self, x: usize, y: usize, s: &str, color: u32, scale: usize) {
        let mut cx = x;
        for ch in s.chars() {
            if cx + 8 * scale > self.width {
                break;
            }
            // Les accents circonflexes de font8x8 sont illisibles : lettre de base + petit chapeau dessiné ici
            let (base, hat) = match ch {
                'â' => ('a', true),
                'ê' => ('e', true),
                'î' => ('i', true),
                'ô' => ('o', true),
                'û' => ('u', true),
                c => (c, false),
            };
            let glyph = BASIC_FONTS.get(base).or_else(|| LATIN_FONTS.get(base)).or_else(|| BASIC_FONTS.get('?')).unwrap_or([0; 8]);
            if hat {
                self.rect(cx + 3 * scale, y, scale, scale, color);
                self.rect(cx + 2 * scale, y + scale, scale, scale, color);
                self.rect(cx + 4 * scale, y + scale, scale, scale, color);
            }
            for (row, bits) in glyph.iter().enumerate() {
                for col in 0..8 {
                    if bits >> col & 1 == 1 {
                        self.rect(cx + col * scale, y + row * scale, scale, scale, color);
                    }
                }
            }
            // Police 8×8 un peu large : on resserre d'un pixel
            cx += 7 * scale;
        }
    }
}
