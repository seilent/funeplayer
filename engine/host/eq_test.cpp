#include <atomic>
#include <cmath>
#include <cstdio>
#include <fstream>
#include <sstream>
#include <string>
#include <vector>

#include "eqimport.h"

namespace {

int failed = 0;

void expect(bool ok, const std::string& what)
{
    if (!ok) {
        printf("eq: FAIL %s\n", what.c_str());
        failed = 1;
    }
}

std::string read(const std::string& path)
{
    std::ifstream f(path, std::ios::binary);
    std::stringstream s;
    s << f.rdbuf();
    return s.str();
}

bool has(const std::vector<std::string>& log, const std::string& line)
{
    for (const std::string& l : log)
        if (l.find(line) != std::string::npos)
            return true;
    return false;
}

bool same(const fa::EqProfile& a, const fa::EqProfile& b)
{
    if (a.count != b.count || a.preamp != b.preamp || a.auto_preamp != b.auto_preamp)
        return false;
    for (int i = 0; i < a.count; i++) {
        const fa::EqBand &x = a.bands[i], &y = b.bands[i];
        if (x.type != y.type)
            return false;
        if (x.type != fa::BandType::Off && (x.freq != y.freq || x.gain != y.gain || x.q != y.q))
            return false;
    }
    return true;
}

void autoeq_files_import_as_written(const std::string& corpus)
{
    for (const char* name : {"hd650.txt", "sa02.txt"}) {
        std::string text = read(corpus + "/" + name);
        expect(!text.empty(), std::string(name) + " read");
        fp::EqImport e = fp::eq_import(text);
        expect(e.ok && e.profile == text, std::string(name) + " imports as written");
    }
}

void text_that_is_no_profile_fails_with_the_parser_log()
{
    fp::EqImport e = fp::eq_import("Preamp: -3 dB\nnothing here\n");
    expect(!e.ok && e.profile.empty(), "nothing here fails");
    expect(has(e.log, "line 2 skipped") && has(e.log, "no valid filters"), "the parametric log comes back");
    e = fp::eq_import("GraphicEQ: 20 0; 1000 1\n");
    expect(!e.ok && has(e.log, "2 points, 31 to 1024 needed"), "a short graphic eq fails with its point count");
}

void a_written_profile_reads_back_the_same()
{
    fa::EqProfile p;
    p.preamp = -6.1;
    p.count = 4;
    p.bands[0] = {fa::BandType::LowShelf, 105, 6.4, 0.7};
    p.bands[1] = {fa::BandType::Peak, 8800, 5.1, 1.42};
    p.bands[2] = {fa::BandType::Off, 1000, 0, 1.41};
    p.bands[3] = {fa::BandType::HighShelf, 10000, -2.5, 0.71};
    fa::EqProfile back;
    std::string text = fp::eq_text(p);
    expect(text == "Preamp: -6.1 dB\nFilter 1: ON LSC Fc 105.000 Hz Gain 6.4 dB Q 0.70\nFilter 2: ON PK Fc 8800.000 Hz Gain 5.1 dB Q "
                   "1.42\nFilter 3: OFF\nFilter 4: ON HSC Fc 10000.000 Hz Gain -2.5 dB Q 0.71\n",
           "eq_text writes the funeos autoeq form");
    expect(fa::parse_autoeq(text, back, nullptr) && same(p, back), "eq_text reads back through parse_autoeq");
}

void a_graphic_eq_is_fitted_into_a_parametric_profile()
{
    std::string text = "GraphicEQ:";
    for (int i = 0; i < 40; i++) {
        double f = 20 * std::pow(1000.0, i / 39.0);
        double o = std::log2(f / 1000);
        char b[64];
        snprintf(b, sizeof b, "%s %.1f %.2f", i ? ";" : "", f, -3 * std::exp(-o * o));
        text += b;
    }
    text += "\n";
    fp::EqImport e = fp::eq_import(text);
    expect(e.ok && has(e.log, "iterations"), "the graphic eq fits");
    fa::EqProfile p;
    expect(fa::parse_autoeq(e.profile, p, nullptr) && p.count == fa::kEqStageBands && p.preamp <= 0 && !p.auto_preamp,
           "the fitted profile parses with ten bands and its preamp");
    std::atomic<bool> cancel{true};
    e = fp::eq_import(text, &cancel);
    expect(!e.ok && e.profile.empty() && has(e.log, "import failed"), "a cancelled fit fails as import failed");
}

}

int main(int argc, char** argv)
{
    if (argc < 2) {
        printf("eq: usage: eq_test <autoeq corpus>\n");
        return 2;
    }
    autoeq_files_import_as_written(argv[1]);
    text_that_is_no_profile_fails_with_the_parser_log();
    a_written_profile_reads_back_the_same();
    a_graphic_eq_is_fitted_into_a_parametric_profile();
    printf(failed ? "eq: FAILED\n" : "eq: ok\n");
    return failed;
}
