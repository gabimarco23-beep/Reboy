// Jeu de test NDS (ARM9) : triangle 3D sur l'écran du haut ; écran du bas quadrillé, avec un carré
// rouge là où le stylet touche.
#define R32(a) (*(volatile unsigned *)(a))
#define R16(a) (*(volatile unsigned short *)(a))
#define R8(a) (*(volatile unsigned char *)(a))
#define BG ((volatile unsigned short *)0x06200000)
#define SHARED ((volatile unsigned *)0x02300000)

static unsigned short grid(int x, int y) { return 0x8000 | ((x & 31) == 0 || (y & 31) == 0 ? 0x7FFF : 0x2D08); }

static void vtx(int color, int x, int y) {
    R32(0x04000480) = color;
    R32(0x0400048C) = (x & 0xFFFF) | (y << 16);
    R32(0x0400048C) = 0;
}

__attribute__((section(".start"))) void _start(void) {
    __asm__ volatile("ldr sp, =0x022FFF00" : : : "memory");
    __asm__ volatile("b main9");
}

__attribute__((used)) void main9(void) {
    R32(0x04000304) = 0x820F;
    R8(0x04000242) = 0x84;
    R32(0x04000000) = 0x00010108;
    R32(0x04001000) = 0x00010405;
    R16(0x0400100C) = 0x4084;
    R16(0x04001020) = 0x100;
    R16(0x04001022) = 0;
    R16(0x04001024) = 0;
    R16(0x04001026) = 0x100;
    R32(0x04001028) = 0;
    R32(0x0400102C) = 0;
    for (int y = 0; y < 192; y++)
        for (int x = 0; x < 256; x++) BG[y * 256 + x] = grid(x, y);
    R32(0x04000350) = 0x001F0000 | (10 << 10);
    R16(0x04000354) = 0x7FFF;
    R32(0x04000580) = 255 << 16 | 191 << 24;
    for (int m = 0; m < 3; m++) {
        R32(0x04000440) = m;
        R32(0x04000454) = 0;
    }
    int lx = -1, ly = 0;
    for (;;) {
        R32(0x040004A4) = 0x001F00C0;
        R32(0x04000500) = 0;
        vtx(31, -3300, -3000);
        vtx(31 << 5, 3300, -2200);
        vtx(31 << 10 | 15, 400, 3400);
        R32(0x04000504) = 0;
        R32(0x04000540) = 0;
        while (R16(0x04000006) >= 192) {}
        while (R16(0x04000006) < 192) {}
        unsigned t = SHARED[0];
        if (lx >= 0)
            for (int j = 0; j < 12; j++)
                for (int i = 0; i < 12; i++) BG[(ly + j) * 256 + lx + i] = grid(lx + i, ly + j);
        lx = -1;
        if (t >> 31) {
            lx = (t & 255) - 6;
            ly = (t >> 8 & 255) - 6;
            lx = lx < 0 ? 0 : lx > 244 ? 244 : lx;
            ly = ly < 0 ? 0 : ly > 180 ? 180 : ly;
            for (int j = 0; j < 12; j++)
                for (int i = 0; i < 12; i++) BG[(ly + j) * 256 + lx + i] = 0x801F;
        }
    }
}
