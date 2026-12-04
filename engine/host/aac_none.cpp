#include "aac.h"

namespace fa {

namespace {

class NoCore : public AacCore {
public:
    AacStep open_asc(const uint8_t*, uint32_t) override { return AacStep::Open; }
    AacStep open_adts() override { return AacStep::Open; }
    AacStep decode(const uint8_t*, uint32_t, int16_t*, uint32_t, uint32_t& frames) override
    {
        frames = 0;
        return AacStep::Open;
    }
    AacStep drain(int16_t*, uint32_t, uint32_t& frames) override
    {
        frames = 0;
        return AacStep::Open;
    }
    AacInfo info() const override { return AacInfo{}; }
    void flush() override {}
};

}

std::unique_ptr<AacCore> make_aac_core()
{
    return std::unique_ptr<AacCore>(new NoCore());
}

}
