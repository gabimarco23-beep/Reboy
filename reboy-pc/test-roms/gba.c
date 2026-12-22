// Jeu de test GBA : dégradé, carré déplacé par la croix, un carré blanc par lancement (sauvegardé en SRAM),
// bandeau vert quand A est appuyé, note continue sur le canal 1.
#define REG16(a) (*(volatile unsigned short *)(a))
#define VRAM ((volatile unsigned short *)0x06000000)
#define SRAM ((volatile unsigned char *)0x0E000000)
__attribute__((used)) static const char save_type[] = "SRAM_V113";

static void box(int x, int y, int w, int h, unsigned short c) {
    for (int j = y; j < y + h; j++)
        for (int i = x; i < x + w; i++) VRAM[j * 240 + i] = c;
}

static unsigned short sky(int x, int y) { return (x >> 3) | ((y / 5) << 5) | (16 << 10); }

void main(void) {
    REG16(0x04000000) = 0x0403;
    REG16(0x04000204) = 3;
    for (int y = 0; y < 160; y++)
        for (int x = 0; x < 240; x++) VRAM[y * 240 + x] = sky(x, y);
    int boots = SRAM[0] == 'R' ? SRAM[1] : 0;
    SRAM[0] = 'R';
    SRAM[1] = ++boots;
    for (int i = 0; i < boots; i++) box(10 + i * 12, 10, 8, 8, 0x7FFF);
    REG16(0x04000084) = 0x80;
    REG16(0x04000080) = 0x1177;
    REG16(0x04000082) = 2;
    REG16(0x04000062) = 0xF080;
    REG16(0x04000064) = 0x8000 | 1750;
    int px = 112, py = 72;
    for (;;) {
        while (REG16(0x04000006) >= 160) {}
        while (REG16(0x04000006) < 160) {}
        unsigned k = ~REG16(0x04000130);
        for (int j = 0; j < 16; j++)
            for (int i = 0; i < 16; i++) VRAM[(py + j) * 240 + px + i] = sky(px + i, py + j);
        if (k & 0x10 && px < 220) px++;
        if (k & 0x20 && px > 0) px--;
        if (k & 0x40 && py > 24) py--;
        if (k & 0x80 && py < 120) py++;
        box(px, py, 16, 16, 0x001F);
        box(0, 150, 240, 10, k & 1 ? 0x03E0 : 0);
    }
}
