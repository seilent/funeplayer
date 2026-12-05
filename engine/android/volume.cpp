#include "volume.h"

#include <algorithm>

#include "sinkgain.h"

namespace fp {

DacRecord& VolumeOwner::record(const Dac& d)
{
    for (DacRecord& r : levels_)
        if (r.dac == d)
            return r;
    DacRecord r;
    r.dac = d;
    levels_.push_back(r);
    return levels_.back();
}

const DacRecord* VolumeOwner::find(const Dac& d) const
{
    for (const DacRecord& r : levels_)
        if (r.dac == d)
            return &r;
    return nullptr;
}

int& VolumeOwner::level_of(const Dac& d)
{
    return record(d).level;
}

int VolumeOwner::clamp(int index) const
{
    index = std::clamp(index, 0, kUnityIndex);
    return unit_.present ? std::clamp(index, unit_.lo, unit_.hi) : index;
}

void VolumeOwner::attach(const Dac& d, const FeatureUnit& unit)
{
    dac_ = d;
    unit_ = unit;
    attached_ = true;
    int& l = level_of(d);
    l = clamp(l);
}

void VolumeOwner::stream(int level)
{
    stream_ = true;
    stream_level_ = std::clamp(level, 0, kUnityIndex);
}

bool VolumeOwner::set_volume(int index)
{
    if (!owned())
        return false;
    if (streaming())
        stream_level_ = std::clamp(index, 0, kUnityIndex);
    else
        level_of(dac_) = clamp(index);
    return true;
}

int VolumeOwner::volume() const
{
    if (!owned())
        return -1;
    if (streaming())
        return stream_level_;
    const DacRecord* r = find(dac_);
    return r ? r->level : kNewDacLevel;
}

int VolumeOwner::app_index() const
{
    if (!owned())
        return kUnityIndex;
    int v = volume();
    if (!unit_.present)
        return v;
    return v >= unit_.floor ? kUnityIndex : kUnityIndex - (unit_.floor - v);
}

int VolumeOwner::unit_index() const
{
    return owned() && unit_.present ? volume() : -1;
}

bool VolumeOwner::bit_perfect(bool dsp) const
{
    return route_ != Route::System && (route_ != Route::Usb || attached_) && !dsp && !ducked_ &&
           app_index() == kUnityIndex;
}

}
