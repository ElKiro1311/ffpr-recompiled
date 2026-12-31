/*
 * walk.c - bytes of a module changed in memory when the game is opened, if the player chose it (walk.h).
 *
 * GameAssembly.dll of Final Fantasy Pixel Remaster (Steam, TimeDateStamp 0x67A0AAFA, SizeOfImage 0x2491000).
 * test_walk.c builds an invented module and table and calls w64_walk_apply_table.
 */
#include "w64.h"
#include "walk.h"

/*
 * Option 80, "same speed, no jerks". The field is drawn into an image of 320x180 (1080 / PPU 6, height
 * fixed, width by the aspect) that is enlarged x6 to the screen, so it can only move in steps of 6 screen
 * pixels: the game's speed is 8 per frame and comes out as 6, 6, 12. In 80 that image is 960x540 (a step of
 * a third of a unit is 2 screen pixels) and the frame time is rounded to 1/120 s, so every frame moves
 * exactly 8 pixels walking and 16 running at 60 frames per second (4 and 8 at 120), however the clock
 * jitters below 4 ms. The speed is exact only at frame rates that divide 120 (the game asks for 60:
 * SceneBoot.Start, targetFrameRate): at 90 or 144 frames per second a step would be rounded to the wrong
 * size. tools/test_walk_steps.c runs the patched instructions and checks all this; none of it has been
 * seen inside the game yet.
 *
 * None of the new sites has a jump from outside into its middle, a relocation or an exception handler, and
 * none moves where the unwind data says a register was saved. None removes a class-init guard that has not
 * already run in the same function.
 *
 * Sites, in RVA order:
 *  - 0x290ABB, 0x290B32, 0x290BF7, 0x290E75 (FieldController.UpdateVisualInstancePosition): four 5-byte
 *    calls to 0xDCD60 that round the position of the visual instances (shadows and drawings that follow
 *    the player) to whole units. Replaced with a 5-byte NOP in 80 only, so they do not jump half a point
 *    against the player; the FloorToInt that follows is part of this method and stays.
 *  - 0xE89FC3 (FieldEntity.UpdateEntity): movss [rbx+0x74], xmm0 cuts the move timer at half the cell
 *    (0xE89FB9 computes moveTime * 0.5). Replaced with a 5-byte NOP so the clock is not cut; the only
 *    readers of the cut value are the two callers of get_SerialOffsetValue (0xE8A470, timer/moveTime):
 *    LateUpdateController of companions 0x9591F0 (proceeds if >= 0.5, still true without the cut) and
 *    0x95D9C0 (uses the ratio, not the exact 0.5); doors, combats and events run on arrival (0xE8A007 path,
 *    callbacks 0x390/0x398), not on the half. NOP in 60 and 120; in 80 the instruction stays, because the
 *    code before it is replaced (0xE89FA6) and it is now the only store of the move timer (the cut is gone).
 *  - 0x6065FF (FrontRenderTarget.CalcMainGameOffset, 80 only): the screen x of the player, which comes back
 *    in pixels of the field image, is divided by 3. The room comes from reading the Nullable<float> aspect
 *    in place (movss from [rsp+0xe0]) where the game called get_Value after testing the same has-value byte.
 *    The class-init guard of this function (0x606520) is left alone. It only matters on screens narrower
 *    than 16:9 (crop) and for the offset of the save picture.
 *  - 0x607006 (FrontRenderTarget.ConvertScreenPosToMainGamePos, 80 only): a touch is converted to x3 when
 *    the render type is 1 (field); all seven callers pass 1 and give the result only to
 *    ScreenToWorldPoint of CameraFieldMain, whose image is now three times as large. It goes over a second
 *    class-init guard of FrontRenderTarget: 0x606E59..0x606E83 of this same function runs the same guard on
 *    the same TypeInfo on every path to here.
 *  - 0x6072E3, 0x6074C6 (FrontRenderTarget.CreateSaveScreenShot, 80 only): the picture of the saved game
 *    stays 320x180. Before, PPU 6 (the field) read the field image itself; now it goes through the game's
 *    own downscale with divisor 18 / 6 = 3 (6 / PPU as before for the others), and the temporary image is
 *    destroyed for every PPU (0x6074C6 was the skip for 6).
 *  - 0x60BDC2 (RenderTargetProperty.CreateRenderTextureCommon, 80 only): width and height x3 when the
 *    height is 180, which only the field has (PPU 6; the others are 1080, 540, 360 and 216). The zeroing of
 *    the descriptor before its constructor is dropped: the constructor (0xFC2450) writes all 0x34 bytes.
 *  - 0x932A33 (PostProcessLite.BlurDistance, 80 only): the blur distance x3, as the shader counts it in
 *    pixels of the image. The room was a Mathf.Min/Max whose result nobody used. rbx and rbp are still
 *    saved at the addresses the unwind data names. A menu over an image that is not tripled (flight) would
 *    be blurred more.
 *  - 0xE89FA6 (FieldEntity.UpdateEntity, 80 only): timer += round(deltaTime * 120) / 120, over the
 *    half-cell cut. cvtss2si rounds to nearest, also in the port's translator (jit/src/lower.rs).
 *  - 0xE8A0AF and 0xE8A0CD (FieldEntity.UpdateEntity): two 5-byte calls to 0xDCD60 (float in, float out;
 *    Mathf.Round, ties to even), for X and Y of the drawn position right before it goes to the transform.
 *    Replaced with a 5-byte NOP, leaving xmm0 as the interpolated float, in 80 only.
 *  - 0xE91C5B, 0xE91C71 (FieldPlayer.ChangeEntityMoveMagnificationByCurrentMoveState) and 0xE91F22,
 *    0xE91F3A (FieldPlayer.GetOff): the immediate float moved into entityMoveMagnification [reg+0xa4].
 *    Now 1.2f (Walk/LowFlying/Gimmick) and 2.4f (Dush/Ship); the game divides 0.24f by this field to get
 *    moveTime (0xE88A01 loads [field+0xa4] and calls 0x2F3930, which at 0x2F3A59 returns 0.24f / magnification
 *    and stores it at [field+0x70] at 0xE88A18). No code compares [field+0xa4] with 1.2f or 2.4f.
 *    Base speeds: 60 -> 0.9f / 1.8f (60/120 px/s), 80 -> 1.2f / 2.4f (80/160), 120 -> 1.8f / 3.6f (120/240).
 *    Each value is raised a little so the cell ends before its last frame: 0.24 / magnification is then
 *    just under the whole number of frames (12, 6, 16, 8, 8, 4 at 60 Hz) and does not take an extra frame
 *    with a sliver of a step (57 cells in 100 at 1.2). 60 and 120 see the real clock: margins 4.4 / 2.2 ms
 *    and 2.2 / 2.05 ms (walk/run), values 0.915099f/1.830198f and 1.830198f/3.714212f, kept small (mostly on
 *    the 4-frame run of 120) so that rounding the drawn position does not shift and make a step longer. 80
 *    sees a clock in steps of 1/120 s, so its margin only has to cover the float sum: 1.201f/2.402f
 *    (0.17 / 0.08 ms), which also keeps every frame at the same length of step.
 */
static const w64_walk_site_t g_sites[] = {
    {
        0x290ABBu, 5,
        { 0xE8, 0xA0, 0xC2, 0xE4, 0xFF }, /* now: call 0xDCD60 */
        { 0xE8, 0xA0, 0xC2, 0xE4, 0xFF }, /* 60: unchanged */
        { 0x0F, 0x1F, 0x44, 0x00, 0x00 }, /* 80: nop */
        { 0xE8, 0xA0, 0xC2, 0xE4, 0xFF }, /* 120: unchanged */
    },
    {
        0x290B32u, 5,
        { 0xE8, 0x29, 0xC2, 0xE4, 0xFF }, /* now: call 0xDCD60 */
        { 0xE8, 0x29, 0xC2, 0xE4, 0xFF }, /* 60: unchanged */
        { 0x0F, 0x1F, 0x44, 0x00, 0x00 }, /* 80: nop */
        { 0xE8, 0x29, 0xC2, 0xE4, 0xFF }, /* 120: unchanged */
    },
    {
        0x290BF7u, 5,
        { 0xE8, 0x64, 0xC1, 0xE4, 0xFF }, /* now: call 0xDCD60 */
        { 0xE8, 0x64, 0xC1, 0xE4, 0xFF }, /* 60: unchanged */
        { 0x0F, 0x1F, 0x44, 0x00, 0x00 }, /* 80: nop */
        { 0xE8, 0x64, 0xC1, 0xE4, 0xFF }, /* 120: unchanged */
    },
    {
        0x290E75u, 5,
        { 0xE8, 0xE6, 0xBE, 0xE4, 0xFF }, /* now: call 0xDCD60 */
        { 0xE8, 0xE6, 0xBE, 0xE4, 0xFF }, /* 60: unchanged */
        { 0x0F, 0x1F, 0x44, 0x00, 0x00 }, /* 80: nop */
        { 0xE8, 0xE6, 0xBE, 0xE4, 0xFF }, /* 120: unchanged */
    },
    {
        0x6065FFu, 47, /* narrow screens: screen x of the player / 3 */
        { 0x80, 0xBC, 0x24, 0xE4, 0x00, 0x00, 0x00, 0x00, 0xF3, 0x44, 0x0F, 0x10,
          0x08, 0x74, 0x16, 0x48, 0x8B, 0x15, 0x23, 0x3B, 0xC0, 0x01, 0x48, 0x8D,
          0x8C, 0x24, 0xE0, 0x00, 0x00, 0x00, 0xE8, 0x1E, 0x11, 0x83, 0x00, 0xEB,
          0x0A, 0x33, 0xD2, 0x48, 0x8B, 0xCB, 0xE8, 0xA2, 0xEC, 0xA7, 0x00 }, /* now */
        { 0x80, 0xBC, 0x24, 0xE4, 0x00, 0x00, 0x00, 0x00, 0xF3, 0x44, 0x0F, 0x10,
          0x08, 0x74, 0x16, 0x48, 0x8B, 0x15, 0x23, 0x3B, 0xC0, 0x01, 0x48, 0x8D,
          0x8C, 0x24, 0xE0, 0x00, 0x00, 0x00, 0xE8, 0x1E, 0x11, 0x83, 0x00, 0xEB,
          0x0A, 0x33, 0xD2, 0x48, 0x8B, 0xCB, 0xE8, 0xA2, 0xEC, 0xA7, 0x00 }, /* 60: unchanged */
        { 0xF3, 0x44, 0x0F, 0x10, 0x08, 0xF3, 0x44, 0x0F, 0x5E, 0x0D, 0x3B, 0x1D,
          0x4C, 0x01, 0x80, 0xBC, 0x24, 0xE4, 0x00, 0x00, 0x00, 0x00, 0x74, 0x0B,
          0xF3, 0x0F, 0x10, 0x84, 0x24, 0xE0, 0x00, 0x00, 0x00, 0xEB, 0x0C, 0x33,
          0xD2, 0x48, 0x8B, 0xCB, 0xE8, 0xA4, 0xEC, 0xA7, 0x00, 0x66, 0x90 }, /* 80 */
        { 0x80, 0xBC, 0x24, 0xE4, 0x00, 0x00, 0x00, 0x00, 0xF3, 0x44, 0x0F, 0x10,
          0x08, 0x74, 0x16, 0x48, 0x8B, 0x15, 0x23, 0x3B, 0xC0, 0x01, 0x48, 0x8D,
          0x8C, 0x24, 0xE0, 0x00, 0x00, 0x00, 0xE8, 0x1E, 0x11, 0x83, 0x00, 0xEB,
          0x0A, 0x33, 0xD2, 0x48, 0x8B, 0xCB, 0xE8, 0xA2, 0xEC, 0xA7, 0x00 }, /* 120: unchanged */
    },
    {
        0x607006u, 34, /* touches on the field x3 */
        { 0x48, 0x8B, 0x0D, 0xA3, 0x77, 0xC5, 0x01, 0x44, 0x0F, 0x28, 0xC8, 0xF6,
          0x81, 0x2F, 0x01, 0x00, 0x00, 0x02, 0x74, 0x0E, 0x83, 0xB9, 0xE0, 0x00,
          0x00, 0x00, 0x00, 0x75, 0x05, 0xE8, 0x88, 0xE4, 0xBB, 0xFF }, /* now */
        { 0x48, 0x8B, 0x0D, 0xA3, 0x77, 0xC5, 0x01, 0x44, 0x0F, 0x28, 0xC8, 0xF6,
          0x81, 0x2F, 0x01, 0x00, 0x00, 0x02, 0x74, 0x0E, 0x83, 0xB9, 0xE0, 0x00,
          0x00, 0x00, 0x00, 0x75, 0x05, 0xE8, 0x88, 0xE4, 0xBB, 0xFF }, /* 60: unchanged */
        { 0x44, 0x0F, 0x28, 0xC8, 0x83, 0xFE, 0x01, 0x75, 0x12, 0xF3, 0x44, 0x0F,
          0x59, 0x05, 0x30, 0x13, 0x4C, 0x01, 0xF3, 0x44, 0x0F, 0x59, 0x0D, 0x27,
          0x13, 0x4C, 0x01, 0x0F, 0x1F, 0x80, 0x00, 0x00, 0x00, 0x00 }, /* 80 */
        { 0x48, 0x8B, 0x0D, 0xA3, 0x77, 0xC5, 0x01, 0x44, 0x0F, 0x28, 0xC8, 0xF6,
          0x81, 0x2F, 0x01, 0x00, 0x00, 0x02, 0x74, 0x0E, 0x83, 0xB9, 0xE0, 0x00,
          0x00, 0x00, 0x00, 0x75, 0x05, 0xE8, 0x88, 0xE4, 0xBB, 0xFF }, /* 120: unchanged */
    },
    {
        0x6072E3u, 57, /* save picture: divide by 18 / ppu on the field */
        { 0x83, 0xF8, 0x06, 0x0F, 0x84, 0xC1, 0x00, 0x00, 0x00, 0x43, 0x0F, 0x10,
          0x4C, 0xC8, 0x20, 0xB8, 0x06, 0x00, 0x00, 0x00, 0x99, 0xF2, 0x0F, 0x11,
          0x44, 0x24, 0x50, 0x43, 0x0F, 0x10, 0x44, 0xC8, 0x20, 0x66, 0x0F, 0x73,
          0xD9, 0x08, 0x66, 0x0F, 0x7E, 0xC9, 0xF2, 0x43, 0x0F, 0x10, 0x4C, 0xC8,
          0x30, 0xF2, 0x0F, 0x11, 0x4C, 0x24, 0x50, 0xF7, 0xF9 }, /* now */
        { 0x83, 0xF8, 0x06, 0x0F, 0x84, 0xC1, 0x00, 0x00, 0x00, 0x43, 0x0F, 0x10,
          0x4C, 0xC8, 0x20, 0xB8, 0x06, 0x00, 0x00, 0x00, 0x99, 0xF2, 0x0F, 0x11,
          0x44, 0x24, 0x50, 0x43, 0x0F, 0x10, 0x44, 0xC8, 0x20, 0x66, 0x0F, 0x73,
          0xD9, 0x08, 0x66, 0x0F, 0x7E, 0xC9, 0xF2, 0x43, 0x0F, 0x10, 0x4C, 0xC8,
          0x30, 0xF2, 0x0F, 0x11, 0x4C, 0x24, 0x50, 0xF7, 0xF9 }, /* 60: unchanged */
        { 0x89, 0xC1, 0xB8, 0x06, 0x00, 0x00, 0x00, 0x83, 0xF9, 0x06, 0x75, 0x05,
          0xB8, 0x12, 0x00, 0x00, 0x00, 0x99, 0xF7, 0xF9, 0x43, 0x0F, 0x10, 0x44,
          0xC8, 0x20, 0x66, 0x0F, 0x1F, 0x84, 0x00, 0x00, 0x00, 0x00, 0x00, 0x66,
          0x0F, 0x1F, 0x84, 0x00, 0x00, 0x00, 0x00, 0x00, 0x66, 0x0F, 0x1F, 0x84,
          0x00, 0x00, 0x00, 0x00, 0x00, 0x0F, 0x1F, 0x40, 0x00 }, /* 80 */
        { 0x83, 0xF8, 0x06, 0x0F, 0x84, 0xC1, 0x00, 0x00, 0x00, 0x43, 0x0F, 0x10,
          0x4C, 0xC8, 0x20, 0xB8, 0x06, 0x00, 0x00, 0x00, 0x99, 0xF2, 0x0F, 0x11,
          0x44, 0x24, 0x50, 0x43, 0x0F, 0x10, 0x44, 0xC8, 0x20, 0x66, 0x0F, 0x73,
          0xD9, 0x08, 0x66, 0x0F, 0x7E, 0xC9, 0xF2, 0x43, 0x0F, 0x10, 0x4C, 0xC8,
          0x30, 0xF2, 0x0F, 0x11, 0x4C, 0x24, 0x50, 0xF7, 0xF9 }, /* 120: unchanged */
    },
    {
        0x6074C6u, 2, /* save picture: always destroy the temporary */
        { 0x74, 0x28 }, /* now */
        { 0x74, 0x28 }, /* 60: unchanged */
        { 0x66, 0x90 }, /* 80 */
        { 0x74, 0x28 }, /* 120: unchanged */
    },
    {
        0x60BDC2u, 55, /* field image x3 */
        { 0x33, 0xC0, 0x48, 0x8D, 0x4C, 0x24, 0x30, 0x0F, 0x57, 0xD2, 0x48, 0x89,
          0x44, 0x24, 0x28, 0xF3, 0x44, 0x0F, 0x2C, 0xC6, 0x89, 0x44, 0x24, 0x60,
          0x44, 0x8D, 0x48, 0x08, 0xC7, 0x44, 0x24, 0x20, 0x18, 0x00, 0x00, 0x00,
          0xF3, 0x0F, 0x2C, 0xD7, 0x0F, 0x11, 0x54, 0x24, 0x30, 0x0F, 0x11, 0x54,
          0x24, 0x40, 0x0F, 0x11, 0x54, 0x24, 0x50 }, /* now */
        { 0x33, 0xC0, 0x48, 0x8D, 0x4C, 0x24, 0x30, 0x0F, 0x57, 0xD2, 0x48, 0x89,
          0x44, 0x24, 0x28, 0xF3, 0x44, 0x0F, 0x2C, 0xC6, 0x89, 0x44, 0x24, 0x60,
          0x44, 0x8D, 0x48, 0x08, 0xC7, 0x44, 0x24, 0x20, 0x18, 0x00, 0x00, 0x00,
          0xF3, 0x0F, 0x2C, 0xD7, 0x0F, 0x11, 0x54, 0x24, 0x30, 0x0F, 0x11, 0x54,
          0x24, 0x40, 0x0F, 0x11, 0x54, 0x24, 0x50 }, /* 60: unchanged */
        { 0xF3, 0x44, 0x0F, 0x2C, 0xC6, 0xF3, 0x0F, 0x2C, 0xD7, 0x41, 0x81, 0xF8,
          0xB4, 0x00, 0x00, 0x00, 0x75, 0x07, 0x47, 0x8D, 0x04, 0x40, 0x8D, 0x14,
          0x52, 0x48, 0x8D, 0x4C, 0x24, 0x30, 0x48, 0xC7, 0x44, 0x24, 0x28, 0x00,
          0x00, 0x00, 0x00, 0x48, 0xC7, 0x44, 0x24, 0x20, 0x18, 0x00, 0x00, 0x00,
          0x41, 0xB9, 0x08, 0x00, 0x00, 0x00, 0x90 }, /* 80 */
        { 0x33, 0xC0, 0x48, 0x8D, 0x4C, 0x24, 0x30, 0x0F, 0x57, 0xD2, 0x48, 0x89,
          0x44, 0x24, 0x28, 0xF3, 0x44, 0x0F, 0x2C, 0xC6, 0x89, 0x44, 0x24, 0x60,
          0x44, 0x8D, 0x48, 0x08, 0xC7, 0x44, 0x24, 0x20, 0x18, 0x00, 0x00, 0x00,
          0xF3, 0x0F, 0x2C, 0xD7, 0x0F, 0x11, 0x54, 0x24, 0x30, 0x0F, 0x11, 0x54,
          0x24, 0x40, 0x0F, 0x11, 0x54, 0x24, 0x50 }, /* 120: unchanged */
    },
    {
        0x932A33u, 46, /* menu blur distance x3 */
        { 0xF3, 0x0F, 0x10, 0x05, 0x99, 0xB5, 0xEE, 0x00, 0x45, 0x33, 0xC0, 0x48,
          0x89, 0x5C, 0x24, 0x50, 0x0F, 0x28, 0xCE, 0x48, 0x89, 0x6C, 0x24, 0x58,
          0xE8, 0x10, 0x2F, 0x67, 0x00, 0x0F, 0x28, 0xC8, 0x45, 0x33, 0xC0, 0x0F,
          0x57, 0xC0, 0x0F, 0x57, 0xFF, 0xE8, 0xCF, 0x2E, 0x67, 0x00 }, /* now */
        { 0xF3, 0x0F, 0x10, 0x05, 0x99, 0xB5, 0xEE, 0x00, 0x45, 0x33, 0xC0, 0x48,
          0x89, 0x5C, 0x24, 0x50, 0x0F, 0x28, 0xCE, 0x48, 0x89, 0x6C, 0x24, 0x58,
          0xE8, 0x10, 0x2F, 0x67, 0x00, 0x0F, 0x28, 0xC8, 0x45, 0x33, 0xC0, 0x0F,
          0x57, 0xC0, 0x0F, 0x57, 0xFF, 0xE8, 0xCF, 0x2E, 0x67, 0x00 }, /* 60: unchanged */
        { 0x0F, 0x28, 0xC6, 0xF3, 0x0F, 0x58, 0xF0, 0xF3, 0x0F, 0x58, 0xF0, 0x48,
          0x89, 0x5C, 0x24, 0x50, 0x0F, 0x57, 0xFF, 0x48, 0x89, 0x6C, 0x24, 0x58,
          0x66, 0x0F, 0x1F, 0x84, 0x00, 0x00, 0x00, 0x00, 0x00, 0x66, 0x0F, 0x1F,
          0x84, 0x00, 0x00, 0x00, 0x00, 0x00, 0x0F, 0x1F, 0x40, 0x00 }, /* 80 */
        { 0xF3, 0x0F, 0x10, 0x05, 0x99, 0xB5, 0xEE, 0x00, 0x45, 0x33, 0xC0, 0x48,
          0x89, 0x5C, 0x24, 0x50, 0x0F, 0x28, 0xCE, 0x48, 0x89, 0x6C, 0x24, 0x58,
          0xE8, 0x10, 0x2F, 0x67, 0x00, 0x0F, 0x28, 0xC8, 0x45, 0x33, 0xC0, 0x0F,
          0x57, 0xC0, 0x0F, 0x57, 0xFF, 0xE8, 0xCF, 0x2E, 0x67, 0x00 }, /* 120: unchanged */
    },
    {
        0xE89FA6u, 29, /* frame time rounded to 1/120 s */
        { 0x0F, 0x2F, 0xFE, 0xF3, 0x0F, 0x58, 0xC6, 0xF3, 0x0F, 0x11, 0x43, 0x74,
          0x76, 0x14, 0x0F, 0x2F, 0xC7, 0x72, 0x0F, 0xF3, 0x0F, 0x10, 0x43, 0x70,
          0xF3, 0x41, 0x0F, 0x59, 0xC0 }, /* now */
        { 0x0F, 0x2F, 0xFE, 0xF3, 0x0F, 0x58, 0xC6, 0xF3, 0x0F, 0x11, 0x43, 0x74,
          0x76, 0x14, 0x0F, 0x2F, 0xC7, 0x72, 0x0F, 0xF3, 0x0F, 0x10, 0x43, 0x70,
          0xF3, 0x41, 0x0F, 0x59, 0xC0 }, /* 60: unchanged */
        { 0xB8, 0x00, 0x00, 0xF0, 0x42, 0x66, 0x0F, 0x6E, 0xC8, 0xF3, 0x0F, 0x59,
          0xC1, 0xF3, 0x0F, 0x2D, 0xC0, 0xF3, 0x0F, 0x2A, 0xC0, 0xF3, 0x0F, 0x5E,
          0xC1, 0xF3, 0x0F, 0x58, 0xC6 }, /* 80 */
        { 0x0F, 0x2F, 0xFE, 0xF3, 0x0F, 0x58, 0xC6, 0xF3, 0x0F, 0x11, 0x43, 0x74,
          0x76, 0x14, 0x0F, 0x2F, 0xC7, 0x72, 0x0F, 0xF3, 0x0F, 0x10, 0x43, 0x70,
          0xF3, 0x41, 0x0F, 0x59, 0xC0 }, /* 120: unchanged */
    },
    {
        0xE89FC3u, 5,
        { 0xF3, 0x0F, 0x11, 0x43, 0x74 }, /* now: movss [rbx+0x74], xmm0 */
        { 0x0F, 0x1F, 0x44, 0x00, 0x00 }, /* 60: nop */
        { 0xF3, 0x0F, 0x11, 0x43, 0x74 }, /* 80: unchanged, now stores timer + rounded step */
        { 0x0F, 0x1F, 0x44, 0x00, 0x00 }, /* 120: nop */
    },
    {
        0xE8A0AFu, 5,
        { 0xE8, 0xAC, 0x2C, 0x25, 0xFF }, /* now: call 0xDCD60 */
        { 0xE8, 0xAC, 0x2C, 0x25, 0xFF }, /* 60: unchanged */
        { 0x0F, 0x1F, 0x44, 0x00, 0x00 }, /* 80: nop (X is not rounded) */
        { 0xE8, 0xAC, 0x2C, 0x25, 0xFF }, /* 120: unchanged */
    },
    {
        0xE8A0CDu, 5,
        { 0xE8, 0x8E, 0x2C, 0x25, 0xFF }, /* now: call 0xDCD60 */
        { 0xE8, 0x8E, 0x2C, 0x25, 0xFF }, /* 60: unchanged */
        { 0x0F, 0x1F, 0x44, 0x00, 0x00 }, /* 80: nop (Y is not rounded) */
        { 0xE8, 0x8E, 0x2C, 0x25, 0xFF }, /* 120: unchanged */
    },
    {
        0xE91C5Bu, 10,
        { 0xC7, 0x81, 0xA4, 0x00, 0x00, 0x00, 0x9A, 0x99, 0x19, 0x40 }, /* now: [rcx+0xa4] = 2.4f */
        { 0xC7, 0x81, 0xA4, 0x00, 0x00, 0x00, 0xEE, 0x43, 0xEA, 0x3F }, /* 60: 1.830198f, 2.2 ms early */
        { 0xC7, 0x81, 0xA4, 0x00, 0x00, 0x00, 0x5E, 0xBA, 0x19, 0x40 }, /* 80: 2.402f, 0.08 ms early */
        { 0xC7, 0x81, 0xA4, 0x00, 0x00, 0x00, 0xA6, 0xB5, 0x6D, 0x40 }, /* 120: 3.714212f, 2.05 ms early */
    },
    {
        0xE91C71u, 10,
        { 0xC7, 0x81, 0xA4, 0x00, 0x00, 0x00, 0x9A, 0x99, 0x99, 0x3F }, /* now: [rcx+0xa4] = 1.2f */
        { 0xC7, 0x81, 0xA4, 0x00, 0x00, 0x00, 0xEE, 0x43, 0x6A, 0x3F }, /* 60: 0.915099f, 4.4 ms early */
        { 0xC7, 0x81, 0xA4, 0x00, 0x00, 0x00, 0x5E, 0xBA, 0x99, 0x3F }, /* 80: 1.201f, 0.17 ms early */
        { 0xC7, 0x81, 0xA4, 0x00, 0x00, 0x00, 0xEE, 0x43, 0xEA, 0x3F }, /* 120: 1.830198f, 2.2 ms early */
    },
    {
        0xE91F22u, 10,
        { 0xC7, 0x87, 0xA4, 0x00, 0x00, 0x00, 0x9A, 0x99, 0x19, 0x40 }, /* now: [rdi+0xa4] = 2.4f */
        { 0xC7, 0x87, 0xA4, 0x00, 0x00, 0x00, 0xEE, 0x43, 0xEA, 0x3F }, /* 60: 1.830198f, 2.2 ms early */
        { 0xC7, 0x87, 0xA4, 0x00, 0x00, 0x00, 0x5E, 0xBA, 0x19, 0x40 }, /* 80: 2.402f, 0.08 ms early */
        { 0xC7, 0x87, 0xA4, 0x00, 0x00, 0x00, 0xA6, 0xB5, 0x6D, 0x40 }, /* 120: 3.714212f, 2.05 ms early */
    },
    {
        0xE91F3Au, 10,
        { 0xC7, 0x87, 0xA4, 0x00, 0x00, 0x00, 0x9A, 0x99, 0x99, 0x3F }, /* now: [rdi+0xa4] = 1.2f */
        { 0xC7, 0x87, 0xA4, 0x00, 0x00, 0x00, 0xEE, 0x43, 0x6A, 0x3F }, /* 60: 0.915099f, 4.4 ms early */
        { 0xC7, 0x87, 0xA4, 0x00, 0x00, 0x00, 0x5E, 0xBA, 0x99, 0x3F }, /* 80: 1.201f, 0.17 ms early */
        { 0xC7, 0x87, 0xA4, 0x00, 0x00, 0x00, 0xEE, 0x43, 0xEA, 0x3F }, /* 120: 1.830198f, 2.2 ms early */
    },
};

static const w64_walk_module_t g_walk_mods[] = {
    { "GameAssembly.dll", 0x67A0AAFAu, 0x2491000u, g_sites, 18 },
};

/* The game's own table, by module: name, PE TimeDateStamp, PE SizeOfImage and the sites to change. */
static const w64_walk_table_t g_walk_table = { g_walk_mods, 1 };

int w64_walk_option(void)
{
    const char *v = getenv("W64_WALK");
    if (!v || !*v) {
        const char *w = getenv("W64_WALK_WORLD");
        if (w && *w && strcmp(w, "0") != 0)
            w64_log("[walk] W64_WALK_WORLD=%s: W64_WALK is off; nothing changed", w);
        return 0;
    }
    if (!strcmp(v, "60")) return 60;
    if (!strcmp(v, "80")) return 80;
    if (!strcmp(v, "120")) return 120;
    w64_log("[walk] W64_WALK=%s: not 60, 80 or 120; nothing changed", v);
    return 0;
}

static int valid_option(int option) { return option == 60 || option == 80 || option == 120; }

/* State of one startup, so that w64_walk_apply logs one line at most even though it is called per module. */
static struct {
    int started;
    int logged;
    int option;
    uint32_t time_date_stamp;
    uint32_t size_of_image;
} g_once;

static int table_matches(const w64_walk_table_t *tab, uint32_t time_date_stamp, uint32_t size_of_image)
{
    if (!tab || !tab->mods) return 0;
    for (int i = 0; i < tab->n_mods; i++)
        if (tab->mods[i].time_date_stamp == time_date_stamp && tab->mods[i].size_of_image == size_of_image) return 1;
    return 0;
}

/*
 * Final Fantasy II to VI. The six games share one engine, so the same pieces go into each and only the places differ.
 *
 * The timer of a tile gets the frame time in whole 1/120 s (as in I), and a thousandth more, so that the last frame of a tile
 * never falls short: this is in FieldEntity.UpdateEntity, so whatever moves by tiles moves alike: the party, those who follow
 * it, the people, boats, floors. The stop at half a tile (II and IV have it; III, V and VI do not) stays as it is: with whole
 * frames it costs nothing, and the code that waits for it still finds it.
 * The drawn position is not rounded to whole points, and the image of the field is three times as fine.
 * V and VI make that image again when a scene changes how much of the map is seen: x3 at any scale for the field (type 1), or a touch,
 * a narrow screen and the picture of a saved game would not fit; the other images made there stay as they are (SCALE).
 * The world map pre-render (type 4, kBirdViewPreRender) is not tripled by default except in FF VI with option 80
 * ("same speed", variant 1, verified on the console at 12 px/frame fixed). 4240051a7 tripled it without adjusting
 * the display side, and on the console the world then advanced 28 px/frame instead of 12.6. In SetCameraRTScale
 * (VI 0x51EA70, V 0x473BC0) the camera's orthographicSize is set from the computed height before this site, and the
 * patch tripled only the RenderTexture size, so its pixels per world unit tripled while the view did not; the bird
 * view derives its display scale from the actual texture size, so the ground advanced about 2.2 times per frame.
 * W64_WALK_WORLD=1..4 compensates the display side in V and VI; FF VI with option 80 now defaults to variant 1,
 * while FF V and options 60 (75 %) and 120 (150 %) stay without variant until verified on the console.
 * W64_WALK_WORLD=0 disables the default; test_walk_later.c guards the advance per frame and the default policy.
 * 60 and 120 change how fast the party goes on foot, runs and sails. Where V and VI go half as fast again, it is a third here,
 * or a tile would not come out in whole frames.
 */
typedef struct {
    uint32_t rva; uint8_t len;
    uint32_t now;                                             /* FNV-1a of the bytes that have to be there */
    uint8_t other;                                            /* only for 60 and 120: put holds the bytes for one, then for the other */
    const uint8_t *put;
    struct { uint8_t at; uint32_t to; } link[2];              /* 4 bytes at <at>: the way from behind them to the address <to> */
} w64_walk_change_t;
enum { ALL, OTHER };
#define NOP3 0x0F, 0x1F, 0x00
#define NOP6 0x66, 0x0F, 0x1F, 0x44, 0x00, 0x00
#define NOP9 0x66, 0x0F, 0x1F, 0x84, 0x00, 0x00, 0x00, 0x00, 0x00
#define TO 0, 0, 0, 0
static const uint8_t NOTHING[] = { 0x0F, 0x1F, 0x44, 0x00, 0x00 }, SKIP_NOT[] = { 0x66, 0x90 }, REL[] = { TO, TO };
static const float NUMBERS_OF[] = { 120, 1.001f / 120, 3 }, WALK_OF[] = { 0.9f, 1.8f }, RUN_OF[] = { 1.8f, 3.6f }, DASH_OF[] = { 1.8f, 4 / 3.0f, 3.6f, 4 / 3.0f };
#define NUMBERS (const uint8_t *)NUMBERS_OF
#define WALK (const uint8_t *)WALK_OF
#define RUN (const uint8_t *)RUN_OF
#define NUMBERS_DASH (const uint8_t *)DASH_OF
#define ROUND 0xF3, 0x0F, 0x59, 0x05, TO, 0xF3, 0x0F, 0x2D, 0xC0                     /* mulss xmm0, [120]; cvtss2si eax, xmm0 */
#define STEP 0xF3, 0x0F, 0x2A, 0xC0, 0xF3, 0x0F, 0x59, 0x05, TO                      /* cvtsi2ss xmm0, eax; mulss xmm0, [1/120] */
static const uint8_t NARROW[] = { 0xF3, 0x44, 0x0F, 0x10, 0x08, 0xF3, 0x44, 0x0F, 0x5E, 0x0D, TO, 0x80, 0xBC, 0x24, 0xE4, 0, 0, 0, 0, 0x74, 0x0B,
    0xF3, 0x0F, 0x10, 0x84, 0x24, 0xE0, 0, 0, 0, 0xEB, 0x0C, 0x33, 0xD2, 0x48, 0x8B, 0xCB, 0xE8, TO, 0x66, 0x90 };
static const uint8_t TOUCH[] = { 0x44, 0x0F, 0x28, 0xC8, 0x83, 0xFE, 0x01, 0x75, 0x12, 0xF3, 0x44, 0x0F, 0x59, 0x05, TO, 0xF3, 0x44, 0x0F, 0x59, 0x0D, TO,
    0x0F, 0x1F, 0x80, 0, 0, 0, 0 };
/* The picture of a saved game as in I; in the room it leaves: the rounded frame time, added to the timer. */
static const uint8_t PICTURE[] = { 0x89, 0xC1, 0xB8, 6, 0, 0, 0, 0x83, 0xF9, 0x06, 0x75, 0x05, 0xB8, 18, 0, 0, 0, 0x99, 0xF7, 0xF9,
    0x43, 0x0F, 0x10, 0x44, 0xC8, 0x20, 0xEB, 29, ROUND, STEP, 0xF3, 0x0F, 0x58, 0xC6, 0xC3 };
static const uint8_t PICTURE_6[] = { 0x89, 0xC1, 0xB8, 6, 0, 0, 0, 0x83, 0xF9, 0x06, 0x75, 0x05, 0xB8, 18, 0, 0, 0, 0x99, 0xF7, 0xF9,
    0x43, 0x0F, 0x10, 0x04, 0x01, 0xEB, 14, STEP, 0xC3, 0x90 };
static const uint8_t IMAGE[] = { 0xF3, 0x44, 0x0F, 0x2C, 0xC6, 0xF3, 0x0F, 0x2C, 0xD7, 0x41, 0x81, 0xF8, 180, 0, 0, 0, 0x75, 0x07, 0x47, 0x8D, 0x04, 0x40,
    0x8D, 0x14, 0x52, 0x48, 0x8D, 0x4C, 0x24, 0x30, 0x48, 0xC7, 0x44, 0x24, 0x28, 0, 0, 0, 0, 0x48, 0xC7, 0x44, 0x24, 0x20, 0x18, 0, 0, 0,
    0x41, 0xB9, 0x08, 0, 0, 0, 0x90 };
/* V and VI: the depth and the format come from fields. Behind the size and a comparison, x3 if that was equal: */
#define FINER 0x75, 0x07, 0x47, 0x8D, 0x04, 0x40, 0x8D, 0x14, 0x52, 0x8B, 0x48, 0x04, 0x44, 0x8B, 0x08, 0x33, 0xC0, \
    0x48, 0x89, 0x44, 0x24, 0x28, 0x89, 0x4C, 0x24, 0x20, 0x48, 0x8D, 0x4C, 0x24, 0x30, 0x89, 0x44, 0x24, 0x60
static const uint8_t IMAGE_5[] = { 0xF3, 0x44, 0x0F, 0x2C, 0xC6, 0xF3, 0x0F, 0x2C, 0xD7, 0x41, 0x81, 0xF8, 180, 0, 0, 0, FINER, 0x66, 0x90 };
static const uint8_t SCALE_5[] = { 0x44, 0x8B, 0xC6, 0x41, 0x8B, 0xD7, 0x83, 0xFF, 0x01, FINER, NOP6 };   /* cmp edi, 1: the field only; type 4 (world map) stays original */
static const uint8_t SCALE_6[] = { 0x45, 0x8B, 0xC6, 0x8B, 0xD5, 0x83, 0xFB, 0x01, FINER, NOP6 };          /* cmp ebx, 1: the field only */
/* W64_WALK_WORLD (default: variant 1 in FF VI with option 80; off otherwise): triple type 4 (kBirdViewPreRender) too and divide the display-side readers by 3. */
static const uint8_t SCALE_5_WORLD[] = { 0x44, 0x8B, 0xC6, 0x41, 0x8B, 0xD7, 0x83, 0xFF, 0x01, 0x74, 0x05, 0x83, 0xFF, 0x04, FINER, 0x90 }; /* cmp edi, 1 or 4 */
static const uint8_t SCALE_6_WORLD[] = { 0x45, 0x8B, 0xC6, 0x8B, 0xD5, 0x83, 0xFB, 0x01, 0x74, 0x05, 0x83, 0xFB, 0x04, FINER, 0x90 };       /* cmp ebx, 1 or 4 */
/* FF6 0x34774C / FF5 0x3720FC: [rsi+0x18] = (baseH * scale) / (rt.height / 3); xmm2 = -scaledH; rcx = rsi; edx = 0 */
static const uint8_t WORLD_RATIO_37[] = {
    0x99, 0x6A, 0x03, 0x59, 0xF7, 0xF9, 0x66, 0x0F, 0x6E, 0xC0, 0x0F, 0x5B, 0xC0,
    0x0F, 0x28, 0xCE, 0xF3, 0x0F, 0x5E, 0xC8, 0xF3, 0x0F, 0x11, 0x4E, 0x18,
    0x0F, 0x57, 0xD2, 0xF3, 0x0F, 0x5C, 0xD6, 0x33, 0xD2, 0x48, 0x8B, 0xCE,
};
/* FF6 0x3483CB/0x34840B, FF5 0x372B1B/0x372B5B: je rel8 to null path at +0x12 (0x3483EF etc.) */
static const uint8_t WORLD_TEXDIM_JE[] = { 0x74, 0x22 };
/* FF6 0x3483DD/0x34841D, FF5 0x372B2D/0x372B6D: (float)(rt.dim / 3), null path returns 0.0f */
static const uint8_t WORLD_TEXDIM_26[] = {
    0x99, 0x6A, 0x03, 0x59, 0xF7, 0xF9, 0x66, 0x0F, 0x6E, 0xC0, 0x0F, 0x5B, 0xC0,
    0x48, 0x83, 0xC4, 0x28, 0xC3, 0x0F, 0x57, 0xC0, 0x48, 0x83, 0xC4, 0x28, 0xC3,
};
/* FF6 0x346A9E / 0x347553: replace redundant 2nd rt.get_height() with eax = esi = rt.height / 3 */
static const uint8_t WORLD_FB_DIV3_32[] = {
    0x99, 0x6A, 0x03, 0x59, 0xF7, 0xF9, 0x8B, 0xF0,
    0x0F, 0x1F, 0x84, 0x00, 0x00, 0x00, 0x00, 0x00,
    0x0F, 0x1F, 0x84, 0x00, 0x00, 0x00, 0x00, 0x00,
    0x0F, 0x1F, 0x84, 0x00, 0x00, 0x00, 0x00, 0x00,
};
#define BLURRED 0x0F, 0x28, 0xC6, 0xF3, 0x0F, 0x58, 0xF0, 0xF3, 0x0F, 0x58, 0xF0, 0x48, 0x89, 0x5C, 0x24, 0x50, 0x0F, 0x57, 0xFF, 0x48, 0x89, 0x6C, 0x24, 0x58
static const uint8_t BLUR[] = { BLURRED, NOP9, NOP9, 0x0F, 0x1F, 0x40, 0x00 };
static const uint8_t BLUR_6[] = { BLURRED, 0xEB, 20, ROUND, 0xE9, TO, NOP3 };
/* The frame time, then rounded (in II to V also added to the timer in xmm6), instead of the bare one. */
static const uint8_t FRAME[] = { 0xE8, TO, 0xE8, TO, 0x90 };
static const uint8_t FRAME_STOP[] = { 0xF3, 0x0F, 0x10, 0x73, 0x74, 0xF3, 0x41, 0x0F, 0x59, 0xF8, 0xE8, TO, 0xE8, TO, 0x0F, 0x2F, 0xFE, 0x90 };
static const uint8_t FRAME_6[] = { 0xE8, TO, 0xE8, TO, 0xF3, 0x0F, 0x58, 0x43, 0x74, 0xF3, 0x0F, 0x11, 0x43, 0x74, 0x90 };

static const w64_walk_change_t g_changes_2[] = {
    { 0x4AD69F, 47, 0x39D3545E, ALL, NARROW, { { 10, 0xC48CFC }, { 41, 0x10C8E50 } } },
    { 0x4AE0A6, 34, 0x9C90B2F4, ALL, TOUCH, { { 14, 0xC48CFC }, { 23, 0xC48CFC } } },
    { 0x4AE383, 57, 0x12F9BEEA, ALL, PICTURE, { { 32, 0xC48CF4 }, { 48, 0xC48CF8 } } },
    { 0x4AE566,  2, 0x0144E1D1, ALL, SKIP_NOT },
    { 0x4B1362, 55, 0x2C0073E6, ALL, IMAGE },
    { 0x86F643, 46, 0x9B0CE5D1, ALL, BLUR },
    { 0xC483C5, 24, 0x633503F7, ALL, FRAME_STOP, { { 11, 0x14E8010 }, { 16, 0x4AE39F } } },
    { 0xC484DF,  5, 0x785A605E, ALL, NOTHING },
    { 0xC484FD,  5, 0xE09D166C, ALL, NOTHING },
    { 0xC48CF4, 12, 0xE026C305, ALL, NUMBERS },
    { 0xC50246,  4, 0xF4B0B1AD, OTHER, RUN },
    { 0xC50270,  4, 0xF6EDE7C0, OTHER, WALK },
};
static const w64_walk_change_t g_changes_3[] = {
    { 0x40F50F, 47, 0x528B423A, ALL, NARROW, { { 10, 0xF0FEFC }, { 41, 0x1102760 } } },
    { 0x40FF16, 34, 0x10CD7A5B, ALL, TOUCH, { { 14, 0xF0FEFC }, { 23, 0xF0FEFC } } },
    { 0x4101F3, 57, 0x12F9BEEA, ALL, PICTURE, { { 32, 0xF0FEF4 }, { 48, 0xF0FEF8 } } },
    { 0x4103D6,  2, 0x0144E1D1, ALL, SKIP_NOT },
    { 0x4131D2, 55, 0x2C0073E6, ALL, IMAGE },
    { 0x8B48A3, 46, 0xE066488E, ALL, BLUR },
    { 0xF0F5CB, 11, 0x5F3389F4, ALL, FRAME, { { 1, 0x15460B0 }, { 6, 0x41020F } } },
    { 0xF0F6CD,  5, 0x13ED55F7, ALL, NOTHING },
    { 0xF0F6EB,  5, 0xA05584B1, ALL, NOTHING },
    { 0xF0FEF4, 12, 0xE026C305, ALL, NUMBERS },
    { 0xF17541,  4, 0xF4B0B1AD, OTHER, RUN },
    { 0xF17557,  4, 0xF6EDE7C0, OTHER, WALK },
    { 0xF17868,  4, 0xF4B0B1AD, OTHER, RUN },
    { 0xF17880,  4, 0xF6EDE7C0, OTHER, WALK },
    { 0xF17C1B,  4, 0xF4B0B1AD, OTHER, RUN },
    { 0xF17C39,  4, 0xF6EDE7C0, OTHER, WALK },
};
static const w64_walk_change_t g_changes_4[] = {
    { 0x3E4A8F, 47, 0xFAAC0A21, ALL, NARROW, { { 10, 0xBDD62C }, { 41, 0x10C8100 } } },
    { 0x3E5496, 34, 0xE21DCF43, ALL, TOUCH, { { 14, 0xBDD62C }, { 23, 0xBDD62C } } },
    { 0x3E5773, 57, 0x12F9BEEA, ALL, PICTURE, { { 32, 0xBDD624 }, { 48, 0xBDD628 } } },
    { 0x3E5956,  2, 0x0144E1D1, ALL, SKIP_NOT },
    { 0x3E8D02, 55, 0x2C0073E6, ALL, IMAGE },
    { 0x89C8A3, 46, 0x8D495A40, ALL, BLUR },
    { 0xBDCCF5, 24, 0xD4EE42F3, ALL, FRAME_STOP, { { 11, 0x1511BD0 }, { 16, 0x3E578F } } },
    { 0xBDCE0F,  5, 0xF2CCA507, ALL, NOTHING },
    { 0xBDCE2D,  5, 0x370BB515, ALL, NOTHING },
    { 0xBDD624, 12, 0xE026C305, ALL, NUMBERS },
    { 0xBE4D41,  4, 0xF4B0B1AD, OTHER, RUN },
    { 0xBE4D57,  4, 0xF6EDE7C0, OTHER, WALK },
    { 0xBE5008,  4, 0xF4B0B1AD, OTHER, RUN },
    { 0xBE5020,  4, 0xF6EDE7C0, OTHER, WALK },
};
static const w64_walk_change_t g_changes_5[] = {
    { 0x47168F, 47, 0xE1248BD4, ALL, NARROW, { { 10, 0xEF8D4C }, { 41, 0x11961E0 } } },
    { 0x472096, 34, 0x82F846DE, ALL, TOUCH, { { 14, 0xEF8D4C }, { 23, 0xEF8D4C } } },
    { 0x472373, 57, 0x12F9BEEA, ALL, PICTURE, { { 32, 0xEF8D44 }, { 48, 0xEF8D48 } } },
    { 0x472556,  2, 0x0144E1D1, ALL, SKIP_NOT },
    { 0x473DE0, 50, 0x01078DB2, ALL, SCALE_5 },
    { 0x475841, 53, 0xA244C4F7, ALL, IMAGE_5 },
    { 0x916C63, 46, 0x1CE3062F, ALL, BLUR },
    { 0xEF89FB, 11, 0x76A11004, ALL, FRAME, { { 1, 0x161B000 }, { 6, 0x47238F } } },
    { 0xEF8AFD,  5, 0xF87ADF5C, ALL, NOTHING },
    { 0xEF8B1B,  5, 0x738F361E, ALL, NOTHING },
    { 0xEF8D44, 12, 0xE026C305, ALL, NUMBERS },
    { 0xEF9424,  8, 0xC3C82F45, OTHER, NUMBERS_DASH },
    { 0xF0088D,  4, 0xFEE74A6C, OTHER, REL, { { 0, 0xEF9428 } } },
    { 0xF008B8,  4, 0x719B1CB2, OTHER, REL, { { 0, 0xEF9424 } } },
    { 0xF008EA,  4, 0xF4B0B1AD, OTHER, RUN },
    { 0xF00914,  4, 0xF6EDE7C0, OTHER, WALK },
};
static const w64_walk_change_t g_changes_6[] = {
    { 0x51C4CF, 47, 0x1D7E0DF7, ALL, NARROW, { { 10, 0xFEA90C }, { 41, 0x12E9C80 } } },
    { 0x51CED6, 34, 0xFE2D88BC, ALL, TOUCH, { { 14, 0xFEA90C }, { 23, 0xFEA90C } } },
    { 0x51D1AC, 41, 0x17288056, ALL, PICTURE_6, { { 35, 0xFEA908 } } },
    { 0x51D37D,  2, 0x1F45110B, ALL, SKIP_NOT },
    { 0x51ECC0, 49, 0x2936D778, ALL, SCALE_6 },
    { 0x520721, 53, 0xA244C4F7, ALL, IMAGE_5 },
    { 0x86F9C3, 46, 0xBAF276CB, ALL, BLUR_6, { { 30, 0xFEA904 }, { 39, 0x51D1C7 } } },
    { 0xFE9F22, 21, 0x3E0B823D, ALL, FRAME_6, { { 1, 0x136EA40 }, { 6, 0x86F9DD } } },
    { 0xFEA17F,  5, 0x11DA9352, ALL, NOTHING },
    { 0xFEA19B,  5, 0xCFA16E86, ALL, NOTHING },
    { 0xFEA904, 12, 0xE026C305, ALL, NUMBERS },
    { 0xFEABA4,  8, 0xC3C82F45, OTHER, NUMBERS_DASH },
    { 0xFF2B1D,  4, 0xF6EDE7C0, OTHER, WALK },
    { 0xFF2B91,  4, 0xF4B0B1AD, OTHER, RUN },
    { 0xFF2BE9,  4, 0x18AB279D, OTHER, REL, { { 0, 0xFEABA8 } } },
    { 0xFF2C11,  4, 0xF4B0B1AD, OTHER, RUN },
    { 0xFF2C31,  4, 0xF6EDE7C0, OTHER, WALK },
    { 0xFF3EEC,  5, 0xCDD8C69B, ALL, NOTHING },
    { 0xFF3F08,  5, 0xAD9655CF, ALL, NOTHING },
};

#define CHANGES(n) g_changes_##n, (int)(sizeof g_changes_##n / sizeof g_changes_##n[0])
static const struct { uint32_t time_date_stamp, size_of_image; const w64_walk_change_t *changes; int n; } g_later[] = {
    { 0x67A0CCF0u, 0x24B3000u, CHANGES(2) }, { 0x67A0DA4Eu, 0x2538000u, CHANGES(3) }, { 0x67A0E8C7u, 0x24E5000u, CHANGES(4) },
    { 0x67A168BDu, 0x2667000u, CHANGES(5) }, { 0x68076999u, 0x2868000u, CHANGES(6) },
};

static uint32_t fnv(const uint8_t *p, int n) { uint32_t h = 0x811C9DC5u; while (n--) h = (h ^ *p++) * 0x01000193u; return h; }

/*
 * W64_WALK_WORLD (default: variant 1 in FF VI with option 80; 0 otherwise):
 *   1 = full compensation (SCALE type 1|4 + ratio + GetTexHeight/Width + FF6 FlatBird UV #1/#2)
 *   2 = SCALE type 1|4 + ratio + FF6 FlatBird UV #1/#2 (no GetTexHeight/Width)
 *   3 = SCALE type 1|4 + GetTexHeight/Width + FF6 FlatBird UV #1/#2 (no ratio)
 *   4 = SCALE type 1|4 + ratio + GetTexHeight/Width (no FF6 FlatBird UV #1/#2)
 */
enum {
    WV_1 = 1 << 1,
    WV_2 = 1 << 2,
    WV_3 = 1 << 3,
    WV_4 = 1 << 4,
    WV_ALL = WV_1 | WV_2 | WV_3 | WV_4,
    WV_RATIO = WV_1 | WV_2 | WV_4,
    WV_TEXDIM = WV_1 | WV_3 | WV_4,
    WV_FLATBIRD = WV_1 | WV_2 | WV_3,
};
typedef struct {
    uint32_t rva;
    uint8_t len;
    uint32_t now;
    uint8_t mask;
    const uint8_t *put;
} w64_walk_world_change_t;

static const w64_walk_world_change_t g_world_5[] = {
    { 0x473DE0, 50, 0x01078DB2, WV_ALL,    SCALE_5_WORLD },
    { 0x3720FC, 37, 0xF4F419C6, WV_RATIO,  WORLD_RATIO_37 },
    { 0x372B1B,  2, 0x354533AD, WV_TEXDIM, WORLD_TEXDIM_JE },
    { 0x372B2D, 26, 0xFD14ADB2, WV_TEXDIM, WORLD_TEXDIM_26 },
    { 0x372B5B,  2, 0x354533AD, WV_TEXDIM, WORLD_TEXDIM_JE },
    { 0x372B6D, 26, 0xFD14ADB2, WV_TEXDIM, WORLD_TEXDIM_26 },
};
static const w64_walk_world_change_t g_world_6[] = {
    { 0x51ECC0, 49, 0x2936D778, WV_ALL,      SCALE_6_WORLD },
    { 0x34774C, 37, 0xC691130B, WV_RATIO,    WORLD_RATIO_37 },
    { 0x3483CB,  2, 0x354533AD, WV_TEXDIM,   WORLD_TEXDIM_JE },
    { 0x3483DD, 26, 0xFD14ADB2, WV_TEXDIM,   WORLD_TEXDIM_26 },
    { 0x34840B,  2, 0x354533AD, WV_TEXDIM,   WORLD_TEXDIM_JE },
    { 0x34841D, 26, 0xFD14ADB2, WV_TEXDIM,   WORLD_TEXDIM_26 },
    { 0x346A9E, 32, 0x983CA0BB, WV_FLATBIRD, WORLD_FB_DIV3_32 },
    { 0x347553, 32, 0x3E8BDD40, WV_FLATBIRD, WORLD_FB_DIV3_32 },
};

static int world_variant(void)
{
    const char *v = getenv("W64_WALK_WORLD");
    if (!v || !*v || !strcmp(v, "0")) return 0;
    if (!strcmp(v, "1")) return 1;
    if (!strcmp(v, "2")) return 2;
    if (!strcmp(v, "3")) return 3;
    if (!strcmp(v, "4")) return 4;
    w64_log("[walk] W64_WALK_WORLD=%s: not 1..4; world map stays original", v);
    return 0;
}

static int world_variant_for(int game, int option)
{
    const char *v = getenv("W64_WALK_WORLD");
    if (!v || !*v) return (game == 6 && option == 80) ? 1 : 0;
    return world_variant();
}

static int apply_world(uint8_t *img, size_t size, int game, int variant)
{
    if (variant == 0) return 0;
    const w64_walk_world_change_t *list = NULL;
    int n = 0;
    if (game == 5) { list = g_world_5; n = (int)(sizeof g_world_5 / sizeof g_world_5[0]); }
    else if (game == 6) { list = g_world_6; n = (int)(sizeof g_world_6 / sizeof g_world_6[0]); }
    else {
        w64_log("[walk] W64_WALK_WORLD=%d: game %d has no world map patch; nothing extra changed", variant, game);
        return 0;
    }
    uint8_t bit = (uint8_t)(1u << variant);
    /* Verify every site of this variant against the original (unpatched) bytes first: all or nothing. */
    for (int i = 0; i < n; i++) {
        if (!(list[i].mask & bit)) continue;
        if ((size_t)list[i].rva + list[i].len > size || fnv(img + list[i].rva, list[i].len) != list[i].now) {
            w64_log("[walk] W64_WALK_WORLD=%d: game %d: RVA %#x does not hold the expected bytes; world map patch not applied",
                    variant, game, list[i].rva);
            return -1;
        }
    }
    int changed = 0;
    for (int i = 0; i < n; i++) {
        if (!(list[i].mask & bit)) continue;
        memcpy(img + list[i].rva, list[i].put, list[i].len);
        changed++;
    }
    w64_log("[walk] W64_WALK_WORLD=%d: applied in game %d (%d world sites)", variant, game, changed);
    return 1;
}

/* II to VI: 1 when their bytes are changed, 0 when it is none of them, -1 when it is one and was refused. All or nothing. */
static int apply_later(uint8_t *img, size_t size, uint32_t time_date_stamp, uint32_t size_of_image, int option)
{
    for (size_t g = 0; g < sizeof g_later / sizeof g_later[0]; g++) {
        if (g_later[g].time_date_stamp != time_date_stamp || g_later[g].size_of_image != size_of_image) continue;
        int game = (int)g + 2;
        const w64_walk_change_t *all = g_later[g].changes; int changed = 0;
        for (int i = 0; i < g_later[g].n; i++) if ((size_t)all[i].rva + all[i].len > size || fnv(img + all[i].rva, all[i].len) != all[i].now) {
            w64_log("[walk] option %d: game %d: RVA %#x does not hold the expected bytes; nothing changed", option, game, all[i].rva);
            return -1;
        }
        int wv = world_variant_for(game, option);
        int w_ok = 0;
        if (wv) w_ok = apply_world(img, size, game, wv);
        for (int i = 0; i < g_later[g].n; i++) {
            const w64_walk_change_t *c = &all[i];
            if (c->other && option == 80) continue;
            /* If W64_WALK_WORLD succeeded, keep its SCALE_5_WORLD / SCALE_6_WORLD at this RVA. */
            if (w_ok > 0 && ((game == 5 && c->rva == 0x473DE0) || (game == 6 && c->rva == 0x51ECC0))) continue;
            uint8_t *put = img + c->rva;
            memcpy(put, c->put + (c->other && option == 120 ? c->len : 0), c->len);
            for (int k = 0; k < 2; k++) if (c->link[k].to) { uint32_t way = c->link[k].to - (c->rva + c->link[k].at + 4); memcpy(put + c->link[k].at, &way, 4); }
            changed++;
        }
        w64_log("[walk] option %d: %d sites changed in game %d", option, changed, game);
        return 1;
    }
    return 0;
}

int w64_walk_apply(uint8_t *img, size_t size, uint32_t time_date_stamp, uint32_t size_of_image, int option)
{
    if (option == 0) return 0;
    if (!g_once.started) {
        g_once.started = 1;
        g_once.logged = 0;
        g_once.option = option;
    }
    if (g_once.logged) return -1;
    if (!valid_option(option) || table_matches(&g_walk_table, time_date_stamp, size_of_image)) {
        g_once.logged = 1;
        return w64_walk_apply_table(&g_walk_table, img, size, time_date_stamp, size_of_image, option);
    }
    int later = apply_later(img, size, time_date_stamp, size_of_image, option);
    if (later) { g_once.logged = 1; return later > 0 ? 0 : -1; }
    /* Maybe a later module is the one in the table: remember this one for the line w64_walk_done may write. */
    g_once.time_date_stamp = time_date_stamp;
    g_once.size_of_image = size_of_image;
    return -1;
}

void w64_walk_done(void)
{
    if (!g_once.started) return;
    if (!g_once.logged) {
        w64_log("[walk] option %d: no module with TimeDateStamp %#x and SizeOfImage %#x in the table; nothing changed",
                g_once.option, g_once.time_date_stamp, g_once.size_of_image);
    }
    g_once.started = 0;
    g_once.logged = 0;
}

int w64_walk_apply_table(const w64_walk_table_t *tab, uint8_t *img, size_t size, uint32_t time_date_stamp,
                         uint32_t size_of_image, int option)
{
    if (option == 0) return 0;
    if (!valid_option(option)) {
        w64_log("[walk] option %d: not 60, 80 or 120; nothing changed", option);
        return -1;
    }
    if (!img || !tab || !tab->mods) {
        w64_log("[walk] option %d: no module with TimeDateStamp %#x and SizeOfImage %#x in the table; nothing changed",
                option, time_date_stamp, size_of_image);
        return -1;
    }
    const w64_walk_module_t *m = NULL;
    for (int i = 0; i < tab->n_mods; i++) {
        if (tab->mods[i].time_date_stamp == time_date_stamp && tab->mods[i].size_of_image == size_of_image) {
            m = &tab->mods[i];
            break;
        }
    }
    if (!m) {
        w64_log("[walk] option %d: no module with TimeDateStamp %#x and SizeOfImage %#x in the table; nothing changed",
                option, time_date_stamp, size_of_image);
        return -1;
    }
    const char *name = m->name ? m->name : "?";
    if (!m->sites || m->n_sites <= 0) {
        w64_log("[walk] option %d: %s has no sites in the table; nothing changed", option, name);
        return -1;
    }
    if (size < (size_t)size_of_image) {
        w64_log("[walk] option %d: %s: image is %llu bytes, less than its SizeOfImage %#x; nothing changed",
                option, name, (unsigned long long)size, (unsigned)size_of_image);
        return -1;
    }
    /* All or nothing: first every site must be inside the image and hold the bytes it has now. A site that a
     * relocation moved does not hold them any more and the whole change is refused. */
    for (int i = 0; i < m->n_sites; i++) {
        const w64_walk_site_t *s = &m->sites[i];
        if (s->len == 0 || s->len > W64_WALK_SITE_MAX || (uint64_t)s->rva + s->len > size_of_image) {
            w64_log("[walk] option %d: %s: site %d (RVA %#x) is outside the image; nothing changed",
                    option, name, i, s->rva);
            return -1;
        }
        if (memcmp(img + s->rva, s->now, s->len) != 0) {
            w64_log("[walk] option %d: %s: RVA %#x does not hold the expected bytes; nothing changed",
                    option, name, s->rva);
            return -1;
        }
    }
    int changed = 0;
    for (int i = 0; i < m->n_sites; i++) {
        const w64_walk_site_t *s = &m->sites[i];
        const uint8_t *want = option == 60 ? s->opt60 : option == 80 ? s->opt80 : s->opt120;
        if (memcmp(img + s->rva, want, s->len) != 0) changed++;
        memcpy(img + s->rva, want, s->len);
    }
    w64_log("[walk] option %d: %d sites changed in %s", option, changed, name);
    return 0;
}
