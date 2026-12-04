#include <cstdio>
#include <string>

#include "volume.h"

namespace {

int failed = 0;

void expect(bool ok, const std::string& what)
{
    if (!ok) {
        printf("volume: FAIL %s\n", what.c_str());
        failed = 1;
    }
}

}

int main()
{
    fp::VolumeOwner v;
    fp::Dac a{0x1234, 0x0001, "A1"}, b{0x1234, 0x0002, ""};
    fp::FeatureUnit none, unit{true, 100, 240};

    expect(v.volume() == -1 && v.app_index() == 255 && !v.set_volume(30), "System: Android owns the volume");
    v.set_route(fp::Route::BitPerfect);
    expect(v.volume() == -1 && v.app_index() == 255 && !v.set_volume(30), "BitPerfect: Android owns the volume");
    expect(v.bit_perfect(false) && !v.bit_perfect(true), "BitPerfect: bit perfect only with DSP off");
    v.set_ducked(true);
    expect(!v.bit_perfect(false), "BitPerfect: not bit perfect while ducked");
    v.set_ducked(false);

    v.set_route(fp::Route::Usb);
    expect(v.volume() == -1 && !v.set_volume(30), "Usb with no DAC: nothing owned");
    expect(!v.bit_perfect(false), "Usb with no DAC: not bit perfect");
    v.attach(a, none);
    expect(v.volume() == 195 && v.app_index() == 195 && v.unit_index() == -1, "a DAC never seen starts at 195");
    expect(!v.bit_perfect(false), "the app gain off unity is not bit perfect");
    expect(v.set_volume(50) && v.volume() == 50 && v.app_index() == 50, "the app gain takes the level");
    expect(v.set_volume(300) && v.volume() == 255 && v.bit_perfect(false), "the app gain at unity is bit perfect");
    v.set_volume(50);

    v.set_route(fp::Route::System);
    expect(v.volume() == -1 && v.app_index() == 255, "a toggle to System hands the volume to Android");
    v.set_route(fp::Route::Usb);
    expect(v.volume() == 50, "a toggle back restores the DAC's level");

    v.attach(b, unit);
    expect(v.volume() == 195 && v.unit_index() == 195 && v.app_index() == 255, "a feature unit takes the level");
    expect(v.bit_perfect(false), "a feature unit leaves the app gain at unity");
    v.set_ducked(true);
    expect(!v.bit_perfect(false), "a duck is not bit perfect");
    v.set_ducked(false);
    expect(v.set_volume(20) && v.volume() == 100 && v.unit_index() == 100, "the level is clamped to the unit's range");
    expect(v.set_volume(250) && v.volume() == 240, "the level is clamped to the unit's top");

    v.attach(a, none);
    expect(v.volume() == 50, "each DAC keeps its own level");
    v.detach();
    expect(v.volume() == -1 && v.app_index() == 255, "a detached DAC owns nothing");

    fp::VolumeOwner w;
    w.restore(v.levels());
    w.set_route(fp::Route::Usb);
    w.attach(b, unit);
    expect(w.volume() == 240, "a :player start restores the remembered level");

    if (!failed)
        printf("volume: ok\n");
    return failed;
}
