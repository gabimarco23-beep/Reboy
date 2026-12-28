// Jeu de test Wii U : télé rouge avec un carré blanc en haut à gauche, GamePad vert.
// Télé : un bloc blanc en bas par bouton enfoncé, un carré blanc pour le stick gauche, un noir pour le droit.
// GamePad : un carré blanc sous le doigt. ZL + ZR ouvre le clavier de la console ; la télé devient bleue si le
// texte validé est « Zoé 1 », violette pour un autre.
#include <coreinit/filesystem.h>
#include <coreinit/memdefaultheap.h>
#include <coreinit/screen.h>
#include <coreinit/thread.h>
#include <coreinit/time.h>
#include <nn/swkbd.h>
#include <vpad/input.h>
#include <whb/proc.h>

static const uint32_t BUTTONS[16] = {
    VPAD_BUTTON_A, VPAD_BUTTON_B, VPAD_BUTTON_X, VPAD_BUTTON_Y, VPAD_BUTTON_L, VPAD_BUTTON_R, VPAD_BUTTON_ZL, VPAD_BUTTON_ZR,
    VPAD_BUTTON_PLUS, VPAD_BUTTON_MINUS, VPAD_BUTTON_UP, VPAD_BUTTON_DOWN, VPAD_BUTTON_LEFT, VPAD_BUTTON_RIGHT,
    VPAD_BUTTON_STICK_L, VPAD_BUTTON_STICK_R,
};

static void square(OSScreenID screen, int x, int y, int size, uint32_t color) {
    for (int j = 0; j < size; j++)
        for (int i = 0; i < size; i++) OSScreenPutPixelEx(screen, x + i, y + j, color);
}

int main() {
    WHBProcInit();
    OSScreenInit();
    uint32_t tv = OSScreenGetBufferSizeEx(SCREEN_TV), pad = OSScreenGetBufferSizeEx(SCREEN_DRC);
    OSScreenSetBufferEx(SCREEN_TV, MEMAllocFromDefaultHeapEx(tv, 0x100));
    OSScreenSetBufferEx(SCREEN_DRC, MEMAllocFromDefaultHeapEx(pad, 0x100));
    OSScreenEnableEx(SCREEN_TV, TRUE);
    OSScreenEnableEx(SCREEN_DRC, TRUE);
    uint32_t color = 0xE0000000;
    bool ready = false, writing = false;
    VPADStatus v = {};
    while (WHBProcIsRunning()) {
        VPADReadError error;
        VPADRead(VPAD_CHAN_0, &v, 1, &error);
        const uint32_t both = VPAD_BUTTON_ZL | VPAD_BUTTON_ZR;
        if (!writing && (v.hold & both) == both) {
            if (!ready) {
                FSInit();
                FSClient *fs = (FSClient *)MEMAllocFromDefaultHeapEx(sizeof(FSClient), 0x20);
                FSAddClient(fs, FS_ERROR_FLAG_NONE);
                nn::swkbd::CreateArg create;
                create.workMemory = MEMAllocFromDefaultHeapEx(0x400000, 0x20);
                create.fsClient = fs;
                nn::swkbd::Create(create);
                ready = true;
            }
            nn::swkbd::AppearArg args;
            writing = nn::swkbd::AppearInputForm(args);
        }
        if (writing && nn::swkbd::IsDecideOkButton(nullptr)) {
            const char16_t *text = nn::swkbd::GetInputFormString(), *wanted = u"Zo\u00e9 1";
            while (*text && *text == *wanted) text++, wanted++;
            color = *text == *wanted ? 0x0000E000 : 0xA000A000;
            nn::swkbd::DisappearInputForm();
            writing = false;
        }
        OSScreenClearBufferEx(SCREEN_TV, color);
        OSScreenClearBufferEx(SCREEN_DRC, 0x00E00000);
        square(SCREEN_TV, 40, 40, 60, 0xFFFFFF00);
        for (int i = 0; i < 16; i++)
            if (v.hold & BUTTONS[i]) square(SCREEN_TV, 40 + 72 * i, 620, 60, 0xFFFFFF00);
        if (v.leftStick.x || v.leftStick.y) square(SCREEN_TV, 370 + (int)(200 * v.leftStick.x), 330 - (int)(200 * v.leftStick.y), 60, 0xFFFFFF00);
        if (v.rightStick.x || v.rightStick.y) square(SCREEN_TV, 850 + (int)(200 * v.rightStick.x), 330 - (int)(200 * v.rightStick.y), 60, 0);
        VPADTouchData touch;
        VPADGetTPCalibratedPoint(VPAD_CHAN_0, &touch, &v.tpNormal);
        if (touch.touched) square(SCREEN_DRC, touch.x * 854 / 1280 - 20, touch.y * 480 / 720 - 20, 40, 0xFFFFFF00);
        OSScreenFlipBuffersEx(SCREEN_TV);
        OSScreenFlipBuffersEx(SCREEN_DRC);
        OSSleepTicks(OSMillisecondsToTicks(16));
    }
    WHBProcShutdown();
    return 0;
}
