#include "eqimport.h"

#include <algorithm>
#include <cstdio>

#include "tokens_android.h"

namespace fp {

namespace {

std::string fixed_text(int64_t v, int digits)
{
    bool neg = v < 0;
    int64_t a = neg ? -v : v;
    int64_t div = 1;
    for (int i = 0; i < digits; i++)
        div *= 10;
    std::string f = std::to_string(a % div);
    while ((int)f.size() < digits)
        f = "0" + f;
    return (neg ? "-" : "") + std::to_string(a / div) + (digits ? "." + f : "");
}

int64_t scaled(double v, double k) { return (int64_t)(v * k + (v < 0 ? -0.5 : 0.5)); }

const char* kind_of(fa::BandType t)
{
    switch (t) {
    case fa::BandType::LowShelf:
        return "LSC";
    case fa::BandType::HighShelf:
        return "HSC";
    case fa::BandType::Peak:
    case fa::BandType::MatchedPeak:
    case fa::BandType::Off:
        break;
    }
    return "PK";
}

}

std::string eq_text(const fa::EqProfile& p)
{
    std::string s = "Preamp: " + fixed_text(scaled(p.preamp, 10), 1) + " dB\n";
    int n = std::clamp(p.count, 1, fa::kEqStageBands);
    for (int i = 0; i < n; i++) {
        const fa::EqBand& b = p.bands[i];
        s += "Filter " + std::to_string(i + 1) + ": ";
        if (b.type == fa::BandType::Off)
            s += "OFF\n";
        else
            s += std::string("ON ") + kind_of(b.type) + " Fc " + fixed_text((int64_t)(b.freq * 1000 + 0.5), 3) +
                 " Hz Gain " + fixed_text(scaled(b.gain, 10), 1) + " dB Q " + fixed_text(scaled(b.q, 100), 2) + "\n";
    }
    return s;
}

EqImport eq_import(const std::string& text, const std::atomic<bool>* cancel)
{
    EqImport r;
    fa::EqProfile p;
    if (fa::parse_autoeq(text, p, &r.log)) {
        r.ok = true;
        r.profile = text;
        return r;
    }
    std::vector<double> fq, gn;
    std::vector<std::string> log;
    if (!fa::parse_graphiceq(text, fq, gn, &log)) {
        r.log.insert(r.log.end(), log.begin(), log.end());
        return r;
    }
    r.log = std::move(log);
    fa::EqFitOptions opt;
    opt.budget_ms = fd::tok::eq_importMs >> 16;
    opt.cancel = cancel;
    fa::EqFitStats st;
    fa::EqFitEnd end = fa::fit_graphiceq(fq, gn, p, opt, &st);
    r.end = end;
    if (end == fa::EqFitEnd::Cancelled) {
        r.log.push_back("import failed");
        return r;
    }
    char b[128];
    snprintf(b, sizeof b, "%d iterations, %d trials, %.2f db rms", st.iterations, st.trials, st.rms);
    r.log.push_back(b);
    if (end == fa::EqFitEnd::Boost) {
        r.log.push_back("boost over 24 db");
        return r;
    }
    r.ok = true;
    r.profile = eq_text(p);
    return r;
}

}
