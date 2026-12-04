#include <cstdio>

#include "aac_asc.h"

namespace {

int failed = 0;

void want(const char* name, const uint8_t* asc, uint32_t n, uint32_t aot, uint32_t rate, uint32_t channels,
          uint32_t frame_length)
{
    fp::AscInfo i;
    bool ok = fp::asc_info(asc, n, i);
    if (ok && i.aot == aot && i.rate == rate && i.channels == channels && i.frame_length == frame_length)
        return;
    printf("asc: FAIL %s: ok %d aot %u rate %u channels %u frame %u\n", name, ok, i.aot, i.rate, i.channels,
           i.frame_length);
    failed = 1;
}

void refuse(const char* name, const uint8_t* asc, uint32_t n)
{
    fp::AscInfo i;
    if (!fp::asc_info(asc, n, i))
        return;
    printf("asc: FAIL %s: accepted\n", name);
    failed = 1;
}

}

int main()
{
    const uint8_t lc44[] = {0x12, 0x10};
    const uint8_t lc48mono960[] = {0x11, 0x8c};
    const uint8_t escape[] = {0xf9, 0x46, 0x40};
    const uint8_t explicit44[] = {0x17, 0x80, 0x56, 0x22, 0x10};
    const uint8_t index13[] = {0x16, 0x90};
    const uint8_t pce[] = {0x12, 0x00};
    const uint8_t he[] = {0x2b, 0x11, 0x88, 0x00};
    const uint8_t ps[] = {0xeb, 0x09, 0x88, 0x00};
    const uint8_t pce2[] = {0x12, 0x00, 0x05, 0x04, 0x00, 0x00, 0x20};
    const uint8_t pce51[] = {0x11, 0x80, 0x04, 0xc8, 0x05, 0x00, 0x01, 0x19, 0x00};
    const uint8_t eight[] = {0x11, 0xe0};
    const uint8_t reserved[] = {0x11, 0xc0};
    want("lc 44100 stereo", lc44, sizeof lc44, 2, 44100, 2, 1024);
    want("lc 48000 mono 960", lc48mono960, sizeof lc48mono960, 2, 48000, 1, 960);
    want("escaped object type", escape, sizeof escape, 42, 48000, 2, 0);
    want("explicit rate", explicit44, sizeof explicit44, 2, 44100, 2, 1024);
    want("explicit sbr reports the lc core", he, sizeof he, 2, 24000, 2, 1024);
    want("explicit ps reports the lc core", ps, sizeof ps, 2, 24000, 1, 1024);
    want("pce stereo", pce2, sizeof pce2, 2, 44100, 2, 1024);
    want("pce 5.1", pce51, sizeof pce51, 2, 48000, 6, 1024);
    want("channel configuration 12", eight, sizeof eight, 2, 48000, 8, 1024);
    refuse("channel configuration 8", reserved, sizeof reserved);
    refuse("rate index 13", index13, sizeof index13);
    refuse("pce cut short", pce, sizeof pce);
    refuse("cut before the channels", lc44, 1);
    if (!failed)
        printf("asc: ok\n");
    return failed;
}
