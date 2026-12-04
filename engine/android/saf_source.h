#pragma once
#include <functional>
#include <memory>
#include <string>

#include "../funeos/player/audio/src/source.h"

namespace fp {

constexpr char kSafPrefix[] = "saf:";

using SafOpen = std::function<int(const std::string& path)>;

std::shared_ptr<fa::StreamSource> open_saf(int fd);
void register_saf(SafOpen open);
void unregister_saf();

}
