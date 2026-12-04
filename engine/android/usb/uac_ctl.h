#pragma once
#include <cstdint>

#include "usb_io.h"

namespace fp {

namespace uac {

constexpr uint8_t kSet = 0x21;
constexpr uint8_t kGet = 0xa1;
constexpr uint8_t kSetEndpoint = 0x22;
constexpr uint8_t kGetEndpoint = 0xa2;
constexpr uint8_t kCur = 0x01;
constexpr uint8_t kRange = 0x02;
constexpr uint8_t kGetCur = 0x81;
constexpr uint8_t kGetMin = 0x82;
constexpr uint8_t kGetMax = 0x83;
constexpr uint8_t kGetRes = 0x84;
constexpr uint8_t kSamFreq = 0x01;
constexpr uint8_t kClockValid = 0x02;
constexpr uint8_t kMute = 0x01;
constexpr uint8_t kVolume = 0x02;

inline UsbSetup entity(bool get, uint8_t request, uint8_t selector, uint8_t channel, uint8_t id, uint8_t iface)
{
    UsbSetup s;
    s.type = get ? kGet : kSet;
    s.request = request;
    s.value = uint16_t(selector << 8 | channel);
    s.index = uint16_t(id << 8 | iface);
    return s;
}

inline UsbSetup endpoint(bool get, uint8_t ep)
{
    UsbSetup s;
    s.type = get ? kGetEndpoint : kSetEndpoint;
    s.request = get ? kGetCur : kCur;
    s.value = uint16_t(kSamFreq << 8);
    s.index = ep;
    return s;
}

inline int16_t db256(int index)
{
    return int16_t((index - 255) * 128);
}

inline int index_of(int db)
{
    return db <= 0 ? 255 - (-db) / 128 : 255 + (db + 127) / 128;
}

}

}
