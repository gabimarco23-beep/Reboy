// Jeu de test 3DS : écran du haut rouge, celui du bas vert. Toucher l'écran du bas le rend bleu ;
// pousser le Circle Pad vers la droite rend celui du haut bleu. Carrés blancs : ZL (haut, à droite),
// ZR (haut, en bas à gauche), stick C vers le haut (haut, en bas à droite), nom de console qui commence
// par J (bas, en bas à droite).
typedef unsigned int u32;
typedef unsigned short u16;
typedef short s16;
typedef unsigned char u8;

#define SHARED 0x10000000u
#define SHARED_NEW 0x10002000u // boutons ajoutés par la New 3DS

void game(void);

__attribute__((naked, section(".start"))) void _start(void) { __asm__("bl game\n svc 0x03"); }

static u32 *command(void) { // tampon des messages au système, propre à ce fil
    u32 *tls;
    __asm__("mrc p15, 0, %0, c13, c0, 3" : "=r"(tls));
    return tls + 0x20;
}

static u32 send(u32 handle) {
    register u32 r0 __asm__("r0") = handle;
    __asm__ volatile("svc 0x32" : "+r"(r0) : : "r1", "r2", "r3", "r12", "lr", "memory", "cc");
    return r0;
}

static u32 connect(const char *name) {
    register u32 r0 __asm__("r0") = 0;
    register const char *r1 __asm__("r1") = name;
    __asm__ volatile("svc 0x2D" : "+r"(r0), "+r"(r1) : : "r2", "r3", "r12", "lr", "memory", "cc");
    return (u32)r1;
}

static void map(u32 handle, u32 address) { // lecture seule pour nous
    register u32 r0 __asm__("r0") = handle;
    register u32 r1 __asm__("r1") = address;
    register u32 r2 __asm__("r2") = 1;
    register u32 r3 __asm__("r3") = 0x10000000;
    __asm__ volatile("svc 0x1F" : "+r"(r0), "+r"(r1), "+r"(r2), "+r"(r3) : : "r12", "lr", "memory", "cc");
}

static void wait_ms(u32 ms) {
    register u32 r0 __asm__("r0") = ms * 1000000;
    register u32 r1 __asm__("r1") = 0;
    __asm__ volatile("svc 0x0A" : "+r"(r0), "+r"(r1) : : "r2", "r3", "r12", "lr", "memory", "cc");
}

static u32 service(u32 srv, const char *name, u32 length) {
    u32 *c = command();
    char *text = (char *)(c + 1);
    for (u32 i = 0; i < 8; i++) text[i] = i < length ? name[i] : 0;
    c[0] = 0x00050100;
    c[3] = length;
    c[4] = 0;
    send(srv);
    return c[3];
}

static u32 linear_memory(u32 size) {
    register u32 r0 __asm__("r0") = 0x10003;
    register u32 r1 __asm__("r1") = 0;
    register u32 r2 __asm__("r2") = 0;
    register u32 r3 __asm__("r3") = size;
    register u32 r4 __asm__("r4") = 3;
    __asm__ volatile("svc 0x01" : "+r"(r0), "+r"(r1), "+r"(r2), "+r"(r3), "+r"(r4) : : "r12", "lr", "memory", "cc");
    return r1;
}

static void reg(u32 gsp, u32 address, u32 value) {
    u32 *c = command();
    c[0] = 0x00010082;
    c[1] = address;
    c[2] = 4;
    c[3] = 4 << 14 | 2;
    c[4] = (u32)&value;
    send(gsp);
}

// Montre l'image rangée à cette adresse : rouge, vert et bleu sur 8 bits
static void show(u32 gsp, u32 screen, u32 image, u32 width) {
    u32 physical = image - (image < 0x30000000 ? 0x14000000 : 0x30000000) + 0x20000000;
    reg(gsp, screen + 0x5C, width << 16 | 240);
    reg(gsp, screen + 0x68, physical);
    reg(gsp, screen + 0x6C, physical);
    reg(gsp, screen + 0x70, 1);
    reg(gsp, screen + 0x78, 0);
    reg(gsp, screen + 0x90, 240 * 3);
}

// L'écran est tourné d'un quart de tour : une colonne après l'autre, de bas en haut.
// Carré blanc en haut à gauche, et dans les trois autres coins si leur bit est mis.
static void paint(u32 image, u32 width, u8 r, u8 g, u8 b, u32 corners) {
    volatile u8 *p = (volatile u8 *)image;
    for (u32 x = 0; x < width; x++)
        for (u32 y = 240; y-- > 0; p += 3) {
            u32 corner = (x >= width / 2) | (y >= 120) << 1;
            u32 white = (x < 40 || x >= width - 40) && (y < 40 || y >= 200) && (corners | 1) >> corner & 1;
            p[0] = white ? 255 : b;
            p[1] = white ? 255 : g;
            p[2] = white ? 255 : r;
        }
}

void game(void) {
    u32 srv = connect("srv:");
    u32 *c = command();
    c[0] = 0x00010002;
    c[1] = 0x20;
    send(srv);
    u32 gsp = service(srv, "gsp::Gpu", 8);
    c[0] = 0x00160042;
    c[1] = 0;
    c[2] = 0;
    c[3] = 0xFFFF8001;
    send(gsp);
    u32 hid = service(srv, "hid:USER", 8);
    c[0] = 0x000A0000;
    send(hid);
    map(c[3], SHARED);
    volatile u8 *shared = (volatile u8 *)SHARED;
    u32 ir = service(srv, "ir:rst", 6);
    c[0] = 0x00010000;
    send(ir);
    map(c[3], SHARED_NEW);
    c[0] = 0x00020080;
    c[1] = 10;
    c[2] = 0;
    send(ir);
    volatile u8 *more = (volatile u8 *)SHARED_NEW;
    u16 name[14] = {0};
    u32 cfg = service(srv, "cfg:u", 5);
    c[0] = 0x00010082;
    c[1] = sizeof(name);
    c[2] = 0x000A0000;
    c[3] = sizeof(name) << 4 | 0xC;
    c[4] = (u32)name;
    send(cfg);
    u32 named = name[0] == 'J' ? 1 << 3 : 0;
    u32 top = linear_memory(0x100000), bottom = top + 0x80000;
    int touched = -1;
    u32 pushed = ~0u;
    for (;;) {
        u32 pad = *(volatile u32 *)(shared + 0x10) & 7;
        u32 pen = *(volatile u32 *)(shared + 0xB8) & 7;
        int right = *(volatile s16 *)(shared + 0x28 + pad * 16 + 12) > 80;
        int down = *(volatile u32 *)(shared + 0xC8 + pen * 8 + 4) & 1;
        volatile u8 *entry = more + 0x18 + (*(volatile u32 *)(more + 0x10) & 7) * 16;
        u32 held = *(volatile u32 *)entry;
        u32 corners = (held >> 14 & 1) << 1 | (held >> 15 & 1) << 2 | (*(volatile s16 *)(entry + 14) > 80) << 3;
        u32 state = right | corners << 1;
        if (state != pushed) paint(top, 400, right ? 0 : 255, 0, right ? 255 : 0, corners);
        if (down != touched) paint(bottom, 320, 0, down ? 0 : 255, down ? 255 : 0, named);
        pushed = state;
        touched = down;
        show(gsp, 0x400400, top, 400);
        show(gsp, 0x400500, bottom, 320);
        wait_ms(8);
    }
}
