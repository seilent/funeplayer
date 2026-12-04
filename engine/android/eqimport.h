#pragma once
#include <atomic>
#include <string>
#include <vector>

#include "../funeos/player/audio/src/eq.h"

namespace fp {

struct EqImport {
    bool ok = false;
    std::string profile;
    std::vector<std::string> log;
    fa::EqFitEnd end = fa::EqFitEnd::Done;
};

EqImport eq_import(const std::string& text, const std::atomic<bool>* cancel = nullptr);
std::string eq_text(const fa::EqProfile& p);

}
