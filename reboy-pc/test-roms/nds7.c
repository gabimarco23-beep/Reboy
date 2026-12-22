// Jeu de test NDS (ARM7) : lit l'écran tactile et donne la position à l'ARM9.
#define R16(a) (*(volatile unsigned short *)(a))
#define SHARED ((volatile unsigned *)0x02300000)

static int spi(int v, int hold) {
    while (R16(0x040001C0) & 0x80) {}
    R16(0x040001C0) = 0x8201 | (hold ? 0x800 : 0);
    R16(0x040001C2) = v;
    while (R16(0x040001C0) & 0x80) {}
    return R16(0x040001C2) & 255;
}

static int read(int cmd) {
    spi(cmd, 1);
    int hi = spi(0, 1);
    int lo = spi(0, 0);
    return (hi << 8 | lo) >> 3 & 0xFFF;
}

__attribute__((section(".start"))) void _start(void) {
    __asm__ volatile("ldr sp, =0x0380FF00" : : : "memory");
    __asm__ volatile("b main7");
}

__attribute__((used)) void main7(void) {
    for (;;) {
        while (R16(0x04000006) >= 192) {}
        while (R16(0x04000006) < 192) {}
        if (R16(0x04000136) & 0x40) SHARED[0] = 0;
        else SHARED[0] = 0x80000000u | read(0xD0) >> 4 | (read(0x90) >> 4) << 8;
    }
}
