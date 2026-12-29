// Jeu de test N64, libre : fond rouge dessiné par la puce graphique, un carré par bouton (blanc s'il est enfoncé),
// un carré qui suit le stick, et une sauvegarde sur la cartouche (carré blanc en haut à gauche au deuxième lancement).
typedef unsigned char u8;
typedef unsigned short u16;
typedef unsigned int u32;
typedef unsigned long long u64;

#define REG(a) (*(volatile u32 *)(a))
#define VI(n) REG(0xA4400000 + 4 * (n))
#define PI(n) REG(0xA4600000 + 4 * (n))
#define SI(n) REG(0xA4800000 + (n))
#define DPC(n) REG(0xA4100000 + 4 * (n))
#define PHYS(p) ((u32)(p) & 0x1FFFFFFF)
#define RAW(p) ((void *)(PHYS(p) | 0xA0000000)) // sans cache

#define W 320
#define H 240
#define RED 0xE001
#define WHITE 0xFFFF
#define DARK 0x2109

static u64 pif_block[8] __attribute__((aligned(16)));
static u64 save_block[2] __attribute__((aligned(16)));
static u64 rdp_block[96] __attribute__((aligned(16)));
static u16 *const screens[2] = {(u16 *)0xA0300000, (u16 *)0xA0340000};

void start(void) __attribute__((section(".start")));
static void game(void);
void start(void) {
    extern u32 bss_start, bss_end;
    for (volatile u32 *p = &bss_start; p < &bss_end; p++) *p = 0;
    game();
}

/* Tout est dessiné par la puce graphique (RDP), comme dans un vrai jeu : une liste de rectangles pleins */
static volatile u32 *cmd;
static int n;
static void put(u32 a, u32 b) { cmd[n++] = a; cmd[n++] = b; }

static void box(int x, int y, int w, int h, u16 c) {
    put(0xE7000000, 0); // attendre le rectangle d'avant
    put(0xF7000000, (u32)c << 16 | c);
    put(0xF6000000 | ((x + w - 1) * 4) << 12 | (y + h - 1) * 4, (x * 4) << 12 | y * 4);
}

static void begin(u16 *fb) {
    cmd = RAW(rdp_block);
    n = 0;
    put(0xED000000, (W * 4) << 12 | H * 4);     // zone de dessin
    put(0xEF300000, 0);                         // mode « remplir »
    put(0xFF100000 | (W - 1), PHYS(fb));        // image, 16 bits par pixel
    box(0, 0, W, H, RED);
}

static void end(void) {
    put(0xE9000000, 0);
    DPC(3) = 1; // les commandes sont en mémoire vive
    DPC(0) = PHYS(rdp_block);
    DPC(1) = PHYS(rdp_block) + 4 * n;
    for (int i = 0; i < 100000 && DPC(3) & 0x40; i++) {}
}

static u32 read_pad(void) {
    volatile u32 *p = RAW(pif_block);
    for (int i = 0; i < 16; i++) p[i] = 0;
    p[0] = 0xFF010401; p[1] = 0xFFFFFFFF; p[2] = 0xFE000000; p[15] = 1; // « état de la manette », prise 1
    while (SI(0x18) & 3) {}
    SI(0) = PHYS(pif_block);
    SI(0x10) = 0x1FC007C0;
    while (SI(0x18) & 3) {}
    SI(0) = PHYS(pif_block);
    SI(4) = 0x1FC007C0;
    while (SI(0x18) & 3) {}
    return p[1];
}

static void save_dma(int write) {
    while (PI(4) & 3) {}
    PI(0) = PHYS(save_block);
    PI(1) = 0x08000000;
    PI(write ? 2 : 3) = 15;
    while (PI(4) & 3) {}
}

static void game(void) {
    // Vitesses de la cartouche côté sauvegarde
    PI(9) = 5; PI(10) = 12; PI(11) = 13; PI(12) = 2;
    volatile u32 *save = RAW(save_block);
    save_dma(0);
    int seen = save[0] == 0x5265426F && save[1] == 0x79214E36;
    save[0] = 0x5265426F; save[1] = 0x79214E36;
    save_dma(1);

    static const u32 vi[14] = {0x3202, 0, W, 2, 0, 0x03E52239, 0x20D, 0xC15, 0x0C150C15, 0x006C02EC, 0x002501FF, 0x000E0204, 0x200, 0x400};
    int back = 0;
    begin(screens[0]);
    end();
    for (int i = 0; i < 14; i++) VI(i) = i == 1 ? PHYS(screens[0]) : vi[i];
    // A, B, Z, Start, croix (haut, bas, gauche, droite), puis L, R, C (haut, bas, gauche, droite)
    static const u8 bits[14] = {31, 30, 29, 28, 27, 26, 25, 24, 21, 20, 19, 18, 17, 16};
    for (;;) {
        back ^= 1;
        u16 *fb = screens[back];
        begin(fb);
        u32 pad = read_pad();
        for (int i = 0; i < 14; i++) box(14 + 21 * i, 210, 16, 16, pad >> bits[i] & 1 ? WHITE : DARK);
        int x = (signed char)(pad >> 8), y = (signed char)pad;
        box(152 + x, 112 - y, 16, 16, WHITE);
        if (seen) box(10, 10, 16, 16, WHITE);
        end();
        while (VI(4) >= 2) {}
        VI(1) = PHYS(fb);
        while (VI(4) < 0x200) {}
    }
}
